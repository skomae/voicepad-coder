package com.voicepad.app.coder

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val HudPurple = Color(0xFF9B5CFF)
private val HudInk = Color(0xF21B0F2E)
private val HudText = Color(0xFFEADFFF)
private val HudDim = Color(0xFFB9A8D6)
private val HudRed = Color(0xFFFF8A80)
private val HudAmber = Color(0xFFFFC46B)
private val HudGreen = Color(0xFF7BD88F)
private val HudMono = FontFamily.Monospace

/**
 * The feed the host service exposes for "where is the agent touching": the
 * accessibility service drops a record here after every vpc tap/swipe it
 * dispatches, and the ripple window draws a brief ring at those coordinates so
 * the user can see the agent's finger even when the target app is in front.
 */
object HudGestureFeed {
    enum class Kind { TAP, SWIPE }

    data class Gesture(
        val kind: Kind,
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        val at: Long = SystemClock.uptimeMillis(),
    )

    private val _events = MutableSharedFlow<Gesture>(extraBufferCapacity = 32)
    val events: SharedFlow<Gesture> = _events

    fun tap(x: Float, y: Float) {
        _events.tryEmit(Gesture(Kind.TAP, x, y, x, y))
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        _events.tryEmit(Gesture(Kind.SWIPE, x1, y1, x2, y2))
    }
}

/**
 * The system HUD: a TYPE_APPLICATION_OVERLAY strip floating over whatever app
 * is in front, giving continuous visibility (the L0 line) and the three
 * controls (Pause / Steer / Halt), plus compact floating cards for the
 * deploy-ready banner and observation feedback (each collapsible into a
 * draggable minimize pill) and a draw-to-crop mode. Five windows, layered:
 *
 *  - the strip (top, full-width, wrap-height, draggable);
 *  - the floating-cards window (top-right under the strip, or bottom-right);
 *  - the minimize pill (right edge, draggable, persists while cards are parked);
 *  - the bottom stack (mic + PTT, draggable by its grip, both axes);
 *  - the ripple canvas (full-screen, pass-through) that draws vpc gestures;
 *  - the scribble canvas (full-screen, touchable) that records draw-mode strokes.
 *
 * Every window op hops to the main thread; each content re-reads
 * [CoderController.state] on every change, so it never needs an explicit refresh.
 */
class HudOverlay(context: Context, private val controller: CoderController) {

    private val app = context.applicationContext
    private val wm = app.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var strip: ComposeView? = null
    private var ripple: ComposeView? = null
    private var scribble: ComposeView? = null
    private var cards: ComposeView? = null
    private var pill: ComposeView? = null
    private var observe: ComposeView? = null
    private var stripY = 0
    private var stripHeight = 0
    private var pillY = -1
    /** Where the user parked the bottom stack; MIN_VALUE until it is dragged. */
    private var observeX = Int.MIN_VALUE
    private var observeY = Int.MIN_VALUE
    private var stripShown = false
    private var scribbleActive = false
    private var observeShown = false
    private var started = false

    /** Cards the user collapsed into the pill (persist until dismissed for real). */
    private val minimized = mutableStateListOf<MinimizedItem>()
    /** The card re-expanded from the pill, or null when none is open. */
    private val reopened = mutableStateOf<MinimizedItem?>(null)

