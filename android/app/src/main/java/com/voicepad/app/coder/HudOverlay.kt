package com.voicepad.app.coder

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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
 * controls (Pause / Steer / Halt), plus the deploy-ready banner and a
 * draw-to-crop mode. Three windows, layered by purpose:
 *
 *  - the strip (top, full-width of the window, wrap-height, draggable);
 *  - the ripple canvas (full-screen, pass-through) that draws vpc gestures;
 *  - the scribble canvas (full-screen, touchable) that records draw-mode strokes.
 *
 * Every window op hops to the main thread; the strip's content re-reads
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
    private var stripY = 0
    private var stripShown = false
    private var scribbleActive = false
    private var started = false

    /** Begins watching the controller and showing/hiding the strip as its state changes. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            controller.state.collect { state -> syncVisibility(state) }
        }
    }

    /** Shows or hides the scribble layer; the controller gates this on the overlay permission. */
    fun setDrawMode(on: Boolean) {
        main.post { if (on) showScribble() else hideScribble() }
    }

    private fun syncVisibility(state: CoderController.UiState) {
        val live = state.busy != null || state.paused != null || state.deployReady != null
        if (live && !stripShown) showStrip()
        else if (!live && stripShown) hideStrip()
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
    }

    private fun screenHeight(): Int =
        app.resources.displayMetrics?.heightPixels ?: 0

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

/** The L0 line plus the three controls, and the deploy banner when one is ready. */
@Composable
private fun StripContent(controller: CoderController, onDragY: (Float) -> Unit) {
    val state by controller.state.collectAsState()
    val slug = state.busy ?: state.paused ?: state.deployReady?.slug ?: state.focused
    val paused = state.paused != null
    val live = state.busy != null
    val sessionLive = live || paused

    val tool = state.events.lastOrNull { it.kind == AgentEvent.Kind.TOOL }
    val lastError = state.events.lastOrNull { it.kind == AgentEvent.Kind.ERROR }
    val l0 = when {
        paused -> "you have control — agent paused"
        lastError != null && live -> lastError.title
        tool != null && live -> tool.title
        live -> state.activity.ifBlank { AgentEvents.headline(state.events) ?: "working…" }
        state.deployReady != null -> "build ready"
        else -> "idle"
    }
    val controlState = when {
        paused -> "paused"
        live -> "agent"
        else -> "you"
    }

    var steerOpen by remember { mutableStateOf(false) }
    var steerText by remember { mutableStateOf("") }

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
                HudTag(controlState, if (paused) HudAmber else if (live) HudPurple else HudDim)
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
                    HudButton("pause", HudAmber) { controller.pause(slug) }
                    Spacer(Modifier.width(6.dp))
                    HudButton("steer", HudPurple) { steerOpen = !steerOpen }
                    Spacer(Modifier.width(6.dp))
                    HudButton("halt", HudRed) { controller.halt(slug) }
                }
                if (state.overlayGranted) {
                    Spacer(Modifier.width(6.dp))
                    HudButton("draw", HudGreen) { controller.setDrawMode(true) }
                }
            }
            if (sessionLive && slug != null && steerOpen) {
                SteerRow(
                    text = steerText,
                    onText = { steerText = it },
                    onSend = { said -> controller.steer(slug, said); steerText = ""; steerOpen = false },
                    onClose = { steerOpen = false; steerText = "" },
                )
            }
            state.deployReady?.let { deploy ->
                DeployBanner(controller, deploy)
            }
        }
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

@Composable
private fun SteerRow(text: String, onText: (String) -> Unit, onSend: (String) -> Unit, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(color = Color(0xFF1D1728), shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f)) {
            BasicTextField(
                value = text,
                onValueChange = onText,
                singleLine = true,
                textStyle = TextStyle(color = HudText, fontSize = 13.sp, fontFamily = HudMono),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(HudPurple),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        Spacer(Modifier.width(8.dp))
        HudButton("send", HudPurple) { if (text.isNotBlank()) onSend(text.trim()) }
        Spacer(Modifier.width(4.dp))
        HudButton("✕", HudDim) { onClose() }
    }
}

@Composable
private fun DeployBanner(controller: CoderController, deploy: CoderController.Deployable) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        androidx.compose.foundation.layout.Box(
            Modifier.fillMaxWidth().height(1.dp).background(HudAmber.copy(alpha = 0.35f)),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "${deploy.appId} ${deploy.versionCode} ready",
            color = HudAmber,
            fontSize = 13.sp,
            fontFamily = HudMono,
            maxLines = 1,
        )
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HudButton("deploy", HudGreen) { controller.deploy(deploy.slug) }
            HudButton("later", HudDim) { controller.parkDeploy() }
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