    /** Repositions every window when the screen rotates or splits. */
    private val configListener = object : android.content.ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
            main.post { reflow() }
        }
        override fun onLowMemory() {}
    }

    /** Begins watching the controller and showing/hiding the strip as its state changes. */
    fun start() {
        if (started) return
        started = true
        app.registerComponentCallbacks(configListener)
        scope.launch {
            controller.state.collect { state -> syncVisibility(state) }
        }
    }

    /** Shows or hides the scribble layer; the controller gates this on the overlay permission. */
    fun setDrawMode(on: Boolean) {
        main.post { if (on) showScribble() else hideScribble() }
    }

    private fun syncVisibility(state: CoderController.UiState) {
        // The strip is the agent's surface: up while a turn runs, while a session
        // is held, and while a session merely exists — so "what is it up to"
        // never depends on the coder screen being open. Deploy and observation
        // feedback are independent floating cards below.
        val live = state.busy != null || state.paused != null || state.sessions.isNotEmpty()
        if (live && !stripShown) showStrip()
        else if (!live && stripShown) hideStrip()

        if (cardsVisible(state)) showCards() else hideCards()
        if (minimized.isNotEmpty()) showPill() else hidePill()
        // The bottom stack (continuous-mic transcription + the observe PTT) is
        // up whenever the HUD is doing something: a live session or observing.
        val bottomVisible = state.observing || state.busy != null || state.paused != null
        if (bottomVisible) showObserve() else hideObserve()
    }

    // region Strip

    private fun showStrip() {
        if (stripShown) return
        if (!canDrawOverlays()) return
        val view = makeComposeView { StripContent(controller, onDragY = { dy -> dragBy(dy) }) }
        runCatching {
            wm.addView(view, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP, 0).apply { y = stripY })
        }.onFailure { return }
        strip = view
        stripShown = true
        // The floating cards anchor just under the strip, so track its real
        // (wrap-content) height as it lays out and changes.
        view.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> stripHeight = v.height }
        showRipple()
    }

    private fun hideStrip() {
        strip?.let { runCatching { wm.removeView(it) } }
        strip = null
        stripShown = false
        hideRipple()
    }

    private fun dragBy(dy: Float) {
        stripY = (stripY + dy.toInt()).coerceIn(0, screenHeight())
        val view = strip ?: return
        runCatching {
            val lp = view.layoutParams as WindowManager.LayoutParams
            lp.y = stripY
            wm.updateViewLayout(view, lp)
        }
        repositionCards()
        repositionPill()
    }

    private fun screenHeight(): Int =
        app.resources.displayMetrics?.heightPixels ?: 0

    private fun screenWidth(): Int =
        app.resources.displayMetrics?.widthPixels ?: 0

    private fun dp(v: Int): Int = (v * app.resources.displayMetrics.density).toInt()

    /**
     * A ComposeView for an overlay window: a bare window has no Activity, hence
     * no ViewTreeLifecycleOwner or SavedStateRegistryOwner, and Compose's
     * recomposer and rememberSaveable both need one. Give it a permanent
     * RESUMED lifecycle owner and a saved-state owner so composition (and
     * LaunchedEffect) runs in the overlay the same way it would inside a screen.
     */
    private fun makeComposeView(content: @Composable () -> Unit): ComposeView {
        val view = ComposeView(app)
        val owner = HudWindowOwner()
        view.setViewTreeLifecycleOwner(owner)
        view.setViewTreeSavedStateRegistryOwner(owner)
        view.setContent { content() }
        return view
    }

    // endregion

    // region Ripple

    private fun showRipple() {
        if (ripple != null) return
        val view = makeComposeView { RippleContent() }
        runCatching {
            wm.addView(view, passThroughParams())
        }.onFailure { return }
        ripple = view
    }

    private fun hideRipple() {
        ripple?.let { runCatching { wm.removeView(it) } }
        ripple = null
    }

    // endregion

    // region Scribble

    private fun showScribble() {
        if (scribbleActive) return
        if (!canDrawOverlays()) return
        val view = makeComposeView {
            ScribbleContent(
                onDone = { strokes -> finishScribble(strokes) },
                onCancel = { main.post { hideScribble() } },
            )
        }
        runCatching {
            wm.addView(view, touchParams())
        }.onFailure { return }
        scribble = view
        scribbleActive = true
    }

    private fun hideScribble() {
        scribble?.let { runCatching { wm.removeView(it) } }
        scribble = null
        scribbleActive = false
    }

    /**
     * On release the scribble window is removed first, then the tree is read
     * once the target app is the active window again — so the hit-test names
     * the app the user was circling, not the scribble overlay itself.
     */
    private fun finishScribble(strokes: List<ScribbleCapture.Stroke>) {
        hideScribble()
        main.postDelayed({
            val svc = PhoneControl.service
            val tree = svc?.uiTree().orEmpty()
            android.util.Log.i("CoderController", "scribble hit-test: svc=${svc != null} strokes=${strokes.size} treeLines=${tree.lines().count()}")
            val elements = ScribbleCapture.parseTree(tree)
            val named = ScribbleCapture.nameStrokes(strokes, elements)
            controller.submitScribble(named)
        }, 400L)
    }

    // endregion

    // region Floating cards + pill

    private fun cardsVisible(state: CoderController.UiState): Boolean {
        if (reopened.value != null) return true
        val dep = state.deployReady
        if (dep != null && !isMinimizedDeploy(dep.slug)) return true
        val fb = state.feedback
        if (fb != null && System.currentTimeMillis() - state.feedbackAt < FEEDBACK_MS && !isMinimizedObs(fb.id)) return true
        return false
    }

    private fun isMinimizedDeploy(slug: String): Boolean =
        minimized.any { it is MinimizedItem.Deploy && it.deploy.slug == slug }

    private fun isMinimizedObs(id: Long): Boolean =
        minimized.any { it is MinimizedItem.Observation && it.obs.id == id }

    private fun showCards() {
        if (!canDrawOverlays()) return
        if (cards != null) { repositionCards(); return }
        val view = makeComposeView {
            CardsPanel(
                controller = controller,
                minimized = minimized,
                reopened = reopened,
                onDeploy = { slug -> controller.deploy(slug) },
                onPark = { controller.parkDeploy() },
                onDismissLiveFeedback = { controller.dismissFeedback(); onFloatingChanged() },
                onMinimizeDeploy = { dep -> minimizeDeploy(dep) },
                onMinimizeObs = { obs -> minimizeObservation(obs) },
                onMinimizeReopened = { minimizeReopened() },
                onDismissReopened = { dismissReopened() },
            )
        }
        runCatching { wm.addView(view, cardsParams()) }.onFailure { return }
        cards = view
    }

    private fun hideCards() {
        cards?.let { runCatching { wm.removeView(it) } }
        cards = null
    }

    private fun showPill() {
        if (!canDrawOverlays()) return
        if (pill != null) { repositionPill(); return }
        val view = makeComposeView {
            MinimizePill(
                minimized = minimized,
                onTap = { reopenTop() },
                onLongPress = { cycleReopened() },
                onDragY = { dy -> dragPillBy(dy) },
            )
        }
        runCatching { wm.addView(view, pillParams()) }.onFailure { return }
        pill = view
    }

    private fun hidePill() {
        pill?.let { runCatching { wm.removeView(it) } }
        pill = null
    }

    // region Observe widget

    private fun showObserve() {
        if (observeShown) return
        if (!canDrawOverlays()) return
        val view = makeComposeView { BottomWidget(controller, onDrag = { dx, dy -> dragObserveBy(dx, dy) }) }
        runCatching { wm.addView(view, observeParams()) }.onFailure { return }
        observe = view
        observeShown = true
    }

    private fun hideObserve() {
        observe?.let { runCatching { wm.removeView(it) } }
        observe = null
        observeShown = false
    }

    private fun observeParams(): WindowManager.LayoutParams {
        val margin = dp(12)
        val savedX = observeX
        val savedY = observeY
        return overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START, 0).apply {
            x = if (savedX == Int.MIN_VALUE) margin else savedX
            // Lift the bottom stack clear of the navigation bar (0 on gesture-nav devices).
            y = if (savedY == Int.MIN_VALUE) margin + navigationBarHeight() else savedY
        }
    }

    /**
     * Moves the bottom stack. It is anchored to BOTTOM|START, so [WindowManager.LayoutParams.y]
     * counts upward from the bottom edge — a downward drag subtracts.
     */
    private fun dragObserveBy(dx: Float, dy: Float) {
        val view = observe ?: return
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        if (observeX == Int.MIN_VALUE) observeX = lp.x
        if (observeY == Int.MIN_VALUE) observeY = lp.y
        observeX = (observeX + dx.toInt()).coerceIn(0, (screenWidth() - view.width).coerceAtLeast(0))
        observeY = (observeY - dy.toInt())
            .coerceIn(0, (screenHeight() - view.height - navigationBarHeight()).coerceAtLeast(0))
        lp.x = observeX
        lp.y = observeY
        runCatching { wm.updateViewLayout(view, lp) }
    }

    private fun navigationBarHeight(): Int {
        val id = app.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) app.resources.getDimensionPixelSize(id) else 0
    }

    // endregion

    private fun repositionCards() {
        val view = cards ?: return
        runCatching { wm.updateViewLayout(view, cardsParams()) }
    }

    private fun repositionPill() {
        val view = pill ?: return
        runCatching { wm.updateViewLayout(view, pillParams()) }
    }

    // ---- minimize state transitions (all on the main thread) ----

    private fun minimizeDeploy(dep: CoderController.Deployable) {
        if (minimized.none { it is MinimizedItem.Deploy && it.deploy.slug == dep.slug }) {
            minimized.add(0, MinimizedItem.Deploy(dep))
        }
        onFloatingChanged()
    }

    private fun minimizeObservation(obs: CoderController.Observation) {
        if (minimized.none { it is MinimizedItem.Observation && it.obs.id == obs.id }) {
            minimized.add(0, MinimizedItem.Observation(obs))
        }
        // The live feedback is what rendered the card; clear it so the card
        // stays collapsed and the item lives only in the pill.
        controller.dismissFeedback()
        onFloatingChanged()
    }

    private fun minimizeReopened() {
        reopened.value?.let { minimized.add(0, it) }
        reopened.value = null
        onFloatingChanged()
    }

    private fun dismissReopened() {
        reopened.value = null
        onFloatingChanged()
    }

    /** Pill tap: collapse the open card back, then re-expand the most recent. */
    private fun reopenTop() {
        if (minimized.isEmpty()) { onFloatingChanged(); return }
        reopened.value?.let { minimized.add(it) }
        reopened.value = minimized.removeAt(0)
        onFloatingChanged()
    }

    /** Pill long-press: rotate the pill and open the next item (cycling through). */
    private fun cycleReopened() {
        if (minimized.isEmpty()) { onFloatingChanged(); return }
        minimized.add(minimized.removeAt(0))
        reopened.value?.let { minimized.add(it) }
        reopened.value = minimized.removeAt(0)
        onFloatingChanged()
    }

    /** Re-evaluates both floating windows after a user interaction. */
    private fun onFloatingChanged() {
        val s = controller.state.value
        if (cardsVisible(s)) showCards() else hideCards()
        if (minimized.isNotEmpty()) showPill() else hidePill()
    }

    private fun dragPillBy(dy: Float) {
        pillY = (if (pillY >= 0) pillY else stripY + stripHeight + dp(12)) + dy.toInt()
        pillY = pillY.coerceIn(0, screenHeight())
        val view = pill ?: return
        runCatching { wm.updateViewLayout(view, pillParams()) }
    }

    /** Re-anchors every window after a rotation or split-screen change. */
    private fun reflow() {
        stripY = stripY.coerceIn(0, screenHeight())
        strip?.let { v -> runCatching {
            val lp = v.layoutParams as WindowManager.LayoutParams
            lp.y = stripY
            wm.updateViewLayout(v, lp)
        } }
        repositionCards()
        repositionPill()
        // A rotation can leave the bottom stack off the new screen edge.
        observe?.let { v -> runCatching {
            val lp = v.layoutParams as WindowManager.LayoutParams
            observeX = lp.x.coerceIn(0, (screenWidth() - v.width).coerceAtLeast(0))
            observeY = lp.y.coerceIn(0, (screenHeight() - v.height - navigationBarHeight()).coerceAtLeast(0))
            lp.x = observeX
            lp.y = observeY
            wm.updateViewLayout(v, lp)
        } }
    }

    private fun cardsParams(): WindowManager.LayoutParams {
        val margin = dp(12)
        val anchorTop = stripShown
        val gravity = if (anchorTop) (Gravity.TOP or Gravity.RIGHT) else (Gravity.BOTTOM or Gravity.RIGHT)
        val y = if (anchorTop) stripY + stripHeight + margin else margin
        return overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, gravity, 0).apply {
            this.y = y
            x = margin
        }
    }

    private fun pillParams(): WindowManager.LayoutParams {
        val margin = dp(12)
        val y = if (pillY >= 0) pillY else stripY + stripHeight + margin
        return overlayParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.RIGHT, 0).apply {
            this.y = y
            x = margin
        }
    }

    // endregion

    // region Window params

    private fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || Settings.canDrawOverlays(app)

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun overlayParams(width: Int, height: Int, gravity: Int, extraFlags: Int): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or extraFlags
        return WindowManager.LayoutParams(width, height, overlayType(), flags, PixelFormat.TRANSLUCENT).apply {
            this.gravity = gravity
        }
    }

    /** Full-screen, never touches or focuses: only the ripple canvas. */
    private fun passThroughParams(): WindowManager.LayoutParams =
        overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            Gravity.TOP or Gravity.START,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        )

    /** Full-screen and touchable (still not focusable): the draw-mode canvas. */
    private fun touchParams(): WindowManager.LayoutParams =
        overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            Gravity.TOP or Gravity.START,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        )

    // endregion
}

// ---------------------------------------------------------------- content

/**
 * The L0 line plus the controls, and the deploy banner when one is ready.
 *
 * Three lines on purpose: what is happening, the context it is happening in
 * (project, agent, how long, how many tool calls, what is queued), and either
 * what the last tap did or what the buttons do. A floating strip that only says
 * "agent" leaves the person tapping a button with no idea what came of it.
 */
@Composable
private fun StripContent(controller: CoderController, onDragY: (Float) -> Unit) {
    val state by controller.state.collectAsState()
    val slug = state.busy ?: state.paused
        ?: state.sessions.firstOrNull { it == state.focused }
        ?: state.sessions.firstOrNull()
        ?: state.focused
    val paused = state.paused != null
    val live = state.busy != null
    val hasSession = slug != null && slug in state.sessions
    val sessionLive = live || paused || hasSession
    /** A session exists and nothing is running: the strip stays up as a check-in. */
    val idle = !live && !paused && hasSession
    val deployed = state.deployReady

    // Voice follow-up: ask opens the app's one mic, send takes what was said.
    var asking by remember { mutableStateOf(false) }

    val tool = state.events.lastOrNull { it.kind == AgentEvent.Kind.TOOL }
    val lastError = state.events.lastOrNull { it.kind == AgentEvent.Kind.ERROR }
    val tally = AgentEvents.tally(state.events)
    val queued = state.steering.size
    val l0 = when {
        asking -> state.micLiveText.ifBlank { "listening…" }
        paused && live -> "paused — steer to give it back the turn"
        paused -> "held — the turn is over"
        lastError != null && live -> lastError.title
        tool != null && live -> tool.title
        live -> state.activity.ifBlank { AgentEvents.headline(state.events) ?: "working…" }
        idle -> AgentEvents.headline(state.events) ?: "ready for a follow-up"
        deployed != null -> "build ready — install it from the card below"
        else -> "no live session"
    }
    val controlState = when {
        asking -> "mic"
        paused -> "paused"
        live -> "agent"
        idle -> "idle"
        else -> "you"
    }

    // One tick a second while something runs, so the elapsed line is honest.
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live) {
        while (live) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }
    val detail = buildList {
        if (slug != null) add(slug)
        add("${(state.liveAgent ?: state.agent.kind).label}/${state.agent.model}")
        if (live && state.startedAt > 0) add(span(now - state.startedAt))
        if (state.events.isNotEmpty()) add(tally.line)
        if (queued > 0) add("$queued queued")
        if (deployed != null) add("build ready")
    }.joinToString(" · ")

    // What the last tap did, for a few seconds; then the permanent legend.
    var note by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(note) {
        if (note != null) {
            delay(6000)
            note = null
        }
    }
    val hint = note ?: when {
        asking -> "say the follow-up — tap send when you're done"
        paused -> "ask sends a task and resumes · close ends the session"
        live -> "ask talks to it now · pause holds the turn · halt stops it"
        idle -> "ask sends a follow-up · close ends the session"
        else -> "start one from the coder, then the strip carries the controls"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = HudInk,
        contentColor = HudText,
        shadowElevation = 10.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, HudPurple.copy(alpha = 0.55f)),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            DragHandle(onDragY)
            Row(verticalAlignment = Alignment.CenterVertically) {
                HudTag(controlState, when {
                    asking -> HudGreen
                    paused -> HudAmber
                    live -> HudPurple
                    else -> HudDim
                })
                Spacer(Modifier.width(8.dp))
                Text(
                    l0,
                    color = if (lastError != null && live) HudRed else HudText,
                    fontSize = 12.sp,
                    fontFamily = HudMono,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                if (sessionLive && slug != null) {
                    if (asking) {
                        HudButton("send", HudGreen) {
                            asking = false
                            controller.finishAsk()
                        }
                    } else {
                        HudButton("ask", HudGreen) {
                            if (controller.startAsk()) {
                                asking = true
                                note = "listening — tap send when you're done"
                            }
                        }
                        if (live) {
                            Spacer(Modifier.width(6.dp))
                            HudButton("pause", HudAmber) {
                                note = "paused · turn aborted, session held"
                                controller.pause(slug)
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        if (live) {
                            HudButton("halt", HudRed) {
                                note = "halted · turn aborted, queue cleared"
                                controller.halt(slug)
                            }
                        } else {
                            HudButton("close", HudRed) {
                                note = "closing the session…"
                                controller.close(slug)
                            }
                        }
                    }
                }
                if (state.overlayGranted) {
                    Spacer(Modifier.width(6.dp))
                    HudButton("draw", HudGreen) {
                        note = "draw armed — circle on screen, then name it"
                        controller.setDrawMode(true)
                    }
                }
            }
            Text(
                detail,
                color = HudDim,
                fontSize = 9.sp,
                fontFamily = HudMono,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                hint,
                color = when {
                    asking -> HudGreen
                    note != null -> HudAmber
                    else -> HudDim
                },
                fontSize = 9.sp,
                fontFamily = HudMono,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 1.dp),
            )
        }
    }
}

/** "12s", "1m 04s", "1h 02m" — how long the current turn has been going. */
private fun span(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> "${s / 60}m ${"%02d".format(s % 60)}s"
        else -> "${s / 3600}h ${"%02d".format((s % 3600) / 60)}m"
    }
}

@Composable
private fun DragHandle(onDragY: (Float) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(16.dp)
            .pointerInput(Unit) {
                detectDragGestures(onDrag = { change, dragAmount ->
                    change.consume()
                    onDragY(dragAmount.y)
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(44.dp)
                .height(4.dp)
                .background(HudDim.copy(alpha = 0.6f), RoundedCornerShape(2.dp)),
        )
    }
}

@Composable
private fun HudTag(text: String, accent: Color) {
    Surface(color = accent.copy(alpha = 0.16f), shape = RoundedCornerShape(4.dp)) {
        Text(
            text,
            color = accent,
            fontSize = 10.sp,
            fontFamily = HudMono,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun HudButton(label: String, accent: Color, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = accent.copy(alpha = 0.14f),
        contentColor = accent,
        shape = RoundedCornerShape(6.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
    ) {
        Text(label, color = accent, fontSize = 11.sp, fontFamily = HudMono, modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp))
    }
}

// ---------------------------------------------------------------- floating cards

/** A card collapsed into the pill. Order in the list is recency (index 0 = newest). */
private sealed class MinimizedItem {
    data class Deploy(val deploy: CoderController.Deployable) : MinimizedItem()
    data class Observation(val obs: CoderController.Observation) : MinimizedItem()
}

@Composable
private fun MiniButton(glyph: String, accent: Color, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        color = accent.copy(alpha = 0.14f),
        contentColor = accent,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
    ) {
        Text(glyph, color = accent, fontSize = 12.sp, fontFamily = HudMono, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
    }
}

/** The floating panel: reopened card first, then the live deploy and observation cards. */
@Composable
private fun CardsPanel(
    controller: CoderController,
    minimized: List<MinimizedItem>,
    reopened: State<MinimizedItem?>,
    onDeploy: (String) -> Unit,
    onPark: () -> Unit,
    onDismissLiveFeedback: () -> Unit,
    onMinimizeDeploy: (CoderController.Deployable) -> Unit,
    onMinimizeObs: (CoderController.Observation) -> Unit,
    onMinimizeReopened: () -> Unit,
    onDismissReopened: () -> Unit,
) {
    val state by controller.state.collectAsState()
    val r = reopened.value

    // Live deploy card (suppressed while minimized).
    val dep = state.deployReady
    val liveDeploy = if (dep != null && minimized.none { it is MinimizedItem.Deploy && it.deploy.slug == dep.slug }) dep else null

    // Live observation card (fresh and not minimized).
    val fb = state.feedback
    val fresh = fb != null && System.currentTimeMillis() - state.feedbackAt < FEEDBACK_MS
    val liveObs = if (fresh && minimized.none { it is MinimizedItem.Observation && it.obs.id == fb.id }) fb else null

    // Auto-dismiss the live observation after ~8s.
    LaunchedEffect(state.feedbackNonce, liveObs?.id) {
        if (liveObs != null) {
            delay(FEEDBACK_MS)
            onDismissLiveFeedback()
        }
    }

    // A re-expanded observation auto-dismisses too; a re-expanded deploy stays.
    LaunchedEffect(r) {
        if (r is MinimizedItem.Observation) {
            delay(FEEDBACK_MS)
            onDismissReopened()
        }
    }

    Column(horizontalAlignment = Alignment.End) {
        val statusOf = { slug: String -> state.projects.firstOrNull { it.slug == slug }?.status }
        when (r) {
            is MinimizedItem.Deploy -> DeployCard(r.deploy, statusOf(r.deploy.slug), onDeploy = { onDeploy(r.deploy.slug) }, onLater = onPark, onMinimize = onMinimizeReopened)
            is MinimizedItem.Observation -> ObservationCard(r.obs, onDismiss = onDismissReopened, onMinimize = onMinimizeReopened)
            null -> {}
        }
        liveDeploy?.let { d ->
            DeployCard(d, statusOf(d.slug), onDeploy = { onDeploy(d.slug) }, onLater = onPark, onMinimize = { onMinimizeDeploy(d) })
        }
        liveObs?.let { o ->
            ObservationCard(o, onDismiss = onDismissLiveFeedback, onMinimize = { onMinimizeObs(o) })
        }
    }
}

@Composable
private fun DeployCard(
    deploy: CoderController.Deployable,
    status: String?,
    onDeploy: () -> Unit,
    onLater: () -> Unit,
    onMinimize: () -> Unit,
) {
    val failed = status?.contains("fail", ignoreCase = true) == true
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = HudInk,
        contentColor = HudText,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, HudAmber.copy(alpha = 0.6f)),
    ) {
        Column(Modifier.widthIn(max = 330.dp).padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("install ready", color = HudAmber, fontSize = 12.sp, fontFamily = HudMono)
                    Text(
                        "${deploy.slug} · ${deploy.appId} · vc${deploy.versionCode}",
                        color = HudDim,
                        fontSize = 9.sp,
                        fontFamily = HudMono,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                MiniButton("install", HudGreen, onDeploy)
                Spacer(Modifier.width(4.dp))
                MiniButton("later", HudDim, onLater)
                Spacer(Modifier.width(4.dp))
                MiniButton("hide", HudPurple, onMinimize)
            }
            // What the phone is doing with it right now: signing, installing,
            // installed, failed — or the invitation, before anything is tapped.
            val line = when {
                status == null -> "install signs the APK with this phone's key and installs it"
                status == "waiting to install" -> "tap install to update this phone"
                else -> status
            }
            Text(
                line,
                color = if (failed) HudRed else HudDim,
                fontSize = 9.sp,
                fontFamily = HudMono,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun ObservationCard(obs: CoderController.Observation, onDismiss: () -> Unit, onMinimize: () -> Unit) {
    val context = LocalContext.current
    var thumb by remember(obs.id) { mutableStateOf<ImageBitmap?>(null) }

    LaunchedEffect(obs.id, obs.shot) {
        thumb = null
        val rel = obs.shot ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) { loadThumb(context, rel) }
        // The screenshot may still be mid-flush (FUSE writes lag the read): one
        // retry a second later is usually enough, and never worth a crash.
        thumb = loaded ?: run {
            delay(1000)
            withContext(Dispatchers.IO) { loadThumb(context, rel) }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = HudInk,
        contentColor = HudText,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, HudPurple.copy(alpha = 0.55f)),
    ) {
        Row(
            Modifier.widthIn(max = 320.dp).padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb!!,
                    contentDescription = "observation screenshot",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)),
                )
                Spacer(Modifier.width(8.dp))
            }
            Column(Modifier.weight(1f, fill = false)) {
                if (obs.text.isNotBlank()) {
                    Text(
                        obs.text,
                        color = HudText,
                        fontSize = 12.sp,
                        fontFamily = HudMono,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    "filed to ${obs.slug}",
                    color = HudDim,
                    fontSize = 11.sp,
                    fontFamily = HudMono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(6.dp))
            Column {
                MiniButton("close", HudDim, onDismiss)
                Spacer(Modifier.height(4.dp))
                MiniButton("hide", HudPurple, onMinimize)
            }
        }
    }
}

@Composable
private fun MinimizePill(minimized: List<MinimizedItem>, onTap: () -> Unit, onLongPress: () -> Unit, onDragY: (Float) -> Unit) {
    val what = minimized.map { if (it is MinimizedItem.Deploy) "build" else "note" }.distinct().joinToString(", ")
    Row(
        Modifier
            .height(44.dp)
            .pointerInput(Unit) {
                detectDragGestures(onDrag = { change, dragAmount ->
                    change.consume()
                    onDragY(dragAmount.y)
                })
            }
            .clip(RoundedCornerShape(22.dp))
            .background(HudInk)
            .border(1.dp, HudPurple.copy(alpha = 0.8f), RoundedCornerShape(22.dp))
            .combinedClickable(onClick = onTap, onLongClick = onLongPress)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${minimized.size}", color = HudPurple, fontSize = 13.sp, fontFamily = HudMono)
        Spacer(Modifier.width(6.dp))
        Text(what, color = HudDim, fontSize = 10.sp, fontFamily = HudMono)
        Spacer(Modifier.width(6.dp))
        Text("▾", color = HudDim, fontSize = 12.sp)
    }
}

// ---------------------------------------------------------------- observe widget

/**
 * The bottom-left stack: the continuous-mic transcription widget on top, and
 * the observe push-to-talk button beneath it while an observe session is live.
 * Both are compact cards so neither overlaps the observation card (top-right)
 * or the minimize pill (right edge).
 */
@Composable
private fun BottomWidget(controller: CoderController, onDrag: (Float, Float) -> Unit) {
    val state by controller.state.collectAsState()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BottomDragHandle(onDrag)
        TranscriptionWidget(controller)
        if (state.observing) ObserveWidget(controller)
    }
}

/**
 * The bottom stack's grip: drag it anywhere on screen, both axes. A handle rather
 * than the whole card, so the pause/resume and the PTT button keep their own taps.
 */
@Composable
private fun BottomDragHandle(onDrag: (Float, Float) -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(20.dp)
            .pointerInput(Unit) {
                detectDragGestures(onDrag = { change, dragAmount ->
                    change.consume()
                    onDrag(dragAmount.x, dragAmount.y)
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .width(44.dp)
                .height(4.dp)
                .background(HudDim.copy(alpha = 0.6f), RoundedCornerShape(2.dp)),
        )
    }
}

/**
 * The HUD transcription widget: "what did the continuous mic hear" plus a
 * pause/resume control. Always present while the HUD is up (not gated on an
 * observe session); the PTT observe button above is the separate "say something
 * now" affordance. Reuses the notes recorder's mic — no second mic path, and
 * explicit control only (it never auto-starts).
 */
@Composable
private fun TranscriptionWidget(controller: CoderController) {
    val state by controller.state.collectAsState()
    val recording = state.micRecording
    val text = when {
        recording && state.micLiveText.isNotBlank() -> state.micLiveText
        recording -> "listening…"
        state.micLastHeard.isNullOrBlank() -> "mic paused"
        else -> state.micLastHeard!!
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = HudInk,
        contentColor = HudText,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, HudPurple.copy(alpha = 0.5f)),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text,
                color = if (recording) HudPurple else HudDim,
                fontSize = 11.sp,
                fontFamily = HudMono,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    onClick = { controller.toggleMic() },
                    shape = RoundedCornerShape(50),
                    color = if (recording) HudPurple.copy(alpha = 0.30f) else HudPurple.copy(alpha = 0.14f),
                    contentColor = HudPurple,
                    border = BorderStroke(1.dp, HudPurple.copy(alpha = 0.7f)),
                    modifier = Modifier.size(24.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(if (recording) "■" else "▶", color = HudPurple, fontSize = 11.sp, fontFamily = HudMono)
                    }
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    if (recording) "mic live — tap to pause" else "mic paused — tap to resume",
                    color = HudDim,
                    fontSize = 9.sp,
                    fontFamily = HudMono,
                )
            }
        }
    }
}

/**
 * The observe HUD widget: a push-to-talk mic button and a one-line state. It
 * floats over the target app while an observe session is live; the coder is
 * behind it. Tap the mic to start recording, tap again to stop — on stop the
 * comment is transcribed and filed with a screenshot of whatever is on screen.
 */
@Composable
private fun ObserveWidget(controller: CoderController) {
    val state by controller.state.collectAsState()
    val listening = state.observeMicPhase == CoderController.ObserveMicPhase.LISTENING
    val transcribing = state.observeMicPhase == CoderController.ObserveMicPhase.TRANSCRIBING
    val label = when {
        listening -> "listening…"
        transcribing -> "transcribing…"
        !state.observeMicNote.isNullOrBlank() -> state.observeMicNote!!
        else -> "tap to comment"
    }
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = HudInk,
        contentColor = HudText,
        shadowElevation = 10.dp,
        border = BorderStroke(1.dp, HudGreen.copy(alpha = 0.7f)),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                onClick = { controller.toggleObserveComment() },
                shape = RoundedCornerShape(50),
                color = if (listening) HudGreen.copy(alpha = 0.30f) else HudGreen.copy(alpha = 0.14f),
                contentColor = HudGreen,
                border = BorderStroke(1.dp, HudGreen.copy(alpha = 0.7f)),
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        if (listening) "■" else "●",
                        color = HudGreen,
                        fontSize = 13.sp,
                        fontFamily = HudMono,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Column {
                Text(
                    label,
                    color = if (listening) HudGreen else HudDim,
                    fontSize = 11.sp,
                    fontFamily = HudMono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 180.dp),
                )
                state.observeModelLine?.let { line ->
                    Text(
                        line,
                        color = HudDim,
                        fontSize = 9.sp,
                        fontFamily = HudMono,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- ripple

private data class ActiveRipple(val g: HudGestureFeed.Gesture)

@Composable
private fun RippleContent() {
    val ripples = remember { mutableStateListOf<ActiveRipple>() }
    LaunchedEffect(Unit) {
        HudGestureFeed.events.collect { g ->
            ripples += ActiveRipple(g)
            while (ripples.size > 12) ripples.removeAt(0)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(80)
            ripples.removeAll { SystemClock.uptimeMillis() - it.g.at > RIPPLE_MS }
        }
    }
    Canvas(Modifier.fillMaxSize()) {
        ripples.forEach { r ->
            val age = (SystemClock.uptimeMillis() - r.g.at).toFloat() / RIPPLE_MS
            val alpha = (1f - age).coerceIn(0f, 1f)
            val strokeW = 2.5.dp.toPx()
            val start = Offset(r.g.x1, r.g.y1)
            if (r.g.kind == HudGestureFeed.Kind.SWIPE) {
                drawLine(
                    color = HudPurple.copy(alpha = alpha * 0.6f),
                    start = start,
                    end = Offset(r.g.x2, r.g.y2),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }
            val radius = (18f + (1f - alpha) * 26f).dp.toPx()
            drawCircle(
                color = HudPurple.copy(alpha = alpha),
                radius = radius,
                center = start,
                style = Stroke(width = strokeW),
            )
        }
    }
}

private const val RIPPLE_MS = 700L

// ---------------------------------------------------------------- scribble

@Composable
private fun ScribbleContent(
    onDone: (List<ScribbleCapture.Stroke>) -> Unit,
    onCancel: () -> Unit,
) {
    val strokes = remember { mutableStateListOf<ScribbleCapture.Stroke>() }
    val current = remember { mutableStateListOf<ScribbleCapture.Point>() }
    var drawing by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.20f))
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = {
                        current.clear()
                        current += ScribbleCapture.Point(it.x, it.y)
                        drawing = true
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        current += ScribbleCapture.Point(change.position.x, change.position.y)
                    },
                    onDragEnd = {
                        if (current.isNotEmpty()) strokes += ScribbleCapture.Stroke(current.toList())
                        current.clear()
                        drawing = false
                    },
                    onDragCancel = {
                        current.clear()
                        drawing = false
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            strokes.forEach { drawStroke(it.points, HudPurple.copy(alpha = 0.9f)) }
            if (drawing) drawStroke(current.toList(), HudAmber)
        }
        Text(
            "circle what you mean, then name it",
            color = Color.White.copy(alpha = 0.9f),
            fontSize = 14.sp,
            fontFamily = HudMono,
            modifier = Modifier.align(Alignment.TopCenter).padding(top = 44.dp),
        )
        Row(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HudButton("✓ name it", HudGreen) { if (strokes.isNotEmpty()) onDone(strokes.toList()) }
            HudButton("✕ cancel", HudDim) { onCancel() }
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStroke(points: List<ScribbleCapture.Point>, color: Color) {
    if (points.size < 2) return
    val path = Path()
    points.forEachIndexed { i, p ->
        if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    drawPath(path, color, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))
}

// ---------------------------------------------------------------- feedback

private const val FEEDBACK_MS = 8000L

/** Reads the workspace PNG and decodes a small sample for the card; null on any failure. */
private fun loadThumb(context: Context, rel: String): ImageBitmap? {
    val ws = Workspace.saved(context) ?: return null
    val bytes = runCatching { ws.readBytes(rel) }.getOrNull() ?: return null
    if (bytes.isEmpty()) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxDim / (sample shl 1) >= 384) sample = sample shl 1
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }.getOrNull()
}

/**
 * A self-contained Lifecycle + SavedState owner for the overlay's ComposeViews.
 * A bare overlay window has no Activity to supply these, so this stands in: the
 * lifecycle goes straight to RESUMED and the saved-state registry is restored
 * empty, which is all rememberSaveable and LaunchedEffect need to behave.
 */
private class HudWindowOwner : LifecycleOwner, SavedStateRegistryOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateRegistryController.savedStateRegistry

    init {
        // performRestore must run while the lifecycle is still INITIALIZED (the
        // registry attaches to it then), before it is moved to RESUMED.
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }
}
