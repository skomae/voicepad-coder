package com.voicepad.app.coder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.documentfile.provider.DocumentFile
import com.voicepad.app.AppLog
import com.voicepad.app.RecordingController
import com.voicepad.app.VoicePadApplication
import com.voicepad.app.data.NoteStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/** The live controller, published so the loopback host's debug hooks can reach it. */
@Volatile
var coderController: CoderController? = null

/**
 * Drives the whole loop: write down an idea, hand the project to pi (or
 * claude-code) inside Termux, get the changed project back, put it in a
 * GitHub repo, build it there or on this Mac, install the APK here.
 */
class CoderController(private val context: Context, private val scope: CoroutineScope) {

    /** The three faces of the screen: an idea, a repo, an observation. */
    enum class Mode(val label: String) {
        IDEA("Idea"),
        REPO("Repo"),
        OBSERVE("Observe"),
    }

    /** What the observe HUD widget's push-to-talk mic is doing right now. */
    enum class ObserveMicPhase { IDLE, LISTENING, TRANSCRIBING }

    /** One thing said (and maybe shown) about a running app. */
    data class Observation(
        val id: Long,
        val slug: String,
        val text: String,
        /** Workspace-relative PNG path, when a screenshot rode along. */
        val shot: String? = null,
        val at: Long = System.currentTimeMillis(),
    )

    /** A steering utterance waiting out its six seconds, with the countdown the row draws. */
    data class Steering(
        val id: Long,
        val text: String,
        /** 0..1 of the wait left. */
        val remaining: Float,
    )

    /**
     * A signed APK waiting in the shared apk/ dir: the deploy banner's first-class
     * "ready" state. [appId] is what Deploy installs; [versionCode] comes from the
     * `apk/<slug>-<versionCode>.apk` file name (or the project's when unnamed).
     */
    data class Deployable(val slug: String, val appId: String, val versionCode: Int)

    /**
     * Consent, once per capability, stated precisely. Each flag is toggled
     * independently in onboarding and revocable in Settings; the agent reports
     * a missing capability as a state rather than retrying through a dialog.
     */
    @Serializable
    data class Capabilities(
        val screenControl: Boolean = false,
        val screenCapture: Boolean = false,
        val install: Boolean = false,
        val github: Boolean = false,
        val provider: Boolean = false,
    )

    /** A repo row in the Repo mode list. */
    data class RepoRow(
        val fullName: String,
        val private: Boolean,
        val pushedAt: String?,
        val branch: String,
    )

    data class UiState(
        val projects: List<CoderProject> = emptyList(),
        val workspaceName: String? = null,
        val workspacePath: String? = null,
        val termuxInstalled: Boolean = false,
        val hasToken: Boolean = false,
        val hasApiKey: Boolean = false,
        val agent: AgentSettings = AgentSettings(),
        /** Slug of the project being worked on. */
        val busy: String? = null,
        /** What's happening right now, in words. */
        val activity: String = "",
        val log: String = "",
        val logProject: String? = null,
        /** Parsed agent stream: what it is doing, tool by tool. */
        val events: List<AgentEvent> = emptyList(),
        /** The coder is the screen on top; the app starts here. */
        val visible: Boolean = true,
        val message: String? = null,
        /** An APK is ready to install for this slug. */
        val readyToInstall: String? = null,
        /** Slugs with an APK waiting in the shared folder's apk/ dir. */
        val installable: Set<String> = emptySet(),
        /** `tmux attach …` line for the project's live agent session, when there is one. */
        val attach: String? = null,

        // region Integration state

        val mode: Mode = Mode.IDEA,
        /** The project the modes act on: the last one created, tapped or attached. */
        val focused: String? = null,
        /** The idea being dictated in Idea mode. */
        val draft: String = "",
        /** Persisted: sharpen spoken ideas with the on-device model before sending them. */
        val sharpenIdeas: Boolean = false,
        /** True while the structurer is working ('sharpening…'). */
        val sharpening: Boolean = false,
        /** The model's brief for [draft], when there is one. */
        val sharpened: Spec? = null,
        /** The user tapped 'use my words': never send the brief for this draft. */
        val escaped: Boolean = false,
        /** True when a GGUF is installed, so the sharpening toggle can be offered. */
        val modelReady: Boolean = false,
        /** Utterances waiting in the steering queue. */
        val steering: List<Steering> = emptyList(),
        /** Notes as the prompt library sees them: pinned ones are the saved prompts. */
        val prompts: PromptLibrary = PromptLibrary(),
        /** Observations said in Observe mode (newest last). */
        val observations: List<Observation> = emptyList(),
        /** The observation just filed, surfaced on the HUD as immediate feedback. */
        val feedback: Observation? = null,
        /** Monotonic: every filed observation bumps this, so a same-id row still re-shows. */
        val feedbackNonce: Long = 0L,
        /** When [feedback] was filed (epoch ms); the HUD ages it out after ~8s. */
        val feedbackAt: Long = 0L,
        /** True while the Observe toggle is listening. */
        val observing: Boolean = false,
        /** The observe HUD widget's push-to-talk mic state. */
        val observeMicPhase: ObserveMicPhase = ObserveMicPhase.IDLE,
        /** The last comment filed through the observe widget, for its state line. */
        val observeMicNote: String? = null,
        /** The observe widget's model-status line, mirrored from the speech controller. */
        val observeModelLine: String? = null,
        /** Continuous mic transcription mirrored for the HUD's transcription widget. */
        val micRecording: Boolean = false,
        val micLiveText: String = "",
        /** Last non-blank transcription, held across pause for the widget's display. */
        val micLastHeard: String? = null,
        /** Slugs whose tmux session exists (idle counts: it can take a follow-up). */
        val sessions: Set<String> = emptySet(),
        val repos: List<RepoRow> = emptyList(),
        val reposLoading: Boolean = false,
        val reposError: String? = null,
        val shizukuReady: Boolean = false,
        /** Full names the user watches: the only repos surfaced proactively. */
        val watched: Set<String> = emptySet(),
        /** Repo currently open in the Repo tab's detail view. */
        val selectedRepo: String? = null,
        /** Repo whose prompt-against composer is open (null: none). Opening it starts the mic. */
        val repoPromptFor: String? = null,
        /** The project [repoPromptFor] is bound to, so takes have somewhere to run. */
        val repoPromptSlug: String? = null,
        /** The prompt being spoken or typed for [repoPromptFor]. */
        val repoPromptDraft: String = "",
        /** Every finished utterance for [repoPromptFor], each with its own buttons. */
        val repoTakes: List<Take> = emptyList(),
        /** The agent the deck's send/cue/interrupt buttons target (persisted). */
        val deckAgent: AgentKind = AgentKind.PI,
        /** What warming [repoPromptFor] is doing, in words ("reading skomae/x…"). */
        val repoWarm: String? = null,
        /** Takes waiting for a run to end before anything can take them. */
        val heldTakes: Int = 0,
        /** The agent a live session belongs to (null: nothing is live). */
        val liveAgent: AgentKind? = null,
        val repoDetail: GitHubApi.RepoDetail? = null,
        val repoDetailLoading: Boolean = false,
        val repoDetailError: String? = null,
        /** Whether repos the coder creates start private (else public). */
        val newReposPrivate: Boolean = true,
        /** True once the first-run capabilities screen has been completed. */
        val onboardingDone: Boolean = false,
        /** The capability consent set, shown and edited in onboarding and Settings. */
        val capabilities: Capabilities = Capabilities(),
        /** The Termux doctor ladder (see TermuxDoctor). */
        val doctor: DoctorReport? = null,
        /** True while a doctor probe or a self-fix install is running. */
        val doctorBusy: Boolean = false,
        /** Tail of the toolchain install log while a fix runs. */
        val doctorFixLog: String? = null,
        /** How Termux commands are getting through right now; null until checked. */
        val carrying: Carrying? = null,
        /** The line to paste in Termux when nothing is carrying commands. */
        val bridgeCommand: String? = null,
        /** The transport the user pinned in settings (auto by default). */
        val transportChoice: Transport = Transport.AUTO,
        /** When the current run started, for the status strip's elapsed time. */
        val startedAt: Long = 0L,
        /** Short SHA-256 fingerprint of the phone's signing key, for the L3 artifact. */
        val signer: String? = null,
        /** True when the phone-control AccessibilityService is enabled (the loopback API is up with it). */
        val phoneControlReady: Boolean = false,
        /** Whether 'display over other apps' is granted (the floating HUD needs it). */
        val overlayGranted: Boolean = false,
        /** Draw-to-crop is armed: the scribble overlay is up and capturing strokes. */
        val drawMode: Boolean = false,
        /** Slug whose turn was aborted and held: control is with the user until a steer. */
        val paused: String? = null,
        /** A signed APK is waiting to be installed (the deploy banner). */
        val deployReady: Deployable? = null,
    )

    private val prefs = context.getSharedPreferences("coder", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val apiKey: String get() = prefs.getString("apiKey", "").orEmpty()
    private val token: String get() = prefs.getString("token", "").orEmpty()
    /** The agent run in progress, so Halt can stop it. */
    private var runJob: Job? = null
    /** Slugs whose stop button has been pressed once (next press closes the session). */
    private val armed = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /** Watches for Android's clipboard preview while the coder is on screen. */
    private var clipListener: android.content.ClipboardManager.OnPrimaryClipChangedListener? = null
    private var lastClipClearAt = 0L
    /** Until this time, the clip-clear is skipped so an explicit Copy button's clip survives. */
    private var explicitCopyUntil = 0L

    /** Utterances spoken while a run is live; the ticker delivers what nobody swipes. */
    private val steering = SteeringQueue()
    /** Takes held for some other agent to take, released when the run ends. */
    private val held = java.util.concurrent.ConcurrentLinkedQueue<Held>()
    /** Take ids: monotonic, so a take's identity survives every list update. */
    private val takeIds = java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis())
    /** Project whose warm copy is staged and imported (see [warm]). */
    @Volatile
    private var warmed: String? = null
    private var steerTick: Job? = null
    private var nextObservationId = System.currentTimeMillis()
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** The floating system HUD; created on first use and driven by [state]. */
    private val hud by lazy { HudOverlay(context, this) }
    /** A parked deploy (slug to versionCode) whose banner the user dismissed. */
    private var parkedDeploy: Pair<String, Int>? = null

    /** The push-to-talk mic for the observe HUD widget. */
    private val observeMic by lazy { ObserveMic(context.applicationContext) }

    /** The app's speech controller, whose loaded engine transcribes PTT comments. */
    private val speechController: RecordingController?
        get() = (context.applicationContext as? VoicePadApplication)?.controller

    /** Live input level for the deck's meter; 0 while the mic is closed. */
    val speechLevel: Float get() = speechController?.level ?: 0f

    /** Set when the microphone stopped delivering audio mid-recording (else null). */
    val speechCaptureError: String? get() = speechController?.captureError

    init {
        // The HUD floats over whichever app is in front, so it must watch the
        // state from process start — not from when the coder screen is opened.
        hud.start()
        coderController = this
        // Mirror the speech engine's status into the coder state so the observe
        // widget can show "model loading…" / "model ready" while it works.
        speechController?.let { sc ->
            scope.launch {
                sc.state.collect { s ->
                    val line = when (s.engineStatus) {
                        RecordingController.EngineStatus.Ready -> "model ready"
                        is RecordingController.EngineStatus.Failed -> "model failed"
                        is RecordingController.EngineStatus.Loading -> "model loading…"
                        RecordingController.EngineStatus.Idle -> "model loading…"
                    }
                    _state.update {
                        it.copy(
                            observeModelLine = line,
                            micRecording = s.isRecording,
                            micLiveText = s.liveText,
                            micLastHeard = s.liveText.takeIf(String::isNotBlank) ?: it.micLastHeard,
                        )
                    }
                }
            }
        }
        // Every move the screen shows, one line each — the skeleton of a session
        // when read back later. Only fields that matter are compared, so the
        // live transcript and activity ticker do not flood the log.
        scope.launch {
            var prev = _state.value
            _state.collect { next ->
                if (next != prev) {
                    runCatching { logStateChange(prev, next) }
                    prev = next
                }
            }
        }
    }

    /** Created on first use: constructing it does not load a model. */
    private val structurer by lazy {
        PromptStructurer(File(context.filesDir, "llm"), context.applicationInfo.nativeLibraryDir)
    }

    private val workspace: Workspace? get() = Workspace.saved(context)

    fun open() {
        _state.update { it.copy(visible = true) }
        // The coder screen may be opened long after the process started, e.g.
        // once Termux has been installed or a token pasted elsewhere: re-read
        // the environment so the doctor dialog and empty states are current.
        refresh()
        watchClipboard()
        hud.start()
    }

    fun close() {
        _state.update { it.copy(visible = false, message = null) }
        stopWatchingClipboard()
    }

    /**
     * Android 13 keeps its clipboard preview — the light note bubble with the
     * share icon — floating over whatever is on screen after a copy, and in the
     * coder it lands on the status strip (or on a sheet's buttons). While the
     * coder is up, any new clip is dropped as it arrives, so the preview can
     * never sit on top of the panel. The words are still in the note itself.
     */
    private fun watchClipboard() {
        if (android.os.Build.VERSION.SDK_INT < 33) return
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
        if (clipListener != null) return
        val listener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
            mainHandler.post { clearClip(clipboard) }
        }
        clipListener = listener
        clipboard.addPrimaryClipChangedListener(listener)
        clearClip(clipboard)
    }

    private fun stopWatchingClipboard() {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
        clipListener?.let { clipboard.removePrimaryClipChangedListener(it) }
        clipListener = null
    }

    /**
     * Clearing fires the listener again. A short window after each clear drops
     * that echo, without reading the clip: reading it would show Android's
     * "pasted from your clipboard" toast on every copy.
     */
    private fun clearClip(clipboard: android.content.ClipboardManager) {
        // An explicit Copy button just wrote to the clipboard on purpose: let it survive.
        if (android.os.SystemClock.uptimeMillis() < explicitCopyUntil) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastClipClearAt < CLIP_CLEAR_MS) return
        lastClipClearAt = now
        runCatching { clipboard.clearPrimaryClip() }
    }

    /**
     * The one place an explicit clipboard write is wanted: a Copy button next to
     * a command line (doctor setup commands, tmux attach). Everything else stays
     * copy-free — the watch above still drops implicit clips. Toasts "copied".
     */
    fun copyExplicit(text: String, confirmation: String = "copied") {
        val clipboard = context.getSystemService(android.content.ClipboardManager::class.java) ?: return
        explicitCopyUntil = android.os.SystemClock.uptimeMillis() + 2000L
        runCatching {
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("VoicePad Coder command", text))
        }
        toast(confirmation)
    }

    /** "tmux attach" tap: put the attach line on the clipboard, ready to paste in Termux. */
    fun copyAttach(line: String) = copyExplicit(line, "Copied — paste in Termux: $line")

    /** Bring Termux up (or its F-Droid page when it is missing). */
    fun openTermux() = TermuxDoctor.openTermux(context)

    fun refresh() {
        if (prefs.contains("workspaceTree") && Workspace.saved(context) == null) Workspace.forget(context)
        _state.update {
            it.copy(
                workspaceName = workspace?.displayName,
                workspacePath = workspace?.realPath,
                termuxInstalled = TermuxBridge.installed(context),
                hasToken = token.isNotBlank(),
                hasApiKey = apiKey.isNotBlank(),
                phoneControlReady = isPhoneControlEnabled(),
                overlayGranted = canDrawOverlays(),
            )
        }
        // Once the accessibility service is on, the loopback control server
        // should just be up, so the agent's `vpc` calls work without the user
        // remembering a "start host" step. Idempotent: start() re-enters the
        // already-running service harmlessly. The vpc wrapper in Termux is
        // installed (and smoke-tested) at the same moment.
        if (isPhoneControlEnabled()) {
            CoderHostService.start(context)
            workspace?.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptVpcSmoke(it)) }
        }
        // Listing the shared folder and probing Shizuku both cross process
        // boundaries; keep them off the UI thread.
        scope.launch(Dispatchers.IO) {
            val slugs = apkSlugs()
            val ready = runCatching { structurer.findModel() != null }.getOrDefault(false)
            val shizuku = ScreenCapture.hasPermission()
            val signer = _state.value.signer
                ?: runCatching { CoderKeystore.forApp(context).fingerprint }.getOrNull()?.take(12)
            _state.update {
                it.copy(
                    installable = slugs,
                    modelReady = ready,
                    shizukuReady = shizuku,
                    signer = signer,
                    deployReady = deployable(),
                )
            }
            // How commands reach Termux is a fact the strip has to show.
            scope.launch(Dispatchers.IO) { ensureTransport() }
            // Sessions outlive this process: ask Termux which ones are still up.
            probeSessions()
        }
    }

    private var transportChecked = false

    /**
     * Decides how Termux commands get through, once per process (or on demand).
     * A live daemon heartbeat means the queue; otherwise the intent path has to
     * prove itself by writing a nonce into the shared folder. Silence there is
     * the OEM block, and it has to be visible — not a permanent "Sending to pi…".
     */
    private suspend fun ensureTransport() {
        val ws = workspace ?: return
        TermuxTransport.attach(ws)
        TermuxTransport.load(context)
        runCatching { JobQueue(ws).installDaemon(context) }
            .onFailure { AppLog.w("transport", "daemon script not written: ${it.message}") }
        TermuxTransport.evaluate(force = true)
        if (TermuxTransport.carrying != Carrying.QUEUE && !transportChecked && TermuxTransport.forced != Transport.QUEUE) {
            transportChecked = true
            val answered = runCatching { TermuxBridge.probeIntent(context, ws) }.getOrDefault(false)
            TermuxTransport.intentBlocked = !answered
            TermuxTransport.evaluate(force = true)
            AppLog.i(
                "transport",
                if (answered) "the intent path answered" else "the intent path never answered — Termux cannot be started this way",
            )
        }
        publishTransport()
    }

    private fun publishTransport() {
        val carrying = TermuxTransport.evaluate()
        val command = TermuxTransport.daemonCommand()
        _state.update {
            it.copy(carrying = carrying, bridgeCommand = command, transportChoice = TermuxTransport.forced)
        }
    }

    /** Pins the carrier in settings; auto is the default and follows the evidence. */
    fun setTransport(kind: Transport) {
        TermuxTransport.setForced(context, kind, workspace)
        transportChecked = false
        publishTransport()
        AppLog.i("transport", "set to ${kind.name.lowercase()} · ${TermuxTransport.describe()}")
        toast(TermuxTransport.describe().take(160))
        scope.launch(Dispatchers.IO) { ensureTransport() }
    }

    private var probingSessions = false
    private var lastProbeAt = 0L

    /**
     * Picks live agent sessions back up, so the HUD (and the strip's check-in)
     * still shows a session that was started before the app restarted. A probe
     * that never answers releases the flag on its own — a dead Termux must not
     * wedge the next refresh.
     */
    fun probeSessions() {
        if (probingSessions) return
        val s = _state.value
        val slugs = s.projects.map { it.slug }
        if (slugs.isEmpty() || !TermuxBridge.installed(context)) return
        if (System.currentTimeMillis() - lastProbeAt < 15_000) return
        probingSessions = true
        lastProbeAt = System.currentTimeMillis()
        val sent = runCatching {
            TermuxBridge.runWithResult(context, TermuxBridge.scriptSessionList(slugs)) { out, _, _ ->
                probingSessions = false
                applyLiveSessions(out)
            }
        }.getOrElse { e ->
            AppLog.w("session", "probe failed: ${e.message}")
            probingSessions = false
            false
        }
        if (!sent) {
            probingSessions = false
            return
        }
        scope.launch {
            delay(10_000)
            probingSessions = false
        }
    }

    private fun applyLiveSessions(stdout: String) {
        val live = stdout.lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("live ") }
            .map { it.removePrefix("live ").trim() }
            .filter { it.isNotBlank() }
            .toSet()
        val s = _state.value
        // A run in flight (or one held) is live even before tmux answers.
        val next = live + listOfNotNull(s.busy, s.paused)
        if (next != s.sessions) {
            AppLog.i("session", if (next.isEmpty()) "no live sessions" else "live: ${next.joinToString(", ")}")
            _state.update { it.copy(sessions = next) }
        }
    }

    /** The UI's own check-in after the Shizuku permission dialog closes. */
    fun refreshShizuku() {
        scope.launch(Dispatchers.IO) {
            _state.update { it.copy(shizukuReady = ScreenCapture.hasPermission()) }
        }
    }

    /** Asks Shizuku for its permission (its dialog, not ours). */
    fun requestShizuku(activity: Activity) {
        ScreenCapture.requestPermission(activity)
        refreshShizuku()
    }

    // region Phone control

    /** Whether VoicePad's accessibility service is currently enabled on the device. */
    fun isPhoneControlEnabled(): Boolean {
        val expected = "${context.packageName}/com.voicepad.app.coder.CoderAccessibilityService"
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    /** Re-reads the accessibility switch and updates the settings row. */
    fun refreshPhoneControl() {
        _state.update { it.copy(phoneControlReady = isPhoneControlEnabled()) }
    }

    /** Starts the loopback control server as a foreground service. */
    fun startPhoneControl(activity: Activity? = null) {
        // The FGS notification needs this runtime permission on Android 13+.
        if (activity != null && Build.VERSION.SDK_INT >= 33) {
            activity.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 0)
        }
        CoderHostService.start(context)
        refreshPhoneControl()
    }

    /** Stops the loopback control server. */
    fun stopPhoneControl() {
        CoderHostService.stop(context)
        refreshPhoneControl()
    }

    /** Deep-links to the system accessibility screen so the user can enable the service. */
    fun openAccessibilitySettings(activity: Activity? = null) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            if (activity != null) activity.startActivity(intent) else context.startActivity(intent)
        }
    }

    // endregion

    // region HUD overlay

    /** Whether 'display over other apps' is currently granted (the floating HUD needs it). */
    fun canDrawOverlays(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || Settings.canDrawOverlays(context)

    /** Re-reads the overlay grant and updates the settings row. */
    fun refreshOverlay() {
        _state.update { it.copy(overlayGranted = canDrawOverlays()) }
    }

    /** Deep-links to the 'display over other apps' screen for this app. */
    fun openOverlaySettings(activity: Activity? = null) {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            if (activity != null) activity.startActivity(intent) else context.startActivity(intent)
        }
    }

    /** Arms/disarms draw-to-crop; unavailable (with a reason) until the overlay is granted. */
    fun setDrawMode(on: Boolean) {
        if (on && !canDrawOverlays()) {
            say("Allow \"display over other apps\" for VoicePad Coder first — draw mode and the deploy banner need it.")
            return
        }
        _state.update { it.copy(drawMode = on) }
        hud.setDrawMode(on)
    }

    /**
     * Pause: abort the turn and hold. The tmux session, its queue and its context
     * all survive; a steer resumes (handing control back to the agent). Distinct
     * from Halt, which clears the queue on top of aborting.
     */
    fun pause(slug: String) {
        val shared = workspace?.realPath
        AppLog.i("hud", "[$slug] pause · turn aborted, session held")
        runJob?.cancel()
        runJob = null
        _state.update {
            it.copy(busy = null, activity = "", paused = slug, message = "Paused: the turn was aborted and held — steer to resume.")
        }
        update(slug) { it.copy(status = "Paused") }
        if (shared != null) {
            scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptAbort(shared, slug)) }
        }
    }

    /** Installs the waiting APK via Shizuku, then relaunches the target app. */
    fun deploy(slug: String) {
        parkedDeploy = null
        AppLog.i("hud", "install $slug from the ready card")
        install(slug, relaunch = true)
    }

    /** Later: dismiss the banner, keep the 'waiting to install' project state. */
    fun parkDeploy() {
        val d = _state.value.deployReady ?: return
        AppLog.i("hud", "park ${d.slug} vc${d.versionCode} — installed later")
        parkedDeploy = d.slug to d.versionCode
        _state.update { it.copy(deployReady = null) }
    }

    /**
     * Draw mode released: file an observation — transcript (the named strokes), a
     * screenshot, and the strokes themselves — through the existing observe() path,
     * so it lands in the project notes and reaches the agent as a steer or follow-up.
     */
    fun submitScribble(named: List<ScribbleCapture.NamedStroke>) {
        setDrawMode(false)
        val description = ScribbleCapture.describe(named)
        android.util.Log.i("CoderController", "scribble: $description")
        val slug = _state.value.busy ?: _state.value.paused ?: _state.value.focused
        if (slug == null) {
            say("Named ${named.size} stroke${if (named.size == 1) "" else "s"} — no project yet to file the note in.")
            return
        }
        observe(slug, description, screenshot = true)
    }

    // endregion

    fun dismissMessage() = _state.update { it.copy(message = null) }

    // region Settings

    fun setToken(value: String) {
        prefs.edit().putString("token", value.trim()).apply()
        _state.update { it.copy(hasToken = value.isNotBlank()) }
    }

    /** Toggles a repo in/out of the watched allow-list (persisted as JSON). */
    fun toggleWatched(fullName: String) {
        val watched = _state.value.watched.toMutableSet()
        if (!watched.add(fullName)) watched.remove(fullName)
        prefs.edit().putString("watched", RepoAllowlist.encode(watched)).apply()
        _state.update { it.copy(watched = watched) }
    }

    /** Whether repos the coder creates start private (else public). */
    fun setNewReposPrivate(private: Boolean) {
        prefs.edit().putBoolean("newReposPrivate", private).apply()
        _state.update { it.copy(newReposPrivate = private) }
    }

    fun setApiKey(value: String) {
        prefs.edit().putString("apiKey", value.trim()).apply()
    }

    fun setAgent(settings: AgentSettings) {
        prefs.edit().putString("agent", json.encodeToString(AgentSettings.serializer(), settings)).apply()
        _state.update { it.copy(agent = settings) }
    }

    /**
     * Sharpen spoken ideas with the on-device model before they reach the
     * agent. Off by default: the words the user said are the words that work,
     * and a 0.5B model is a nice-to-have, never a gate.
     */
    fun setSharpenIdeas(on: Boolean) {
        prefs.edit().putBoolean("sharpenIdeas", on).apply()
        _state.update { it.copy(sharpenIdeas = on, sharpened = if (on) it.sharpened else null, escaped = false) }
    }

    fun pickWorkspace(uri: Uri) {
        val saved = Workspace.save(context, uri)
        if (saved == null) {
            _state.update {
                it.copy(message = "That folder can't be shared with Termux. Pick one on this phone's storage (Documents/VoicePadCoder).")
            }
            return
        }
        refresh()
        _state.update { it.copy(message = "Projects live in ${saved.realPath}.") }
    }

    fun termuxSetupCommand(): String = TermuxBridge.setupHint()
    fun termuxInstalled(): Boolean = TermuxBridge.installed(context)

    // endregion

    // region Onboarding

    /** Marks the first-run capabilities screen as done; the coder screen is next. */
    fun completeOnboarding() {
        prefs.edit().putBoolean("onboardingDone", true).apply()
        _state.update { it.copy(onboardingDone = true) }
    }

    /** Persists the capability consent set (toggled in onboarding and Settings). */
    fun setCapabilities(capabilities: Capabilities) {
        prefs.edit().putString("capabilities", json.encodeToString(Capabilities.serializer(), capabilities)).apply()
        _state.update { it.copy(capabilities = capabilities) }
    }

    /** The Activity hosting the coder screen, kept for runtime permission re-requests. */
    @Volatile
    private var hostActivity: Activity? = null

    /** Requests the RUN_COMMAND runtime permission (dangerous) when not yet granted. */
    fun ensureTermuxPermission(activity: Activity) {
        hostActivity = activity
        if (!hasTermuxPermission()) activity.requestPermissions(arrayOf(TermuxBridge.RUN_COMMAND_PERMISSION), 0)
    }

    /** Whether Termux's RUN_COMMAND runtime permission is currently granted. */
    fun hasTermuxPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(context, TermuxBridge.RUN_COMMAND_PERMISSION) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * Runs the Termux doctor: the ordered ladder in [TermuxDoctor]. The package
     * and RUN_COMMAND-permission checks are app-side; the rest ride a background
     * RUN_COMMAND whose answer is a file (`logs/doctor.txt`) written with `sync`
     * and read back through the shared workspace. The readback polls for this
     * run's nonce, so a FUSE flush that takes a moment is tolerated instead of
     * being reported as "couldn't reach Termux".
     */
    fun runDoctor() {
        if (_state.value.doctorBusy) return
        TermuxTransport.evaluate(force = true)
        val installed = TermuxDoctor.installed(context)
        val granted = hasTermuxPermission()
        val shared = workspace?.realPath
        val hasWorkspace = shared != null
        if (!installed) {
            _state.update { it.copy(doctor = doctorReport(false, granted, null, hasWorkspace), doctorBusy = false) }
            return
        }
        _state.update { it.copy(doctorBusy = true, doctorFixLog = null) }
        val nonce = java.util.UUID.randomUUID().toString()
        TermuxBridge.run(context, TermuxDoctor.probeScript(shared, nonce))
        scope.launch { readBackDoctor(installed, granted, hasWorkspace, nonce) }
    }

    /** The doctor with the live transport state folded in (see [TermuxTransport]). */
    private fun doctorReport(installed: Boolean, granted: Boolean, probe: String?, hasWorkspace: Boolean): DoctorReport =
        TermuxDoctor.report(
            installed = installed,
            permissionGranted = granted,
            probe = probe,
            hasWorkspace = hasWorkspace,
            transport = TermuxTransport.describe(),
            daemonCommand = TermuxTransport.daemonCommand(),
        )

    /** Polls `logs/doctor.txt` for this run's nonce, then parses the ladder. */
    private suspend fun readBackDoctor(installed: Boolean, granted: Boolean, hasWorkspace: Boolean, nonce: String) {
        val ws = workspace
        val rel = "${WorkspacePaths.LOGS}/doctor.txt"
        val deadline = System.currentTimeMillis() + 8000
        while (System.currentTimeMillis() < deadline) {
            delay(400)
            if (!_state.value.doctorBusy) return
            val text = ws?.readText(rel)?.trim().orEmpty()
            if (text.isNotBlank() && text.contains(nonce)) {
                _state.update { it.copy(doctor = doctorReport(installed, granted, text, hasWorkspace), doctorBusy = false) }
                return
            }
        }
        if (_state.value.doctorBusy) {
            _state.update { it.copy(doctor = doctorReport(installed, granted, null, hasWorkspace), doctorBusy = false) }
        }
    }

    /** Runs the fix for one doctor step. */
    fun applyDoctorFix(stepId: String) {
        when (stepId) {
            TermuxDoctor.RUNG_INSTALLED -> TermuxDoctor.openFdroid(context)
            TermuxDoctor.RUNG_PERMISSION -> hostActivity?.let { ensureTermuxPermission(it) }
            TermuxDoctor.RUNG_BOOT -> TermuxDoctor.openTermux(context)
            TermuxDoctor.RUNG_EXT -> {
                toast("Run in Termux: ${TermuxDoctor.ALLOW_EXTERNAL_LINE}")
                TermuxDoctor.openTermux(context)
            }
            TermuxDoctor.RUNG_STORAGE -> TermuxDoctor.openTermux(context)
            // The bridge line is copied before Termux opens: the paste happens there.
            TermuxDoctor.RUNG_TRANSPORT -> {
                _state.value.doctor?.steps?.firstOrNull { it.id == stepId }?.command?.let {
                    copyExplicit(it)
                    toast("bridge command copied — paste it in Termux")
                }
                TermuxDoctor.openTermux(context)
            }
            TermuxDoctor.RUNG_TOOLCHAIN, TermuxDoctor.RUNG_PI -> {
                if (_state.value.doctorBusy) return
                _state.update { it.copy(doctorBusy = true, doctorFixLog = null) }
                val ws = workspace
                TermuxBridge.run(context, TermuxDoctor.installScript(ws?.realPath))
                scope.launch {
                    val rel = "${WorkspacePaths.LOGS}/install.log"
                    val deadline = System.currentTimeMillis() + 300_000
                    var last: String? = null
                    while (System.currentTimeMillis() < deadline) {
                        delay(1000)
                        if (!_state.value.doctorBusy) return@launch
                        val text = ws?.readText(rel)?.trim().orEmpty()
                        if (text.isNotBlank()) last = text
                        if (text.contains("vpc-install-done")) break
                    }
                    _state.update { it.copy(doctorBusy = false, doctorFixLog = last?.takeLast(600)) }
                    runDoctor()
                }
            }
        }
    }

    /** Probes the chosen provider+model with a one-token call; `ok` or the verbatim error. */
    fun testProvider(provider: Provider, model: String, key: String, baseUrl: String, onDone: (String) -> Unit) {
        scope.launch(Dispatchers.IO) {
            val result = runCatching { ProviderProbe.test(provider, model.trim(), key.trim(), baseUrl.trim()) }
                .getOrElse { it.message ?: it.javaClass.simpleName }
            withContext(Dispatchers.Main) { onDone(result) }
        }
    }

    /** Tests with the already-stored key (the key itself is write-only by design). */
    fun testStoredProvider(provider: Provider, model: String, onDone: (String) -> Unit) {
        val key = apiKey
        if (key.isBlank()) { onDone("no key set"); return }
        testProvider(provider, model, key, _state.value.agent.baseUrl, onDone)
    }

    // endregion

    // region Projects

    fun newProject(idea: String) = createProject(idea, vibeAfter = false)

    /**
     * Writes the project out of the template, imports it into Termux, and —
     * when [vibeAfter] — hands it straight to the agent. Nothing here blocks
     * the caller: the template work is on IO.
     */
    fun createProject(idea: String, vibeAfter: Boolean = false) {
        val text = idea.trim()
        if (text.isEmpty()) return
        val ws = workspace
        if (ws == null) {
            _state.update { it.copy(message = "Choose a project folder first (the gear icon).") }
            return
        }
        val existing = _state.value.projects
        val slug = uniqueSlug(Slugs.slug(text), existing.map { it.slug }.toSet())
        val appId = Slugs.appId(slug, existing.map { it.appId }.toSet())
        val project = CoderProject(
            slug = slug,
            name = Slugs.displayName(text),
            appId = appId,
            idea = text,
            status = "Writing the project…",
        )
        save(existing + project)
        setFocus(slug)
        _state.update { it.copy(sharpening = false) }

        scope.launch(Dispatchers.IO) {
            val ok = ws.materialiseTemplate(WorkspacePaths.staging(slug), project.name, appId, text)
            if (!ok) {
                update(slug) { it.copy(status = "Could not write the project files.") }
                return@launch
            }
            // The direction file exists from the first moment, so the session
            // flag always points at something and an empty direction is valid.
            ws.writeText("${WorkspacePaths.staging(slug)}/${Direction.PATH}", project.direction)
            val imported = withContext(Dispatchers.IO) {
                ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImport(it, slug)) } == true
            }
            update(slug) {
                it.copy(status = if (imported) "Ready to vibe" else "Ready (Termux picks it up on the first run)")
            }
            if (vibeAfter) vibe(slug)
        }
    }

    fun deleteProject(slug: String) {
        val ws = workspace
        save(_state.value.projects.filterNot { it.slug == slug })
        armed.remove(slug)
        if (_state.value.focused == slug) setFocus(null)
        _state.update { it.copy(sessions = it.sessions - slug, observations = it.observations.filterNot { o -> o.slug == slug }) }
        scope.launch(Dispatchers.IO) {
            TermuxBridge.run(context, TermuxBridge.scriptSessionKill(slug))
            ws?.delete(TermuxBridge.sessionDir(slug))
            ws?.delete(WorkspacePaths.staging(slug))
            ws?.delete(WorkspacePaths.export(slug))
            ws?.delete(WorkspacePaths.apk(slug))
            ws?.delete(WorkspacePaths.log(slug))
        }
    }

    /** Rebuilds the staged copy from the template, keeping the idea and the name. */
    fun resetTemplate(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        armed.remove(slug)
        scope.launch(Dispatchers.IO) {
            // The session's working directory is about to be replaced.
            TermuxBridge.run(context, TermuxBridge.scriptSessionKill(slug))
            ws.clearDir(WorkspacePaths.staging(slug))
            ws.materialiseTemplate(WorkspacePaths.staging(slug), project.name, project.appId, project.idea)
            ws.writeText("${WorkspacePaths.staging(slug)}/${Direction.PATH}", project.direction)
            ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImport(it, slug)) }
            update(slug) { it.copy(status = "Template restored") }
        }
    }

    // endregion

    // region Voice, observation and steering

    fun setMode(mode: Mode) {
        _state.update { it.copy(mode = mode) }
        if (mode == Mode.REPO && _state.value.repos.isEmpty()) refreshRepos()
    }

    fun focusProject(slug: String) = setFocus(slug)

    /** The focused project is remembered across launches. */
    private fun setFocus(slug: String?) {
        prefs.edit().putString("focused", slug).apply()
        _state.update { it.copy(focused = slug) }
    }

    /** Typing in the idea card. Any edit invalidates the model's brief. */
    fun setDraft(text: String) {
        _state.update { it.copy(draft = text, sharpened = null, escaped = false) }
    }

    /** The microphone stopped: fold what it heard into the draft, then sharpen if asked. */
    fun addTranscript(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        val draft = _state.value.draft
        setDraft(if (draft.isBlank()) said else "$draft $said")
        sharpenDraft()
    }

    /** Runs the on-device model over the draft. Never blocks the UI; never throws. */
    fun sharpenDraft() {
        val s = _state.value
        val text = s.draft.trim()
        if (!s.sharpenIdeas || text.isEmpty() || s.sharpening) return
        _state.update { it.copy(sharpening = true, sharpened = null, escaped = false) }
        scope.launch {
            val spec = structurer.structure(text)
            // A draft typed over while the model was thinking wins.
            _state.update { state ->
                if (state.draft.trim() == text) state.copy(sharpening = false, sharpened = spec)
                else state.copy(sharpening = false)
            }
        }
    }

    /** 'model didn't help, use my words'. */
    fun useMyWords() = _state.update { it.copy(escaped = true) }

    /** The text Create & vibe sends: the brief when it is real and not escaped, else the words. */
    fun ideaToSend(): String {
        val s = _state.value
        return Ideas.toSend(s.draft, s.sharpened, s.escaped)
    }

    fun createAndVibe() {
        val text = ideaToSend().trim()
        if (text.isEmpty()) return
        _state.update { it.copy(draft = "", sharpened = null, escaped = false) }
        createProject(text, vibeAfter = true)
    }

    fun createFromDraft() {
        val text = ideaToSend().trim()
        if (text.isEmpty()) return
        _state.update { it.copy(draft = "", sharpened = null, escaped = false) }
        createProject(text, vibeAfter = false)
    }

    /**
     * One utterance, routed. This is the single entry point the screen and the
     * (future) wake word use, so every route — idea, repo, observation,
     * screenshot, build, install, halt, steering — is decided in one place.
     */
    fun handleUtterance(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        val intent = VoiceActions.parse(said)
        val s = _state.value
        val slug = s.focused ?: s.projects.lastOrNull()?.slug
        val action = UtteranceRouter.route(
            intent,
            RoutingContext(
                hasFocusedProject = slug != null,
                hasRepo = slug?.let { project(it)?.repo } != null,
                running = s.busy != null,
                liveSession = slug != null && slug in s.sessions,
                observing = s.mode == Mode.OBSERVE,
            ),
            said,
        )
        when (action) {
            is UtteranceAction.CreateApp -> startIdea(action.idea)
            is UtteranceAction.OpenRepo -> {
                val target = action.target ?: slug?.let { project(it)?.repo }
                if (target.isNullOrBlank()) say("Say the repo as owner/name, e.g. skomae/my-app.")
                else openRepo(target)
            }
            is UtteranceAction.Observe -> if (slug != null) observe(slug, action.note, action.screenshot || s.observing)
            UtteranceAction.Screenshot -> if (slug != null) observe(slug, "", screenshot = true)
            is UtteranceAction.Build -> buildInCi(slug ?: return)
            UtteranceAction.Install -> install(slug ?: return)
            UtteranceAction.Halt -> halt(s.busy ?: slug ?: return)
            is UtteranceAction.QueueSteering -> queueSteer(action.text)
            is UtteranceAction.FollowUp -> askAgent(action.text)
            UtteranceAction.Status -> reportStatus()
            UtteranceAction.NeedProject -> say("Pick or create a project first — the idea card is one tap away.")
            UtteranceAction.NothingRunning -> say("Nothing is running.")
        }
    }

    /**
     * A spoken follow-up for the work in front of you.
     *
     * While a turn runs the words steer it; a held session (paused or halted)
     * takes them as the next task with its context intact; with no session yet
     * they become a fresh prompt for the same project. Nothing here starts a new
     * project, so "and make the button bigger" cannot fork the work.
     */
    fun askAgent(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        val s = _state.value
        val slug = s.busy ?: s.paused ?: s.focused
        if (slug == null) {
            say("Pick or create a project first.")
            return
        }
        AppLog.i("ask", "[$slug] ${said.take(2000)}")
        when {
            // steer() also hands a held session back its control.
            s.busy == slug || s.paused == slug -> {
                steer(slug, said)
                say("Said into the session.")
            }
            slug in s.sessions -> {
                followUp(slug, said)
                say("Follow-up queued on $slug.")
            }
            else -> vibe(slug, said)
        }
    }

    /** "what's it doing" — one line, answered from the run's own events. */
    fun statusLine(): String {
        val s = _state.value
        val slug = s.busy ?: s.paused ?: s.focused
        val phase = when {
            s.busy != null -> "working"
            s.paused != null -> "held"
            slug != null && slug in s.sessions -> "idle"
            else -> "nothing running"
        }
        val parts = buildList {
            add(if (slug != null) "$slug · $phase" else phase)
            if (s.busy != null && s.startedAt > 0) add("${(System.currentTimeMillis() - s.startedAt) / 1000}s")
            if (s.events.isNotEmpty()) add(AgentEvents.tally(s.events).line)
            if (s.steering.isNotEmpty()) add("${s.steering.size} queued")
            AgentEvents.headline(s.events)?.let { add("last: $it") }
        }
        return parts.joinToString(" · ")
    }

    fun reportStatus() {
        val line = statusLine()
        AppLog.i("status", line)
        say(line)
    }

    /** The HUD's "ask": open the mic for one follow-up, no second mic path. */
    fun startAsk(): Boolean {
        val sc = speechController ?: return false
        if (!hasMicPermission()) {
            say("Allow microphone access to ask.")
            return false
        }
        if (sc.state.value.isRecording) return true
        sc.ensureEngineLoaded()
        sc.skipHeardText()
        sc.start()
        return true
    }

    /** The HUD's "ask" again: stop, take the words, hand them to the agent. */
    fun finishAsk() {
        val sc = speechController ?: return
        val said = sc.state.value.liveText
        sc.stop()
        if (said.isBlank()) {
            say("Nothing was picked up.")
            return
        }
        askAgent(said)
    }

    /** "make me an app that …": sharpen when the setting is on, then create. */
    private fun startIdea(raw: String) {
        val said = raw.trim()
        if (said.isEmpty()) return
        val s = _state.value
        _state.update { it.copy(draft = said, sharpened = null, escaped = false, mode = Mode.IDEA) }
        if (!s.sharpenIdeas || !s.modelReady) {
            createProject(said, vibeAfter = false)
            return
        }
        _state.update { it.copy(sharpening = true) }
        scope.launch {
            val spec = structurer.structure(said)
            _state.update { it.copy(sharpening = false, sharpened = spec) }
            createProject(spec.text.ifBlank { said }, vibeAfter = false)
        }
    }

    /**
     * A spoken (or tapped) observation about the focused app: a screenshot
     * when asked, a markdown entry in the project's notes, and — when the
     * agent can hear it — the note as a steer (mid-run) or a follow-up.
     */
    fun observe(slug: String, note: String, screenshot: Boolean = false) {
        val text = note.trim()
        setFocus(slug)
        // An observe session always grabs a frame: the target app is what is on
        // screen, and every comment should reach the agent with a picture.
        val wantShot = screenshot || _state.value.observing
        scope.launch(Dispatchers.IO) {
            val shot = if (wantShot) captureInto(slug) else null
            if (text.isEmpty() && shot == null) return@launch
            val row = Observation(id = ++nextObservationId, slug = slug, text = text, shot = shot)
            _state.update { it.copy(observations = it.observations + row) }
            setFeedback(row)
            appendNote(slug, text, shot)
            deliverObservation(slug, text, shot)
        }
    }

    /** Takes a screenshot and files it in the project's notes; workspace-relative path or null. */
    fun captureShot(slug: String) {
        scope.launch(Dispatchers.IO) {
            val shot = captureInto(slug)
            if (shot != null) {
                val row = Observation(id = ++nextObservationId, slug = slug, text = "", shot = shot)
                _state.update { it.copy(observations = it.observations + row) }
                setFeedback(row)
                appendNote(slug, "", shot)
                toast("Screenshot saved to notes")
            }
        }
    }

    /**
     * Surfaces the just-filed observation on the HUD: the overlay shows it as
     * immediate feedback and ages it out after ~8s. The nonce guarantees a new
     * observation re-triggers the card even when it reuses the previous id.
     */
    private fun setFeedback(obs: Observation) {
        _state.update {
            it.copy(feedback = obs, feedbackNonce = it.feedbackNonce + 1, feedbackAt = System.currentTimeMillis())
        }
    }

    /** Dismisses the observation-feedback card without touching the filed note. */
    fun dismissFeedback() {
        _state.update { it.copy(feedback = null) }
    }

    /**
     * Observe mode's big toggle. Turning it on launches the built target app
     * (dev.vibed.<slug>) to the front, drops the coder behind it, and leaves the
     * HUD observe widget floating on top; the push-to-talk mic on that widget is
     * what records, never an always-on listener. The foreground service is given
     * the microphone type so the background PTT stays legal.
     */
    fun setObserving(on: Boolean) {
        if (on) {
            val slug = _state.value.focused ?: _state.value.busy
            _state.update { it.copy(observing = true, mode = Mode.OBSERVE) }
            CoderHostService.setMicrophone(context, true)
            // The observe mic needs the speech engine; start it loading now (the
            // notes-screen setup gate doesn't apply here) so it's ready to talk.
            speechController?.ensureEngineLoaded()
            if (slug == null) {
                say("Pick a project first — observations need somewhere to live.")
                return
            }
            launchTarget(slug)
        } else {
            stopObserveMic()
            _state.update {
                it.copy(observing = false, observeMicPhase = ObserveMicPhase.IDLE, observeMicNote = null)
            }
            CoderHostService.setMicrophone(context, false)
        }
    }

    /** Brings the built target app to the front so it can be observed; the coder falls behind and the HUD stays on top. */
    private fun launchTarget(slug: String) {
        val project = project(slug)
        val appId = project?.appId ?: Slugs.appId(slug, emptySet())
        if (!ApkInstaller.installed(context, appId)) {
            say("Nothing installed for ${project?.name ?: slug} yet — build and install it first.")
            return
        }
        // startActivity from the loopback server thread is fine with NEW_TASK,
        // but hop to main so the transition is ordered with the HUD state change.
        mainHandler.post { ApkInstaller.open(context, appId) }
    }

    /** The observe HUD widget's mic button: tap to start, tap again to stop. */
    fun toggleObserveComment() {
        if (!_state.value.observing) return
        if (observeMic.isRecording) stopObserveComment() else startObserveComment()
    }

    private fun hasMicPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED

    /**
     * The HUD transcription widget's pause/resume: reuses the notes recorder's
     * mic path ([RecordingController.toggle]) rather than a second mic. Explicit
     * control only — it never auto-starts.
     */
    fun toggleMic() {
        val sc = speechController ?: return
        if (sc.state.value.isRecording) {
            sc.stop()
        } else {
            if (!hasMicPermission()) {
                say("Allow microphone access to record.")
                return
            }
            sc.ensureEngineLoaded()
            sc.start()
        }
    }

    private fun startObserveComment() {
        if (!hasMicPermission()) {
            say("Allow microphone access to comment.")
            return
        }
        if (!observeMic.start()) {
            say("The microphone couldn't start.")
            return
        }
        _state.update { it.copy(observeMicPhase = ObserveMicPhase.LISTENING) }
        // Tap-to-talk also nudges the engine along if it still isn't ready.
        speechController?.ensureEngineLoaded()
        android.util.Log.i("CoderController", "observe mic: listening")
    }

    private fun stopObserveComment() {
        if (!observeMic.isRecording) return
        _state.update { it.copy(observeMicPhase = ObserveMicPhase.TRANSCRIBING) }
        val slug = _state.value.focused ?: _state.value.busy
        scope.launch {
            val samples = withContext(Dispatchers.IO) { observeMic.stop() }
            val controller = speechController
            val ready = controller?.isEngineReady == true
            val text = if (ready) controller.transcribeSamples(samples) else null
            android.util.Log.i("CoderController", "observe mic: transcribed=${text.orEmpty()} slug=$slug samples=${samples.size} ready=$ready")
            _state.update { it.copy(observeMicPhase = ObserveMicPhase.IDLE, observeMicNote = text) }
            if (slug == null) {
                say("Pick a project first — observations need somewhere to live.")
                return@launch
            }
            if (!ready) {
                // Honest failure: the audio is there but the model isn't. Kick the
                // load off and say so, instead of a silent "Didn't catch that".
                controller?.ensureEngineLoaded()
                say("Speech model isn't ready — loading it now, give it a second.")
                return@launch
            }
            if (text.isNullOrBlank()) {
                say("Didn't catch that — tap the mic and try again.")
                return@launch
            }
            observe(slug, text, screenshot = true)
        }
    }

    private fun stopObserveMic() {
        if (observeMic.isRecording) observeMic.cancel()
    }

    /**
     * Debug hook for adb-driven verification: file a comment without the mic,
     * reached via the loopback host's /observe endpoint. Same path the PTT mic
     * takes — an observation with a screenshot of whatever app is in front.
     * [slug] overrides the focused project, so a comment can be filed even
     * before the UI has picked one.
     */
    fun debugObserve(text: String, slug: String? = null) {
        val said = text.trim()
        if (said.isEmpty()) return
        val target = slug ?: _state.value.focused ?: _state.value.busy
        if (target == null) {
            say("No project focused.")
            return
        }
        observe(target, said, screenshot = true)
    }

    /** Observe mode's 'Send to agent': everything observed about the focused project. */
    fun sendObservations(slug: String) {
        val rows = _state.value.observations.filter { it.slug == slug }
        if (rows.isEmpty()) {
            say("Nothing observed yet.")
            return
        }
        val text = rows.joinToString("\n") { row ->
            "- " + row.text.ifBlank { "screenshot" } + (row.shot?.let { " ($it)" } ?: "")
        }
        val images = rows.mapNotNull { it.shot }.map(::sharedPath).distinct()
        when {
            _state.value.busy == slug -> queueSteer(text)
            slug in _state.value.sessions -> {
                followUp(slug, text, images)
                toast("Sent ${rows.size} observation${if (rows.size == 1) "" else "s"} to the agent")
            }
            else -> say("Nothing is running — the observations are in the project's notes for the next run.")
        }
    }

    private suspend fun captureInto(slug: String): String? {
        val ws = workspace ?: run {
            say("Choose a project folder first (the gear icon).")
            return null
        }
        val name = "shot-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".png"
        val rel = "notes/$slug/$name"

        // Accessibility takeScreenshot first: it frames whatever app is in front
        // (the target being observed, not the coder) and needs no Shizuku.
        val acc = PhoneControl.service
        if (acc != null) {
            val viaAccessibility = acc.screenshotToWorkspace(rel)
            if (viaAccessibility != null) {
                android.util.Log.i("CoderController", "observe shot (accessibility): $rel")
                return viaAccessibility
            }
            android.util.Log.w("CoderController", "accessibility screenshot failed; falling back to Shizuku")
        }

        // Shizuku screencap fallback: screencap runs as the shell user. It can
        // write /sdcard, but it cannot write (or read) this app's private cache,
        // so grab into external files, then file the bytes through SAF.
        val staging = File(context.getExternalFilesDir(null) ?: context.cacheDir, "shots/$slug-$name")
        return when (val result = ScreenCapture.capture(context, staging)) {
            is ScreenCapture.Result.Ok -> {
                val bytes = runCatching { staging.readBytes() }.getOrNull()
                staging.delete()
                if (bytes == null || bytes.isEmpty() || !ws.write(rel, bytes)) {
                    say("The screenshot was taken but could not be filed in the project's notes.")
                    null
                } else {
                    android.util.Log.i("CoderController", "observe shot (shizuku): $rel")
                    rel
                }
            }
            is ScreenCapture.Result.Unavailable -> {
                say(if (acc == null) result.reason else "Screenshot failed — the screen couldn't be captured.")
                null
            }
            is ScreenCapture.Result.Failed -> {
                say("Screenshot failed: ${result.message}")
                null
            }
        }
    }

    /** Appends one observation to notes/<slug>/notes.md, image and all. */
    private fun appendNote(slug: String, text: String, shot: String?) {
        val ws = workspace ?: return
        val path = "notes/$slug/notes.md"
        val stamp = SimpleDateFormat("HH:mm", Locale.US).format(Date())
        val entry = buildString {
            append("\n## ").append(stamp).append('\n')
            if (text.isNotBlank()) append('\n').append(text.trim()).append('\n')
            if (shot != null) {
                val file = shot.substringAfterLast('/')
                append("\n![").append(file).append("](").append(file).append(")\n")
            }
        }
        ws.writeText(path, ws.readText(path, 200_000).orEmpty() + entry)
    }

    private fun deliverObservation(slug: String, text: String, shot: String?) {
        val s = _state.value
        val images = listOfNotNull(shot?.let(::sharedPath))
        val body = buildString {
            if (text.isNotBlank()) append(text.trim())
            if (images.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append("[screenshot: ").append(images.first()).append("]")
            }
        }
        if (body.isBlank()) return
        when {
            s.busy == slug -> queueSteer(body)
            slug in s.sessions -> followUp(slug, text.ifBlank { "Look at this screenshot." }, images)
            else -> toast("Saved to ${project(slug)?.name ?: slug}'s notes")
        }
    }

    /** The shared folder's absolute path for a workspace-relative file (Termux reads this). */
    fun sharedPath(relative: String): String {
        val root = workspace?.realPath
        return if (root != null) "$root/$relative" else relative
    }

    // region Steering queue

    /** A mid-run utterance: it waits six seconds for a swipe, then becomes a follow-up. */
    fun queueSteer(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        if (_state.value.busy == null) {
            say("Nothing is running — nothing to steer.")
            return
        }
        steering.add(said)
        publishSteering()
        tickSteering()
        toast("Queued — swipe right to send now")
    }

    private fun publishSteering() {
        val timeout = steering.timeoutMillis.toFloat().coerceAtLeast(1f)
        val rows = steering.pending().map { Steering(it.id, it.text, steering.remainingMillis(it.id) / timeout) }
        _state.update { it.copy(steering = rows) }
    }

    /** Redraws the countdowns and delivers whatever nobody swiped. */
    private fun tickSteering() {
        if (steerTick?.isActive == true) return
        steerTick = scope.launch(Dispatchers.Default) {
            while (isActive) {
                publishSteering()
                for (item in steering.expireDue()) {
                    val slug = _state.value.busy ?: _state.value.focused ?: continue
                    steer(slug, item.text)
                }
                if (steering.isEmpty()) break
                delay(120)
            }
            publishSteering()
            steerTick = null
        }
    }

    /** Swipe left. */
    fun dismissSteer(id: Long) {
        steering.dismiss(id)
        publishSteering()
    }

    /** Swipe right: abort the turn and hand this over as the new task. */
    fun sendSteerNow(id: Long) {
        val item = steering.pending().firstOrNull { it.id == id } ?: return
        steering.submitNow(id)
        publishSteering()
        val slug = _state.value.busy ?: _state.value.focused
        if (slug != null) interrupt(slug, item.text)
    }

    /** Whatever is still waiting when the run ends is delivered, not dropped. */
    private fun flushSteering(slug: String) {
        val left = steering.flushAll()
        publishSteering()
        for (item in left) followUp(slug, item.text)
    }

    // endregion

    // endregion

    // region Prompt library and project direction

    /**
     * Re-reads the notes into the library. The sheet calls this as it opens:
     * notes are written to disk on every change, so a fresh read is current
     * even when the user has just pinned something on the notes screen.
     */
    fun refreshPrompts() {
        val notes = runCatching { NoteStore(context.filesDir).notes.value }.getOrDefault(emptyList())
        val lib = PromptLibrary.fromNotes(
            notes,
            prefs.getString(PROMPT_TAGS, null),
            prefs.getString(PROMPT_ORDER, null),
        )
        _state.update { it.copy(prompts = lib) }
    }

    /** 'use as idea': the prompt becomes the composer's text, ready to edit. */
    fun usePromptAsIdea(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        _state.update { it.copy(draft = said, sharpened = null, escaped = false, mode = Mode.IDEA) }
        toast("In the idea field — edit it, then Create & vibe")
    }

    /**
     * 'send now': steers a run in progress, prompts a live session when it is
     * idle, and starts one when the project has none yet.
     */
    fun sendPromptNow(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        val s = _state.value
        val slug = s.focused ?: s.projects.lastOrNull()?.slug
        if (slug == null) {
            say("Create a project first — a prompt needs somewhere to run.")
            return
        }
        val project = project(slug) ?: return
        if (s.busy == slug) {
            steer(slug, said)
            toast("Steering the running agent")
            return
        }
        val ws = workspace ?: run {
            say("Choose a project folder first (the gear icon).")
            return
        }
        val shared = ws.realPath ?: return
        val settings = s.agent
        if (apiKey.isBlank()) {
            say("Add an API key for ${settings.provider.label} first.")
            return
        }
        if (settings.kind == AgentKind.PI) {
            vibeSession(project, ws, shared, settings, message = said)
        } else {
            if (!ws.exists(WorkspacePaths.staging(slug))) return
            vibeOneShot(project, ws, shared, settings, message = said)
        }
        toast("Sent to ${project.name}")
    }

    fun setPromptTags(id: String, tags: List<String>) {
        savePrompts(_state.value.prompts.withTags(id, tags))
    }

    fun addPromptTag(id: String, tag: String) {
        if (PromptLibrary.normalizeTag(tag).isEmpty()) return
        savePrompts(_state.value.prompts.withTag(id, tag))
    }

    fun reorderPrompts(fromId: String, toId: String, tag: String?) {
        savePrompts(_state.value.prompts.reorder(fromId, toId, tag))
    }

    private fun savePrompts(lib: PromptLibrary) {
        prefs.edit()
            .putString(PROMPT_TAGS, lib.tagsJson())
            .putString(PROMPT_ORDER, lib.orderJson())
            .apply()
        _state.update { it.copy(prompts = lib) }
    }

    /** Saves the direction and, with a live session, restarts pi so it applies. */
    fun setDirection(slug: String, text: String) {
        val project = project(slug) ?: return
        if (project.direction == text) {
            toast("Direction unchanged")
            return
        }
        applyDirection(slug, text, "Direction saved")
    }

    /** 'import to direction': appends the note under its heading; never replaces. */
    fun importToDirection(title: String, text: String) {
        val s = _state.value
        val slug = s.focused ?: s.projects.lastOrNull()?.slug
        if (slug == null) {
            say("Create a project first — the direction lives with it.")
            return
        }
        val project = project(slug) ?: return
        if (text.isBlank()) {
            say("That note has no words to import.")
            return
        }
        applyDirection(slug, Direction.append(project.direction, title, text), "Added to ${project.name}'s direction")
    }

    private fun applyDirection(slug: String, next: String, message: String) {
        val live = slug in _state.value.sessions && _state.value.liveAgent == AgentKind.PI
        // The running task belongs to the old system prompt; it ends here.
        if (_state.value.busy == slug) {
            runJob?.cancel()
            runJob = null
            _state.update { it.copy(busy = null, activity = "") }
        }
        update(slug) {
            it.copy(direction = next, status = if (live) "Direction updated — restarting the session…" else it.status)
        }
        scope.launch(Dispatchers.IO) {
            workspace?.writeText("${WorkspacePaths.staging(slug)}/${Direction.PATH}", next)
            val shared = workspace?.realPath
            if (live && shared != null) {
                TermuxBridge.run(context, TermuxBridge.scriptSessionRestart(shared, slug, _state.value.agent, apiKey))
                _state.update { it.copy(sessions = it.sessions + slug, attach = TermuxBridge.attachCommand(slug)) }
                update(slug) { it.copy(status = "Direction updated — session restarted with it") }
                toast("Direction saved; the agent session restarted with it")
                return@launch
            }
            toast(message)
        }
    }

    // endregion

    // region Repos

    fun refreshRepos() {
        if (token.isBlank()) {
            _state.update { it.copy(repos = emptyList(), reposLoading = false, reposError = "Add a GitHub token first (the gear icon).") }
            return
        }
        if (_state.value.reposLoading) return
        _state.update { it.copy(reposLoading = true, reposError = null) }
        scope.launch(Dispatchers.IO) {
            try {
                val list = GitHubApi(token).listRepos()
                _state.update {
                    it.copy(
                        reposLoading = false,
                        repos = list.map { repo -> RepoRow(repo.fullName, repo.private, repo.pushedAt, repo.defaultBranch) },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(reposLoading = false, reposError = e.message ?: e.toString()) }
            }
        }
    }

    /** Repo mode's tap: focus the project that already has this repo, or make one for it. */
    fun openRepo(fullName: String) {
        val parsed = parseRepo(fullName) ?: run {
            say("Use owner/name, e.g. skomae/my-app.")
            return
        }
        val full = "${parsed.first}/${parsed.second}"
        val existing = _state.value.projects.firstOrNull { it.repo.equals(full, ignoreCase = true) }
        if (existing != null) {
            setFocus(existing.slug)
            _state.update { it.copy(mode = Mode.REPO, reposError = null) }
            toast("Working in $full")
            return
        }
        if (workspace == null) {
            say("Choose a project folder first (the gear icon).")
            return
        }

        val projects = _state.value.projects
        val slug = uniqueSlug(Slugs.slug(parsed.second), projects.map { it.slug }.toSet())
        val project = CoderProject(
            slug = slug,
            name = Slugs.displayName(parsed.second),
            appId = Slugs.appId(slug, projects.map { it.appId }.toSet()),
            idea = "Working in $full",
            status = "Cloning $full…",
        )
        save(projects + project)
        setFocus(slug)
        _state.update { it.copy(mode = Mode.REPO) }
        attachRepo(slug, full)
    }

    /** Re-downloads the project's repo (someone else may have pushed since). */
    fun pullLatest(slug: String) {
        val repo = project(slug)?.repo ?: run {
            say("This project isn't on GitHub yet.")
            return
        }
        attachRepo(slug, repo)
    }

    /** Finds the project already bound to [fullName], or creates one without cloning. */
    private fun bindRepoProject(fullName: String): String? {
        val parsed = parseRepo(fullName) ?: return null
        val full = "${parsed.first}/${parsed.second}"
        val existing = _state.value.projects.firstOrNull { it.repo.equals(full, ignoreCase = true) }
        if (existing != null) {
            setFocus(existing.slug)
            return existing.slug
        }
        val projects = _state.value.projects
        val slug = uniqueSlug(Slugs.slug(parsed.second), projects.map { it.slug }.toSet())
        val project = CoderProject(
            slug = slug,
            name = Slugs.displayName(parsed.second),
            appId = Slugs.appId(slug, projects.map { it.appId }.toSet()),
            idea = "Working in $full",
            repo = full,
            branch = "main",
            status = "Bound to $full",
        )
        save(projects + project)
        setFocus(slug)
        return slug
    }

    /** Repo tab's tap: bind (no clone) and load the detail view from the API. */
    fun openRepoDetail(fullName: String) {
        val parsed = parseRepo(fullName) ?: run { say("Use owner/name, e.g. skomae/my-app."); return }
        val full = "${parsed.first}/${parsed.second}"
        bindRepoProject(full)
        _state.update { it.copy(mode = Mode.REPO, selectedRepo = full, reposError = null) }
        loadRepoDetail(full)
    }

    /** Back from the detail view to the repo picker. */
    fun closeRepoDetail() {
        _state.update { it.copy(selectedRepo = null, repoDetail = null, repoDetailError = null) }
    }

    /** Fetches commits (with files), CI runs and releases — one API page each, no cloning. */
    fun loadRepoDetail(fullName: String) {
        if (token.isBlank()) {
            _state.update { it.copy(repoDetailLoading = false, repoDetailError = "Add a GitHub token first (the gear icon).") }
            return
        }
        if (_state.value.repoDetailLoading) return
        _state.update { it.copy(repoDetailLoading = true, repoDetailError = null) }
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val (owner, name) = parseRepo(fullName) ?: return@launch
                val repo = api.repo(owner, name)
                val branch = repo?.defaultBranch ?: "main"
                val commits = api.listCommits(owner, name, branch)
                val detailed = ArrayList<GitHubApi.CommitInfo>(commits.size)
                for (c in commits) detailed += c.copy(files = api.commitFiles(owner, name, c.sha))
                val changed = detailed.flatMap { it.files }.distinct()
                // Point each build back at its PR: a PR build names it, a push or
                // dispatch on the default branch is looked up by its commit.
                val listed = api.listRuns(owner, name)
                val prsBySha = listed.take(8)
                    .filter { it.pullRequests.isEmpty() }
                    .mapNotNull { it.headSha }
                    .distinct()
                    .associateWith { sha -> runCatching { api.pullsForCommit(owner, name, sha) }.getOrDefault(emptyList()) }
                val runs = listed.map { run ->
                    if (run.pullRequests.isNotEmpty()) run
                    else run.copy(pullRequests = run.headSha?.let { prsBySha[it] }.orEmpty())
                }
                val releases = api.listReleases(owner, name)
                repo?.let { r ->
                    _state.value.projects.firstOrNull { p -> p.repo.equals(fullName, ignoreCase = true) }
                        ?.takeIf { p -> p.branch != r.defaultBranch }
                        ?.let { p -> update(p.slug) { it.copy(branch = r.defaultBranch) } }
                }
                _state.update {
                    it.copy(repoDetailLoading = false, repoDetail = GitHubApi.RepoDetail(fullName, branch, detailed, changed, runs, releases))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(repoDetailLoading = false, repoDetailError = e.message ?: e.toString()) }
            }
        }
    }

    /** Downloads the APK inside a successful run's artifact and installs it as built. */
    fun installCiRunApk(fullName: String, runId: Long) {
        val slug = bindRepoProject(fullName) ?: return
        val ws = workspace ?: run { say("Choose a project folder first (the gear icon)."); return }
        start(slug, "Fetching artifacts for run $runId…")
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val (owner, name) = parseRepo(fullName)!!
                val artifacts = api.listArtifacts(owner, name, runId)
                val art = artifacts.firstOrNull { !it.expired } ?: throw GitHubException("Run $runId has no artifacts.")
                val zip = api.downloadArchive(art.archiveUrl)
                val apkName = apkInside(zip) ?: throw GitHubException("No APK in the ${art.name} artifact.")
                val apkBytes = unzipOne(zip, apkName)
                stageApkAndInstall(ws, slug, apkBytes, "$fullName · run $runId")
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }

    /** Downloads a release's .apk asset and installs it as built. */
    fun installReleaseApk(fullName: String, downloadUrl: String, label: String) {
        val slug = bindRepoProject(fullName) ?: return
        val ws = workspace ?: run { say("Choose a project folder first (the gear icon)."); return }
        start(slug, "Downloading $label…")
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val apkBytes = api.downloadAsset(downloadUrl)
                stageApkAndInstall(ws, slug, apkBytes, "$fullName · $label")
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }

    /**
     * Opens the deck for a repo. The mic starts the moment this lands (the screen
     * does that), and the repo is read, staged and — for pi — has its session
     * started in the background while the user talks, so pressing send on the
     * first take is only a prompt away. Nothing is cloned onto a live session.
     */
    fun openRepoPrompt(fullName: String) {
        if (token.isBlank()) {
            say("Add a GitHub token first (the gear icon).")
            return
        }
        if (workspace == null) {
            say("Choose a project folder first (the gear icon).")
            return
        }
        val slug = bindRepoProject(fullName) ?: run { say("Use owner/name, e.g. skomae/my-app."); return }
        val live = _state.value.liveAgent
        _state.update {
            it.copy(
                repoPromptFor = fullName,
                repoPromptSlug = slug,
                repoPromptDraft = "",
                repoTakes = emptyList(),
                // A session already working this repo is what the buttons talk to.
                deckAgent = live ?: it.deckAgent,
                repoWarm = "reading $fullName…",
                message = null,
            )
        }
        warm(slug, fullName)
    }

    fun setRepoPromptDraft(text: String) {
        _state.update { it.copy(repoPromptDraft = text) }
    }

    /** The typed field becomes a take, exactly like a spoken one. */
    fun addDraftTake() {
        val text = _state.value.repoPromptDraft.trim()
        if (text.isEmpty()) {
            say("Type what to do first.")
            return
        }
        addRepoTake(text)
        _state.update { it.copy(repoPromptDraft = "") }
    }

    /**
     * Adds a finished utterance as a take. The screen calls this for every
     * utterance the speech engine commits, so words are acted on as they land
     * instead of waiting for Stop; nothing is sent until a button is pressed.
     */
    fun addRepoTake(text: String) {
        val said = text.trim()
        if (said.isEmpty()) return
        val id = takeIds.incrementAndGet()
        _state.update { s -> s.copy(repoTakes = PromptDeck.add(s.repoTakes, id, said, System.currentTimeMillis(), s.deckAgent)) }
    }

    /** The deck's agent chips: what the next press talks to. */
    fun setDeckAgent(kind: AgentKind) {
        prefs.edit().putString(DECK_AGENT, kind.name).apply()
        _state.update { it.copy(deckAgent = kind, repoTakes = PromptDeck.retarget(it.repoTakes, kind)) }
        val live = _state.value.liveAgent
        when {
            kind == live -> toast("${kind.short} is the live session")
            live != null && live.steerable -> toast("New takes go to ${kind.short}; the ${live.short} session stays live in Termux")
            else -> toast("Takes go to ${kind.short}")
        }
    }

    fun dropRepoTake(id: Long) {
        _state.update { it.copy(repoTakes = PromptDeck.drop(it.repoTakes, id)) }
    }

    fun sendRepoTake(id: Long) = pressTake(id, DeckAction.SEND)

    fun cueRepoTake(id: Long) = pressTake(id, DeckAction.CUE)

    fun interruptRepoTake(id: Long) = pressTake(id, DeckAction.INTERRUPT)

    /** Who the deck is talking to right now, from the live state. */
    fun deckSession(slug: String? = _state.value.repoPromptSlug): DeckSession {
        val s = _state.value
        val live = slug != null && s.liveAgent != null && (slug in s.sessions || s.busy == slug)
        return DeckSession(
            agent = s.liveAgent.takeIf { live },
            live = live,
            running = slug != null && s.busy == slug,
        )
    }

    fun closeRepoPrompt() {
        _state.update { it.copy(repoPromptFor = null, repoPromptSlug = null, repoPromptDraft = "", repoTakes = emptyList(), repoWarm = null) }
    }

    /**
     * Pressing a button under a take. Where it lands is [PromptDeck.route]'s
     * decision, so the sheet's hint and what actually happens cannot drift apart.
     */
    private fun pressTake(id: Long, action: DeckAction) {
        val s = _state.value
        val take = s.repoTakes.firstOrNull { it.id == id } ?: return
        val slug = s.repoPromptSlug ?: return
        val fullName = s.repoPromptFor ?: project(slug)?.repo ?: return
        val session = deckSession(slug)
        val delivery = PromptDeck.route(action, session, take.agent)
        _state.update { it.copy(repoTakes = PromptDeck.mark(it.repoTakes, id, PromptDeck.stateFor(delivery))) }
        val message = RepoPrompt.message(fullName, project(slug)?.branch, take.text)
        when (delivery) {
            Delivery.PROMPT -> promptAgainstRepo(fullName, take.text, take.agent)
            Delivery.STEER -> {
                steer(slug, message)
                toast("Said into the running ${take.agent.short} turn")
            }
            Delivery.FOLLOW_UP -> {
                followUp(slug, message)
                toast("Queued after this turn")
            }
            Delivery.ABORT_AND_PROMPT -> {
                interrupt(slug, message)
                toast("Interrupted — your words are the new task")
            }
            Delivery.CANCEL_AND_PROMPT -> {
                cancelRun(slug, session.agent)
                vibe(slug, message, take.agent)
                toast("Stopped ${session.agent?.short ?: "the run"} — running this instead")
            }
            Delivery.HOLD -> {
                hold(slug, fullName, take)
                toast("Queued — sent when the run ends")
            }
        }
    }

    /** Stops the run in flight so another agent can take the repo. */
    private fun cancelRun(slug: String, agent: AgentKind?) {
        runJob?.cancel()
        runJob = null
        val shared = workspace?.realPath
        scope.launch(Dispatchers.IO) {
            if (shared != null) {
                if (agent == AgentKind.PI) TermuxBridge.run(context, TermuxBridge.scriptStop(shared, slug))
                else TermuxBridge.run(context, TermuxBridge.scriptHalt(shared, slug))
            }
        }
        _state.update { it.copy(busy = null, activity = "") }
    }

    private data class Held(val slug: String, val fullName: String, val text: String, val agent: AgentKind)

    private fun hold(slug: String, fullName: String, take: Take) {
        held.add(Held(slug, fullName, take.text, take.agent))
        _state.update { it.copy(heldTakes = held.size) }
    }

    /** Hands the oldest held take for [slug] over now that its run has ended. */
    private fun releaseHeld(slug: String) {
        val next = held.firstOrNull { it.slug == slug } ?: return
        held.remove(next)
        _state.update { it.copy(heldTakes = held.size) }
        promptAgainstRepo(next.fullName, next.text, next.agent)
    }

    /**
     * Reads [fullName] into the workspace and Termux's copy, seeds the direction
     * from its README and latest commit, and reports each step through [step].
     * Run in the background as the deck opens, so the words can be spoken while
     * it happens.
     */
    private fun warm(slug: String, fullName: String) {
        if (slug in _state.value.sessions) {
            _state.update { it.copy(repoWarm = "session live · ${TermuxBridge.tmuxSession(slug)}") }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                syncRepo(slug, fullName) { step -> _state.update { it.copy(repoWarm = step) } }
                if (_state.value.deckAgent == AgentKind.PI && apiKey.isNotBlank()) {
                    val shared = workspace?.realPath ?: return@launch
                    _state.update { it.copy(repoWarm = "starting pi…") }
                    startSession(slug, shared, _state.value.agent.copy(kind = AgentKind.PI))
                    _state.update { it.copy(repoWarm = "ready · ${TermuxBridge.tmuxSession(slug)}") }
                } else {
                    _state.update { it.copy(repoWarm = "ready · ${_state.value.deckAgent.short} takes it from here") }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(repoWarm = "not ready: ${e.message ?: e.toString()}") }
            }
        }
    }

    /** Fetches and stages the repo, refreshing the direction. Leaves a live folder alone. */
    private suspend fun syncRepo(slug: String, fullName: String, step: (String) -> Unit) {
        val ws = workspace ?: throw GitHubException("Choose a project folder first (the gear icon).")
        val api = GitHubApi(token)
        val (owner, name) = parseRepo(fullName) ?: throw GitHubException("Use owner/name, e.g. skomae/my-app.")
        step("reading $fullName…")
        val repo = api.repo(owner, name) ?: throw GitHubException("$fullName isn't visible to this token.")
        val tarball = api.downloadTarball(owner, name) ?: throw GitHubException("Empty repo — nothing to prompt against.")
        val files = Tars.stripTopLevel(Tars.extractGz(tarball))
        if (files.isEmpty()) throw GitHubException("$fullName has no files.")
        step("staging ${files.size} files…")
        ws.clearDir(WorkspacePaths.staging(slug))
        for ((path, bytes) in files) {
            if (path.startsWith(".github/workflows/")) continue
            ws.write("${WorkspacePaths.staging(slug)}/$path", bytes)
        }
        ws.writeText(
            "${WorkspacePaths.staging(slug)}/${ProjectTemplate.WORKFLOW}",
            workflowFor(project(slug)?.name ?: name).toString(Charsets.UTF_8),
        )
        val readme = api.readme(owner, name)
        val latest = api.listCommits(owner, name, repo.defaultBranch, 1).firstOrNull()
        val direction = buildDirection(fullName, readme, latest)
        update(slug) {
            it.copy(direction = direction, repo = repo.fullName, branch = repo.defaultBranch, status = "Working in ${repo.fullName}")
        }
        ws.writeText("${WorkspacePaths.staging(slug)}/${Direction.PATH}", direction)
        step("copying into Termux…")
        // A live agent has this folder as its cwd and its own copy of the tree;
        // replacing it underfoot would pull the ground from under the run, so the
        // import happens only when no session is holding it.
        ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImportIdle(it, slug)) }
        warmed = slug
    }

    /**
     * Hands [instruction] (the user's spoken or typed words) to [agent] in
     * [fullName]. The repo is only re-read when the warm copy isn't the one in
     * use, which is what makes the first press after opening the deck quick.
     */
    fun promptAgainstRepo(fullName: String, instruction: String = "", agent: AgentKind = _state.value.deckAgent) {
        val slug = bindRepoProject(fullName) ?: return
        if (token.isBlank()) {
            say("Add a GitHub token first (the gear icon).")
            return
        }
        if (workspace == null) {
            say("Choose a project folder first (the gear icon).")
            return
        }
        val reuse = warmed == slug && (slug in _state.value.sessions || _state.value.repoWarm?.startsWith("ready") == true)
        start(slug, if (reuse) "Sending to ${agent.short}…" else "Reading $fullName…")
        scope.launch(Dispatchers.IO) {
            try {
                if (!reuse) syncRepo(slug, fullName) { step -> _state.update { it.copy(repoWarm = step) } }
                // The user's own words go to the agent; the clone and direction are
                // already in place, so the prompt is the only thing that varies.
                val ask = instruction.trim()
                val message = if (ask.isEmpty()) {
                    val latest = project(slug)?.direction?.lineSequence()?.firstOrNull { it.startsWith("Latest commit") }
                    "Keep working in $fullName — ${latest ?: "no commits read yet"}".trim()
                } else {
                    RepoPrompt.message(fullName, project(slug)?.branch, ask)
                }
                when {
                    apiKey.isBlank() -> _state.update {
                        it.copy(message = "Bound to $fullName; direction seeded. Add an agent API key to prompt it.")
                    }
                    slug in _state.value.sessions && _state.value.liveAgent == agent -> {
                        steer(slug, message)
                        _state.update { it.copy(message = "Session live — sent your prompt to $fullName.") }
                    }
                    else -> vibe(slug, message, agent)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                // The run's own start() owns the strip from here; only the
                // staging state is ours to clear.
                if (runJob?.isActive != true) busy(null)
            }
        }
    }

    private fun buildDirection(fullName: String, readme: String?, latest: GitHubApi.CommitInfo?): String = buildString {
        append("# ").append(fullName).append('\n').append('\n')
        if (!readme.isNullOrBlank()) append(readme.trim().take(2400)).append('\n').append('\n')
        if (latest != null) append("Latest commit ").append(latest.sha8).append(": ").append(latest.subject).append('\n')
    }.trim()

    // endregion

    // region Agent

    fun vibe(slug: String, message: String? = null, agent: AgentKind = _state.value.agent.kind) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        val shared = ws.realPath ?: return
        // The deck picks the agent per take; provider and model come from settings.
        val settings = _state.value.agent.copy(kind = agent)
        if (apiKey.isBlank()) {
            _state.update { it.copy(message = "Add an API key for ${settings.provider.label} first.") }
            return
        }
        // A caller with words of its own (prompt-against-repo) sends those; the
        // rest send the project's own idea brief.
        val ask = message?.takeIf { it.isNotBlank() } ?: prompt(project)
        armed.remove(slug)
        _state.update { it.copy(liveAgent = settings.kind) }
        if (settings.kind == AgentKind.PI) vibeSession(project, ws, shared, settings, ask) else vibeOneShot(project, ws, shared, settings, ask)
    }

    /**
     * A task for pi's long-lived RPC session: make sure the tmux session is up,
     * append one `prompt` record to its command channel, then follow
     * events.jsonl until pi says `agent_settled`.
     */
    private fun vibeSession(
        project: CoderProject,
        ws: Workspace,
        shared: String,
        settings: AgentSettings,
        message: String = prompt(project),
    ) {
        val slug = project.slug
        val job = Slugs.newJobId()
        start(slug, "Vibing with ${settings.kind.label}…")
        runJob = scope.launch(Dispatchers.IO) {
            try {
                _state.update { it.copy(events = emptyList()) }
                ws.writeText(WorkspacePaths.log(slug), "")
                ws.writeText(WorkspacePaths.job(slug, job), "queued")
                // The direction is part of the session's system prompt: keep the
                // copy Termux starts from in step with the project.
                ws.writeText("${WorkspacePaths.staging(slug)}/${Direction.PATH}", project.direction)
                // A live session owns the project folder; only refresh it when idle.
                TermuxBridge.run(context, TermuxBridge.scriptImportIdle(shared, slug))
                startSession(slug, shared, settings)
                AppLog.i("prompt", "[$slug] ${message.take(2000)}")
                // Everything already in the stream belongs to an earlier task.
                val from = ws.size(TermuxBridge.sessionEvents(slug))
                val sent = TermuxBridge.run(context, TermuxBridge.scriptPrompt(shared, slug, job, message))
                if (!sent) {
                    fail(slug, "Termux isn't installed.")
                    return@launch
                }
                val outcome = awaitSession(slug, job, from, TIMEOUT_AGENT_MS)
                AppLog.i("run", "[$slug] outcome: ${outcome ?: "timed out"}")
                refreshLog(slug)
                when (outcome) {
                    "done" -> update(slug) { it.copy(status = "Vibed — review the log, then build") }
                    "aborted" -> update(slug) { it.copy(status = "Stopped") }
                    "error" -> fail(slug, "The agent hit an error — see the log, or attach in Termux to read it.")
                    "no-project" -> fail(slug, "The project isn't in Termux yet.")
                    "no-channel" -> fail(slug, "The agent session didn't answer. In Termux: pkg install tmux, then Vibe again.")
                    null -> fail(slug, "The agent went quiet — see the log, or attach in Termux.")
                    else -> fail(slug, "The agent stopped with an error — see the log.")
                }
                _state.update { it.copy(readyToInstall = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                // A cancelled run was halted: its queue is already gone. A run
                // that ended on its own hands over anything still waiting —
                // after the strip is cleared, so the next run's own start() wins.
                if (isActive) flushSteering(slug)
                busy(null)
                if (isActive) releaseHeld(slug)
            }
        }
    }

    /**
     * Starts the RPC session if it isn't running, and records how the user can
     * attach to it from Termux (the tmux pane shows the same stream).
     */
    private fun startSession(slug: String, shared: String, settings: AgentSettings) {
        TermuxBridge.run(context, TermuxBridge.scriptSessionStart(shared, slug, settings, apiKey))
        _state.update {
            it.copy(attach = TermuxBridge.attachCommand(slug), sessions = it.sessions + slug, liveAgent = settings.kind)
        }
    }

    /** The old one-shot transport, kept for claude-code and custom commands. */
    private fun vibeOneShot(
        project: CoderProject,
        ws: Workspace,
        shared: String,
        settings: AgentSettings,
        message: String = prompt(project),
    ) {
        val slug = project.slug
        val job = Slugs.newJobId()
        start(slug, "Vibing with ${settings.kind.label}…")
        runJob = scope.launch(Dispatchers.IO) {
            try {
                _state.update { it.copy(events = emptyList()) }
                ws.clearDir(WorkspacePaths.LOGS)
                ws.writeText(WorkspacePaths.log(slug), "")
                ws.writeText(WorkspacePaths.job(slug, job), "queued")
                // Bring Termux's copy up to date first: the folder may have changed,
                // or the project may never have been imported (Termux installed later).
                TermuxBridge.run(context, TermuxBridge.scriptImport(shared, slug))
                val sent = TermuxBridge.run(context, TermuxBridge.scriptVibe(shared, slug, job, settings, apiKey, message))
                if (!sent) {
                    fail(slug, "Termux isn't installed.")
                    return@launch
                }
                val outcome = await(project, job, TIMEOUT_AGENT_MS)
                refreshLog(slug)
                when (outcome) {
                    "done" -> update(slug) { it.copy(status = "Vibed — review the log, then build") }
                    "no-project" -> fail(slug, "The project isn't in Termux yet.")
                    null -> fail(slug, "The agent didn't start. Allow external apps in Termux (see the gear icon).")
                    else -> fail(slug, "The agent stopped with an error — see the log.")
                }
                _state.update { it.copy(readyToInstall = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                if (isActive) flushSteering(slug)
                busy(null)
                if (isActive) releaseHeld(slug)
            }
        }
    }

    // region Steering a live session

    /**
     * Says something to the running agent without interrupting it: pi delivers
     * it after the current turn's tool calls, before the next model call.
     * [images] are absolute paths in the shared folder the agent can open.
     */
    fun steer(slug: String, text: String, images: List<String> = emptyList()) {
        val shared = workspace?.realPath ?: return
        val said = text.trim()
        if (said.isEmpty()) return
        // Steering a held session hands control back to the agent.
        if (_state.value.paused == slug) {
            _state.update { it.copy(paused = null, activity = "Steering…") }
        }
        scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptSteer(shared, slug, said, images)) }
        AppLog.i("steer", "[$slug] ${said.take(2000)}${if (images.isNotEmpty()) " +${images.size} image(s)" else ""}")
    }

    /** Swipe right: abort the current turn and hand [text] over as the new task. */
    fun interrupt(slug: String, text: String, images: List<String> = emptyList()) {
        val shared = workspace?.realPath ?: return
        val said = text.trim()
        if (said.isEmpty()) return
        AppLog.i("steer", "[$slug] interrupt: ${said.take(2000)}")
        scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptInterrupt(shared, slug, said, images)) }
        _state.update { it.copy(activity = "Steering…") }
    }

    /** Swipe left / expiry: nothing is interrupted; pi gets [text] after this run. */
    fun followUp(slug: String, text: String, images: List<String> = emptyList()) {
        val shared = workspace?.realPath ?: return
        val said = text.trim()
        if (said.isEmpty()) return
        AppLog.i("steer", "[$slug] follow-up: ${said.take(2000)}")
        scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptFollowUp(shared, slug, said, images)) }
    }

    /** Asks the session whether it is running; the answer arrives as an event. */
    fun probe(slug: String) {
        val shared = workspace?.realPath ?: return
        scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptState(shared, slug)) }
    }

    /** What to type in Termux to watch (and steer) this project's agent. */
    fun attachCommand(slug: String): String = TermuxBridge.attachCommand(slug)

    // endregion

    /**
     * Stops the running agent. The first press clears the queue and aborts the
     * turn — the session (and its context) survives and is held, so the next task
     * can build on it; a second [halt], or [close], ends the tmux session outright.
     */
    fun halt(slug: String) {
        // Halt is the stop button: with nothing running for this project it must
        // not invent a held session (which would pop the HUD strip for it).
        val current = _state.value
        val wasLive = current.busy == slug || current.paused == slug || slug in current.sessions
        if (!wasLive) {
            armed.remove(slug)
            say("Nothing is running for $slug.")
            return
        }
        val second = !armed.add(slug)
        if (second) {
            armed.remove(slug)
            close(slug)
            return
        }
        AppLog.i("hud", "[$slug] halt · turn aborted, queue cleared, session held")
        val rpc = (_state.value.liveAgent ?: _state.value.agent.kind) == AgentKind.PI
        runJob?.cancel()
        runJob = null
        // Halt drops what was queued: the point of pressing stop is a quiet agent.
        steering.flushAll()
        publishSteering()
        val shared = workspace?.realPath
        if (shared != null) {
            scope.launch(Dispatchers.IO) {
                // claude-code and custom commands are one-shot processes.
                if (!rpc) TermuxBridge.run(context, TermuxBridge.scriptHalt(shared, slug))
                else TermuxBridge.run(context, TermuxBridge.scriptStop(shared, slug))
            }
        }
        update(slug) { it.copy(status = "Halted · session held") }
        _state.update {
            it.copy(
                busy = null,
                // Held, not gone: the strip stays up with the session's state and
                // an explicit close, instead of vanishing and leaving the tap
                // looking like nothing happened.
                paused = slug,
                activity = "",
                message = "Halted: turn aborted, queue cleared. Session held — steer to continue, or close it.",
            )
        }
    }

    /** Ends the tmux session and forgets it; the next task starts a fresh one. */
    fun close(slug: String) {
        AppLog.i("hud", "[$slug] close · session ended")
        armed.remove(slug)
        runJob?.cancel()
        runJob = null
        steering.flushAll()
        publishSteering()
        val shared = workspace?.realPath
        if (shared != null) {
            scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptSessionKill(slug)) }
        }
        update(slug) { it.copy(status = "Session closed") }
        _state.update {
            it.copy(
                busy = null,
                paused = null,
                activity = "",
                attach = null,
                sessions = it.sessions - slug,
                liveAgent = null,
                message = "Session closed. Vibe again to start a fresh one.",
            )
        }
    }

    private fun prompt(project: CoderProject): String = buildString {
        appendLine("You are building an Android app inside this repository. The project already compiles.")
        appendLine()
        appendLine("The app: ${project.name} (applicationId ${project.appId})")
        appendLine("What it should do, in the user's words:")
        appendLine(project.idea.trim())
        appendLine()
        appendLine("Rules:")
        appendLine("- Write the app in the package ${project.appId}, starting from app/src/main/java/${Slugs.sourcePath(project.appId)}/MainActivity.kt; add more files in that package as needed.")
        appendLine("- Jetpack Compose with Material 3 only, plus what is already in app/build.gradle.kts. Do not add dependencies, plugins or Gradle changes unless the app truly needs them.")
        appendLine("- On-device only: no API keys, no accounts, no analytics, no network calls that need a server.")
        appendLine("- Keep the app name and the launcher entry point. Keep the code compiling: finish with a complete implementation, not a stub or TODOs.")
        appendLine("- Do not touch .github/, gradle wrapper files or the signing configuration.")
    }

    // endregion

    // region GitHub

    fun attachRepo(slug: String, fullName: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        val (owner, name) = parseRepo(fullName) ?: run {
            _state.update { it.copy(message = "Use owner/name, e.g. skomae/my-app.") }
            return
        }
        if (token.isBlank()) {
            _state.update { it.copy(message = "Add a GitHub token first (the gear icon).") }
            return
        }
        start(slug, "Fetching $owner/$name…")
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val repo = api.repo(owner, name) ?: throw GitHubException("$owner/$name isn't visible to this token.")
                val tarball = api.downloadTarball(owner, name) ?: error("Empty repo")
                val files = Tars.stripTopLevel(Tars.extractGz(tarball))
                if (files.isEmpty()) throw GitHubException("$owner/$name has no files to work on.")
                ws.clearDir(WorkspacePaths.staging(slug))
                for ((path, bytes) in files) {
                    // The workflow the app dispatches is written below, from the template.
                    if (path.startsWith(".github/workflows/")) continue
                    ws.write("${WorkspacePaths.staging(slug)}/$path", bytes)
                }
                ws.writeText("${WorkspacePaths.staging(slug)}/${ProjectTemplate.WORKFLOW}", workflowFor(project.name).toString(Charsets.UTF_8))
                // The repo replaces the whole project: end the session that has it open.
                TermuxBridge.run(context, TermuxBridge.scriptSessionKill(slug))
                ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImport(it, slug)) }
                update(slug) { it.copy(repo = repo.fullName, branch = repo.defaultBranch, status = "Working in ${repo.fullName}") }
                _state.update { it.copy(message = "Ready: ${files.size} files from ${repo.fullName}.") }
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }
    // endregion

    // region Build

    fun buildInCi(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        if (token.isBlank()) {
            _state.update { it.copy(message = "Repo and CI builds need a GitHub token (the gear icon). Vibing and the Mac build work without one.") }
            return
        }
        start(slug, "Collecting the project…")
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val repo = ensureRepo(api, project)
                val files = collect(ws, slug) ?: throw GitHubException("Nothing to build yet: run the agent first.")
                // Wall-clock version codes: every build of every project is newer
                // than the last one, so an install always replaces instead of
                // failing as a downgrade (ColorOS takes its time over both).
                val version = versionNow()
                // CI signs the release APK with the app's key; hand it over as
                // repo secrets before the push starts a build.
                _state.update { it.copy(activity = "Setting the signing key on ${repo.fullName}…") }
                api.setSecrets(repo.owner, repo.name, CoderKeystore.ciSecrets(context))
                _state.update { it.copy(activity = "Pushing ${files.size} files to ${repo.fullName}…") }
                val commit = api.pushFiles(repo.owner, repo.name, project.branch, files, "VoicePad Coder: ${project.name}")
                update(slug) { it.copy(repo = repo.fullName, lastCommit = commit, versionCode = version) }
                _state.update { it.copy(activity = "Starting the build on GitHub Actions…") }
                val since = isoNow()
                api.dispatch(repo.owner, repo.name, "coder-build.yml", project.branch, mapOf("versionCode" to version.toString()))
                val run = awaitRun(api, repo, since)
                    ?: throw GitHubException("No build appeared. Check Actions → Build app in ${repo.fullName}.")
                if (run.conclusion != "success") {
                    update(slug) {
                        it.copy(lastBuild = BuildRecord(BuildKind.CI, BuildState.FAILED, message = run.conclusion ?: run.status, runUrl = run.htmlUrl), status = "Build failed")
                    }
                    throw GitHubException("The build failed (${run.conclusion ?: run.status}). ${run.htmlUrl}")
                }
                _state.update { it.copy(activity = "Downloading the APK…") }
                val zip = api.downloadArtifacts(repo.owner, repo.name, run.id) ?: throw GitHubException("The build produced no APK.")
                val apkName = apkInside(zip) ?: throw GitHubException("No APK in the build's artifacts.")
                val apkBytes = unzipOne(zip, apkName)
                ws.write(WorkspacePaths.apk(slug), apkBytes)
                update(slug) {
                    it.copy(
                        lastBuild = BuildRecord(BuildKind.CI, BuildState.SUCCESS, message = "run ${run.id}", runUrl = run.htmlUrl),
                        status = "Built on GitHub",
                    )
                }
                _state.update { it.copy(readyToInstall = slug, message = "Built and downloaded. Install it below.") }
            } catch (e: Exception) {
                update(slug) { it.copy(status = "Build failed") }
                _state.update { it.copy(message = e.message ?: e.toString()) }
            } finally {
                busy(null)
            }
        }
    }

    /**
     * Local build: export the project to the shared folder and hand over the
     * one command that builds it on this Mac. The script signs the APK with the
     * VoicePad Coder key (CODER_KEYSTORE on the Mac) and copies it back into the
     * shared apk/ folder; Install on this card installs it as built.
     */
    fun buildLocally(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        val job = Slugs.newJobId()
        val shared = ws.realPath ?: return
        start(slug, "Exporting the project…")
        scope.launch(Dispatchers.IO) {
            try {
                ws.writeText(WorkspacePaths.job(slug, job), "queued")
                TermuxBridge.run(context, TermuxBridge.scriptImport(shared, slug))
                val sent = TermuxBridge.run(context, TermuxBridge.scriptExport(shared, slug, job))
                if (!sent) throw GitHubException("Termux isn't installed.")
                val outcome = await(project, job, TIMEOUT_EXPORT_MS)
                if (outcome != "done") throw GitHubException("Couldn't export the project (${outcome ?: "Termux didn't answer"}).")
                update(slug) { it.copy(status = "Exported — build it on the Mac, then tap Install") }
                toast("On the Mac: scripts/coder-local-build.sh $slug — it copies the APK here, then tap Install.")
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }

    /**
     * Installs the newest APK for [slug]: the CI download (apk/<slug>.apk) or a
     * local build (apk/<slug>-<versionCode>.apk), whichever is newer.
     *
     * The APK is installed exactly as built (signed by the release workflow);
     * an unsigned one is refused rather than signed here. The install itself
     * prefers Shizuku (a real `pm install`, no dialog); the
     * PackageInstaller session is only the fallback for when Shizuku is down.
     */
    fun install(slug: String, relaunch: Boolean = false) {
        val ws = workspace ?: return
        scope.launch(Dispatchers.IO) {
            val apk = latestApk(ws, slug) ?: run {
                _state.update { it.copy(message = "No APK for $slug yet — build it on GitHub or on this Mac first.") }
                return@launch
            }
            val name = apk.name ?: return@launch
            // Refuse a downgrade before copying 40 MB around: the
            // installer would only bounce it with INSTALL_FAILED_VERSION_DOWNGRADE.
            val meta = apkMeta(name)
            val appId = meta?.appId?.takeIf { it.isNotBlank() }
                ?: project(slug)?.appId ?: Slugs.appId(slug, emptySet())
            val installed = installedVersion(appId)
            if (meta != null && installed != null && meta.versionCode <= installed) {
                AppLog.i("deploy", "refused $slug · apk/$name is vc${meta.versionCode}, $appId is installed at vc$installed")
                update(slug) {
                    it.copy(status = "No install · apk/$name is vc${meta.versionCode}, the phone has vc$installed")
                }
                _state.update {
                    it.copy(
                        message = "Nothing to install: apk/$name is vc${meta.versionCode} and $appId on this phone is already vc$installed. Build a newer one, or delete that APK.",
                        deployReady = null,
                    )
                }
                return@launch
            }
            when (val result = installApk(ws, slug, name)) {
                is InstallOutcome.Installed -> {
                    update(slug) { it.copy(status = "installed via Shizuku") }
                    _state.update {
                        it.copy(
                            message = "Installed $name via Shizuku (${result.line}).",
                            readyToInstall = null,
                            installable = it.installable - slug,
                            deployReady = null,
                        )
                    }
                    if (relaunch) {
                        val appId = project(slug)?.appId ?: Slugs.appId(slug, emptySet())
                        mainHandler.post { ApkInstaller.open(context, appId) }
                        toast("Relaunched $appId")
                    }
                }
                is InstallOutcome.Dialog -> {
                    update(slug) { it.copy(status = "installer dialog opened") }
                    _state.update { it.copy(message = "${result.message} The installer dialog is open — confirm it there.") }
                }
                is InstallOutcome.Failed -> {
                    update(slug) { it.copy(status = installFailure(result.line)) }
                    // The installer tells us this build can't go on; stop offering it
                    // on every refresh (it can happen when the app lives in another
                    // user/profile, where our own version lookup can't see it).
                    if (result.line.contains("VERSION_DOWNGRADE")) {
                        parkedDeploy = slug to (meta?.versionCode ?: 0)
                        _state.update { it.copy(deployReady = null) }
                    }
                    _state.update { it.copy(message = "Install failed: ${result.line}") }
                }
            }
        }
    }

    /**
     * Reads [name] from the shared apk/ dir and installs it, exactly as built,
     * via Shizuku. The phone never signs: an unsigned APK is refused with the
     * way to get a signed one (the GitHub build signs with the app's key).
     */
    private suspend fun installApk(ws: Workspace, slug: String, name: String): InstallOutcome {
        val bytes = ws.readBytes("${WorkspacePaths.APK}/$name") ?: return InstallOutcome.Failed("Couldn't read $name from the project folder.")
        if (!ApkSigner.isSigned(bytes)) {
            val why = "$name is unsigned. VoicePad Coder no longer signs on the phone — build it on GitHub (the release workflow signs it), or sign the Mac build."
            _state.update { it.copy(message = why) }
            return InstallOutcome.Failed(why)
        }
        val file = File(context.cacheDir, "coder/$slug-install.apk").apply {
            parentFile?.mkdirs()
            writeBytes(bytes)
        }
        update(slug) { it.copy(status = "Installing $name…") }
        try {
            return installSigned(ws, slug, name, file)
        } finally {
            file.delete()
        }
    }

    /** Writes [apkBytes] to the shared folder, reports its version, then installs it as built. */
    private suspend fun stageApkAndInstall(ws: Workspace, slug: String, apkBytes: ByteArray, label: String) {
        ws.write(WorkspacePaths.apk(slug), apkBytes)
        val probe = File(context.cacheDir, "coder/$slug-dl.apk").apply { parentFile?.mkdirs(); writeBytes(apkBytes) }
        val version = apkVersion(probe)
        probe.delete()
        val v = version?.let { "v${it.second} (code ${it.first})" } ?: "version unknown"
        _state.update { it.copy(activity = "Installing $label · $v…") }
        update(slug) { it.copy(status = "Downloaded $label · $v — installing…") }
        when (val outcome = installApk(ws, slug, "$slug.apk")) {
            is InstallOutcome.Installed -> {
                update(slug) { it.copy(status = "installed via Shizuku · $v") }
                _state.update { it.copy(message = "Installed $label $v via Shizuku (${outcome.line}).", readyToInstall = null, installable = it.installable - slug) }
            }
            is InstallOutcome.Dialog -> {
                update(slug) { it.copy(status = "installer dialog opened · $v") }
                _state.update { it.copy(message = "${outcome.message} ($v) — confirm the installer dialog.") }
            }
            is InstallOutcome.Failed -> {
                update(slug) { it.copy(status = installFailure(outcome.line)) }
                if (outcome.line.contains("VERSION_DOWNGRADE")) parkedDeploy = slug to (version?.first ?: 0)
                _state.update { it.copy(message = "Install failed: ${outcome.line}") }
            }
        }
    }

    /**
     * The failure, short enough for the HUD card: the Android install error when
     * there is one (they name the cause), otherwise the first line of the message.
     */
    private fun installFailure(line: String): String {
        val code = Regex("INSTALL_FAILED_[A-Z_]+").find(line)?.value
        val why = when (code) {
            "INSTALL_FAILED_VERSION_DOWNGRADE" -> "this APK is older than the app on the phone"
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE" -> "signed with a different key than the installed app"
            "INSTALL_FAILED_INSUFFICIENT_STORAGE" -> "not enough storage"
            "INSTALL_FAILED_USER_RESTRICTED" -> "the installer was blocked by the system"
            null -> line.lineSequence().firstOrNull { it.isNotBlank() }?.take(70) ?: "unknown reason"
            else -> code
        }
        return "Install failed · $why"
    }

    /** versionName and versionCode read from an APK file on disk. */
    private fun apkVersion(file: File): Pair<Int, String>? {
        val info = runCatching { context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) }.getOrNull() ?: return null
        return info.versionCode to (info.versionName ?: "")
    }

    private sealed class InstallOutcome {
        data class Installed(val line: String) : InstallOutcome()
        data class Dialog(val message: String) : InstallOutcome()
        data class Failed(val line: String) : InstallOutcome()
    }

    /**
     * Shizuku first. The shell cannot read this app's private cache, so the
     * signed bytes are copied into the shared folder (where Termux and the
     * shell both have access) and handed over by absolute path.
     */
    private suspend fun installSigned(ws: Workspace, slug: String, name: String, signed: File): InstallOutcome {
        val staged = "apk/vpc-$slug-signed.apk"
        val stagedBytes = runCatching { signed.readBytes() }.getOrNull()
        if (stagedBytes == null || !ws.write(staged, stagedBytes)) {
            return InstallOutcome.Failed("couldn't copy the signed APK into the project folder")
        }
        val readable = ws.realPath?.let { "$it/$staged" }
        val shizuku = if (readable != null && ShizukuInstall.hasPermission()) {
            ShizukuInstall.install(readable, "$slug.apk")
        } else {
            ShizukuInstall.Result.Unavailable(ScreenCapture.NOT_RUNNING)
        }
        return when (shizuku) {
            is ShizukuInstall.Result.Ok -> InstallOutcome.Installed(shizuku.line)
            is ShizukuInstall.Result.Failed -> InstallOutcome.Failed(shizuku.line)
            is ShizukuInstall.Result.Unavailable -> {
                // No Shizuku: the platform installer still works (it just asks).
                val fallback = ApkInstaller.install(context, signed)
                if (fallback.ok) InstallOutcome.Dialog(fallback.message) else InstallOutcome.Failed(fallback.message)
            }
        }
    }

    /** The newest apk/<slug>.apk or apk/<slug>-<versionCode>.apk in the shared folder. */
    private fun latestApk(ws: Workspace, slug: String): DocumentFile? {
        val pattern = apkName(slug)
        return ws.list(WorkspacePaths.APK)
            .filter { it.isFile && it.name?.let(pattern::matches) == true }
            .maxByOrNull { it.lastModified() }
    }

    /**
     * The waiting APK to deploy. The apk/ folder is the source of truth — a
     * signed APK can wait there even when this install has no project record
     * yet (a fresh install over a shared folder) — so the slug, appId and
     * versionCode are derived from the file name when the project list is empty.
     *
     * The file name is only a hint: the version code is read from the APK's own
     * manifest. A plain `voicepad.apk` can hold any build, and trusting the name
     * (or the project record) is how a downgrade got offered as "ready".
     */
    private fun deployable(): Deployable? {
        val ws = workspace ?: return null
        val files = ws.list(WorkspacePaths.APK)
            .mapNotNull { f -> f.name?.let { name -> name to f.lastModified() } }
            .filterNot { (name, _) -> name.startsWith("vpc-") || name.endsWith("-signed.apk") }
        if (files.isEmpty()) return null

        data class Candidate(val slug: String, val name: String, val named: Int?, val modified: Long)

        val candidates = files.mapNotNull { (name, modified) ->
            val base = name.removeSuffix(".apk")
            val m = Regex("^([a-z0-9][a-z0-9-]*?)(?:-(\\d+))?$").find(base) ?: return@mapNotNull null
            Candidate(m.groupValues[1], name, m.groupValues[2].toIntOrNull(), modified)
        }
        // One candidate per slug: the highest version code, then the newest file.
        val newest = candidates.groupBy { it.slug }.mapNotNull { (_, list) ->
            list.maxWithOrNull(compareBy({ it.named ?: Int.MIN_VALUE }, { it.modified }))
        }
        val focused = _state.value.focused
        val ordered = newest.sortedWith(
            compareByDescending<Candidate> { it.slug == focused }
                .thenByDescending { it.named ?: Int.MIN_VALUE }
                .thenByDescending { it.modified },
        )
        for (c in ordered) {
            val project = _state.value.projects.firstOrNull { it.slug == c.slug }
            val meta = apkMeta(c.name)
            val appId = meta?.appId?.takeIf { it.isNotBlank() } ?: project?.appId ?: Slugs.appId(c.slug, emptySet())
            val versionCode = meta?.versionCode ?: c.named ?: project?.versionCode ?: 0
            if (parkedDeploy == c.slug to versionCode) continue
            // Never offer a build that isn't strictly newer than what's already
            // installed. A stale APK left in apk/ (e.g. the unsigned original
            // after signing) would otherwise re-offer an installed build, or a
            // downgrade the installer refuses anyway.
            val installed = installedVersion(appId)
            if (installed != null && versionCode <= installed) {
                AppLog.i("deploy", "ignored ${c.name} · vc$versionCode is not newer than the installed vc$installed")
                continue
            }
            return Deployable(c.slug, appId, versionCode)
        }
        return null
    }

    /** The installed version of [appId] in this user, or null when it isn't installed here. */
    private fun installedVersion(appId: String): Int? = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(appId, 0).versionCode
    }.getOrNull()

    /**
     * Package id and version code from the APK's own manifest, for a file in apk/.
     * Scoped storage gives us no path for the shared folder, so the APK is
     * streamed into the cache once and its manifest read from there; the result
     * is cached against the file's stamp because a 40 MB copy is not free.
     */
    private fun apkMeta(name: String): ApkMeta? {
        val ws = workspace ?: return null
        val doc = ws.find("${WorkspacePaths.APK}/$name") ?: return null
        val stamp = "${doc.lastModified()}:${doc.length()}"
        apkMetaCache[name]?.let { (s, meta) -> if (s == stamp) return meta }
        val meta = runCatching {
            val tmp = File(context.cacheDir, "apk-meta.apk")
            context.contentResolver.openInputStream(doc.uri)?.use { input ->
                tmp.outputStream().use { out -> input.copyTo(out, 256 * 1024) }
            } ?: return@runCatching null
            val info = context.packageManager.getPackageArchiveInfo(tmp.absolutePath, 0)
            tmp.delete()
            info?.let { ApkMeta(it.packageName ?: "", it.versionCode) }
        }.getOrNull()
        apkMetaCache[name] = stamp to meta
        return meta
    }

    private data class ApkMeta(val appId: String, val versionCode: Int)

    /** APK file stamp → manifest, so the copy happens once per build, not per refresh. */
    private val apkMetaCache = HashMap<String, Pair<String, ApkMeta?>>()

    private fun apkSlugs(): Set<String> {
        val ws = workspace ?: return emptySet()
        val names = ws.list(WorkspacePaths.APK).mapNotNull { it.name }
        if (names.isEmpty()) return emptySet()
        return _state.value.projects.map { it.slug }.filterTo(mutableSetOf()) { slug ->
            val pattern = apkName(slug)
            val name = names.filter(pattern::matches).maxOrNull() ?: return@filterTo false
            // Only an APK that would actually install counts as "waiting".
            val meta = apkMeta(name) ?: return@filterTo false
            val installed = installedVersion(meta.appId.takeIf { it.isNotBlank() } ?: slug)
            installed == null || meta.versionCode > installed
        }
    }

    private fun apkName(slug: String) = Regex("^${Regex.escape(slug)}(-\\d+)?\\.apk$")

    fun openRunUrl(slug: String) {
        val url = project(slug)?.lastBuild?.runUrl ?: project(slug)?.repo?.let { "https://github.com/$it/actions" } ?: return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun copyLocalCommand(slug: String) {
        toast("~/projects/voicepad-coder/scripts/coder-local-build.sh $slug")
    }

    // endregion

    // region Log

    fun refreshLog(slug: String) {
        val ws = workspace ?: return
        val log = ws.readText(WorkspacePaths.log(slug), 200_000).orEmpty()
        val err = ws.readText(TermuxBridge.sessionErr(slug), 20_000).orEmpty()
        // RPC sessions stream into sessions/<slug>/events.jsonl; older one-shot
        // runs left logs/<slug>.jsonl, which parses the same way.
        val stream = ws.readText(TermuxBridge.sessionEvents(slug), 400_000)
            ?: ws.readText(WorkspacePaths.jsonl(slug), 400_000)
        val events = AgentEvents.parseAll(stream.orEmpty())
        val text = if (err.isBlank()) log else log.trimEnd() + "\n\n== stderr\n" + err.takeLast(4000)
        _state.update { it.copy(log = text, events = events, logProject = slug) }
    }

    fun clearLog(slug: String) {
        workspace?.writeText(WorkspacePaths.log(slug), "")
        _state.update { it.copy(log = "", logProject = slug) }
    }

    // endregion

    // region Plumbing

    private suspend fun ensureRepo(api: GitHubApi, project: CoderProject): GitHubApi.Repo {
        project.repo?.let { full ->
            val (owner, name) = parseRepo(full) ?: throw GitHubException("Bad repo name $full")
            val repo = api.repo(owner, name) ?: throw GitHubException("$full isn't visible to this token.")
            return repo
        }
        val created = api.createRepo(project.slug, "Vibed with VoicePad Coder: ${project.idea.take(120)}", private = _state.value.newReposPrivate)
        update(project.slug) { it.copy(repo = created.fullName, branch = created.defaultBranch) }
        return created
    }

    private suspend fun collect(ws: Workspace, slug: String): Map<String, ByteArray>? {
        val exported = ws.readBytes(WorkspacePaths.export(slug)) ?: return null
        val files = Tars.extractGz(exported)
        if (files.isEmpty()) return null
        // The build workflow is ours; the agent is told not to touch it. It is
        // always refreshed, so projects made before CI signing get the signing
        // and release steps too.
        return files.toMutableMap().apply {
            keys.filter { it.endsWith("coder-build.yml") }.forEach { remove(it) }
            val name = project(slug)?.name ?: slug
            put(ProjectTemplate.WORKFLOW, workflowFor(name))
        }
    }

    /** Same workflow the template ships, for repos attached from GitHub that don't have one. */
    private fun workflowFor(name: String): ByteArray =
        ProjectTemplate.files(name, "com.voicepad.coder.apps.$name", name)
            .first { it.path == ProjectTemplate.WORKFLOW }.text.toByteArray()

    private suspend fun awaitRun(api: GitHubApi, repo: GitHubApi.Repo, since: String): GitHubApi.Run? {
        val deadline = System.currentTimeMillis() + TIMEOUT_BUILD_MS
        while (System.currentTimeMillis() < deadline) {
            val run = api.latestRun(repo.owner, repo.name, "coder-build.yml", since)
            if (run != null) {
                _state.update { it.copy(activity = "Build ${run.status}${run.conclusion?.let { c -> " · $c" } ?: ""}") }
                if (run.status == "completed") return run
            }
            delay(10_000)
        }
        return null
    }

    private suspend fun await(project: CoderProject, job: String, timeoutMs: Long): String? {
        val ws = workspace ?: return null
        val path = WorkspacePaths.job(project.slug, job)
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastLogSize = -1L
        var loggedEvents = 0
        while (System.currentTimeMillis() < deadline) {
            val jobState = ws.readText(path)?.trim()
            if (jobState != null && jobState != "queued" && jobState != "running") return jobState
            val streamed = ws.readText(WorkspacePaths.jsonl(project.slug), 400_000).orEmpty()
            val parsed = AgentEvents.parseAll(streamed)
            val size = ws.size(WorkspacePaths.jsonl(project.slug))
            if (size != lastLogSize) {
                lastLogSize = size
                parsed.drop(loggedEvents).forEach { logAgentEvent(project.slug, it) }
                loggedEvents = parsed.size
                _state.update {
                    it.copy(
                        events = parsed,
                        activity = AgentEvents.headline(parsed) ?: it.activity,
                        logProject = project.slug,
                    )
                }
            }
            delay(1200)
        }
        return null
    }

    /**
     * Follows a session task: reads events.jsonl from byte [from] on (so an
     * earlier task's stream is not replayed), pushes each batch to the UI, and
     * returns when pi says `agent_settled` — or when the send already failed
     * ("no-channel", "no-project").
     */
    private suspend fun awaitSession(slug: String, job: String, from: Long, timeoutMs: Long): String? {
        val ws = workspace ?: return null
        val jobPath = WorkspacePaths.job(slug, job)
        val eventsPath = TermuxBridge.sessionEvents(slug)
        val deadline = System.currentTimeMillis() + timeoutMs
        val seen = ArrayList<AgentEvent>()
        var offset = from
        var carry = ""
        while (System.currentTimeMillis() < deadline) {
            val state = ws.readText(jobPath)?.trim()
            if (state != null && state != "queued" && state != "running") return state
            val bytes = readFrom(ws, eventsPath, offset)
            if (bytes != null && bytes.isNotEmpty()) {
                offset += bytes.size
                // A chunk may stop mid-line; keep the tail for the next read.
                val text = carry + String(bytes, Charsets.UTF_8).replace("\u0000", "")
                val lines = text.split("\n")
                carry = lines.last()
                val complete = lines.dropLast(1)
                val parsed = AgentEvents.parseAll(complete.joinToString("\n"))
                val end = complete.lastOrNull { AgentEvents.settled(it) }
                parsed.forEach { logAgentEvent(slug, it) }
                if (parsed.isNotEmpty()) {
                    seen += parsed
                    if (seen.size > MAX_EVENTS) seen.subList(0, seen.size - MAX_EVENTS).clear()
                    val snapshot = seen.toList()
                    _state.update {
                        it.copy(
                            events = snapshot,
                            activity = AgentEvents.headline(snapshot) ?: it.activity,
                            logProject = slug,
                        )
                    }
                }
                if (end != null) {
                    // A provider failure is the last real thing that happened.
                    val lastReal = seen.lastOrNull { it.kind != AgentEvent.Kind.STATUS }
                    return when {
                        AgentEvents.settledAborted(end) -> "aborted"
                        lastReal?.kind == AgentEvent.Kind.ERROR -> "error"
                        else -> "done"
                    }
                }
            }
            delay(POLL_MS)
        }
        return null
    }

    /** Bytes of [path] from [offset] on; null when the file isn't there (yet). */
    private fun readFrom(ws: Workspace, path: String, offset: Long): ByteArray? {
        val file = ws.find(path) ?: return null
        if (file.length() <= offset) return ByteArray(0)
        return runCatching {
            context.contentResolver.openInputStream(file.uri)?.use { input ->
                var skipped = 0L
                while (skipped < offset) {
                    val n = input.skip(offset - skipped)
                    if (n <= 0) break
                    skipped += n
                }
                input.readBytes()
            }
        }.getOrNull()
    }

    private fun apkInside(zip: ByteArray): String? {
        ZipInputStream(java.io.ByteArrayInputStream(zip)).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".apk")) return entry.name
            }
        }
        return null
    }

    private fun unzipOne(zip: ByteArray, name: String): ByteArray {
        ZipInputStream(java.io.ByteArrayInputStream(zip)).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                if (entry.name == name) return stream.readBytes()
            }
        }
        error("$name isn't in the artifact")
    }

    private fun uniqueSlug(base: String, taken: Set<String>): String {
        if (base !in taken) return base
        var n = 2
        while ("$base-$n" in taken) n++
        return "$base-$n"
    }

    private fun parseRepo(full: String): Pair<String, String>? {
        val parts = full.trim().trim('/').removePrefix("https://github.com/").split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) return null
        return parts[0] to parts[1].removeSuffix(".git")
    }

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date())

    private fun start(slug: String, activity: String) {
        AppLog.i("run", "[$slug] $activity")
        _state.update { it.copy(busy = slug, activity = activity, message = null, startedAt = System.currentTimeMillis()) }
        update(slug) { it.copy(status = activity) }
    }

    private fun busy(slug: String?) = _state.update { it.copy(busy = slug, activity = "", startedAt = 0L) }

    private fun fail(slug: String, message: String) {
        AppLog.e("run", "[$slug] failed: $message")
        update(slug) { it.copy(status = message.take(140)) }
        _state.update { it.copy(message = message) }
    }

    /**
     * The agent's own stream, one line per event, into the app log: this is what
     * "what did it actually do" means for a later session. Errors keep their
     * whole message; everything else is trimmed to a readable line.
     */
    private fun logAgentEvent(slug: String, event: AgentEvent) {
        val line = "[$slug] ${event.kind.name.lowercase()} ${event.title}" +
            (event.detail?.let { "\n    " + it.replace("\n", "\n    ").take(800) } ?: "")
        if (event.kind == AgentEvent.Kind.ERROR) AppLog.e("agent", line) else AppLog.i("agent", line)
    }

    /** State the app shows the user, logged only when it actually moves. */
    private fun logStateChange(prev: UiState, next: UiState) {
        if (next.mode != prev.mode) AppLog.i("coder", "mode ${prev.mode} → ${next.mode}")
        if (next.focused != prev.focused) AppLog.i("coder", "focused ${prev.focused ?: "—"} → ${next.focused ?: "—"}")
        if (next.busy != prev.busy) AppLog.i("coder", "busy ${prev.busy ?: "—"} → ${next.busy ?: "—"}")
        if (next.paused != prev.paused) AppLog.i("coder", "paused ${prev.paused ?: "—"} → ${next.paused ?: "—"}")
        if (next.message != null && next.message != prev.message) AppLog.i("coder", "message: ${next.message}")
        if (next.reposError != null && next.reposError != prev.reposError) AppLog.e("github", "repos: ${next.reposError}")
        if (next.repoDetailError != null && next.repoDetailError != prev.repoDetailError) AppLog.e("github", "repo detail: ${next.repoDetailError}")
        if (next.workspacePath != prev.workspacePath) AppLog.i("coder", "workspace → ${next.workspacePath ?: "—"}")
        if (next.agent != prev.agent) AppLog.i("coder", "agent → ${next.agent.kind.label}/${next.agent.provider.label}/${next.agent.model}")
        if (next.hasToken != prev.hasToken) AppLog.i("github", if (next.hasToken) "token set" else "token gone")
        if (next.shizukuReady != prev.shizukuReady) AppLog.i("device", "shizuku ${next.shizukuReady}")
        if (next.phoneControlReady != prev.phoneControlReady) AppLog.i("device", "phone control ${next.phoneControlReady}")
        if (next.overlayGranted != prev.overlayGranted) AppLog.i("device", "overlay ${next.overlayGranted}")
        if (next.observing != prev.observing) AppLog.i("observe", "observing ${next.observing}")
        if (next.micRecording != prev.micRecording) AppLog.i("observe", "mic ${next.micRecording}")
        if (next.deployReady != prev.deployReady) AppLog.i("deploy", next.deployReady?.let { "ready ${it.slug} · vc${it.versionCode}" } ?: "cleared")
    }

    /** Minutes since the epoch: fits in versionCode's Int and always moves forward. */
    private fun versionNow(): Int = (System.currentTimeMillis() / 60_000L).toInt()

    /** Toasts come from every dispatcher (screenshots, steering, installs), so they always hop to main. */
    fun toast(text: String) {
        mainHandler.post { Toast.makeText(context.applicationContext, text, Toast.LENGTH_SHORT).show() }
    }

    /** A one-line answer to the user: a toast, never a modal and never the clipboard. */
    fun say(text: String) = toast(text)

    private fun project(slug: String): CoderProject? = _state.value.projects.firstOrNull { it.slug == slug }

    private fun update(slug: String, block: (CoderProject) -> CoderProject) {
        save(_state.value.projects.map { if (it.slug == slug) block(it) else it })
    }

    private fun save(projects: List<CoderProject>) {
        prefs.edit().putString("projects", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(CoderProject.serializer()), projects)).apply()
        _state.update { it.copy(projects = projects) }
    }

    private fun load(): UiState {
        val projects = runCatching {
            prefs.getString("projects", null)?.let {
                json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(CoderProject.serializer()), it)
            }
        }.getOrNull().orEmpty()
        val agent = runCatching {
            prefs.getString("agent", null)?.let { json.decodeFromString(AgentSettings.serializer(), it) }
        }.getOrNull() ?: AgentSettings()
        return UiState(
            projects = projects,
            agent = agent,
            hasToken = token.isNotBlank(),
            hasApiKey = apiKey.isNotBlank(),
            termuxInstalled = TermuxBridge.installed(context),
            workspaceName = workspace?.displayName,
            workspacePath = workspace?.realPath,
            sharpenIdeas = prefs.getBoolean("sharpenIdeas", false),
            // The last project worked on, or the newest one: Observe and the
            // status strip always have somewhere to point.
            focused = prefs.getString("focused", null)?.takeIf { slug -> projects.any { it.slug == slug } }
                ?: projects.lastOrNull()?.slug,
            readyToInstall = null,
            watched = RepoAllowlist.decode(prefs.getString("watched", null)),
            newReposPrivate = prefs.getBoolean("newReposPrivate", true),
            onboardingDone = prefs.getBoolean("onboardingDone", false),
            // A deck agent that is no longer offered (codex) falls back to pi, so
            // the chips always show a selection that can be pressed.
            deckAgent = runCatching { AgentKind.valueOf(prefs.getString(DECK_AGENT, null) ?: AgentKind.PI.name) }
                .getOrDefault(AgentKind.PI)
                .takeIf { it in AgentKind.offered } ?: AgentKind.PI,
            capabilities = runCatching {
                prefs.getString("capabilities", null)?.let { json.decodeFromString(Capabilities.serializer(), it) }
            }.getOrNull() ?: Capabilities(),
        )
    }

    private companion object {
        const val TIMEOUT_AGENT_MS = 30 * 60 * 1000L
        const val TIMEOUT_EXPORT_MS = 3 * 60 * 1000L
        const val TIMEOUT_BUILD_MS = 25 * 60 * 1000L
        /** How often the session's events file is read while a task runs. */
        const val POLL_MS = 900L
        /** Events kept in memory for the overlay; older ones stay in the file. */
        const val MAX_EVENTS = 400
        /** Coder prefs: the prompt library's tag map and manual order, as JSON. */
        const val PROMPT_TAGS = "promptTags"
        const val PROMPT_ORDER = "promptOrder"
        /** How long after a clear the clipboard listener's echo is ignored. */
        const val CLIP_CLEAR_MS = 800L
        /** The agent the prompt deck's buttons target. */
        const val DECK_AGENT = "deckAgent"
    }
}

/**
 * A one-token probe of a model provider, so onboarding's "test" button can say
 * `ok` or the verbatim error (401/429/timeout/…) rather than paraphrasing it.
 * OpenAI-compatible endpoints share the chat/completions shape; Anthropic gets
 * its own messages shape.
 */
internal object ProviderProbe {

    fun test(provider: Provider, model: String, key: String, baseUrl: String): String {
        if (model.isBlank()) return "no model chosen"
        val url = when (provider) {
            Provider.DEEPSEEK -> "https://api.deepseek.com/chat/completions"
            Provider.OPENAI -> "https://api.openai.com/v1/chat/completions"
            Provider.OPENROUTER -> "https://openrouter.ai/api/v1/chat/completions"
            Provider.ANTHROPIC -> "https://api.anthropic.com/v1/messages"
            Provider.LOCAL -> baseUrl.ifBlank { return "Local provider needs an endpoint URL" }.trimEnd('/') + "/chat/completions"
        }
        val body = """{"model":"${jsonEscape(model)}","max_tokens":8,"messages":[{"role":"user","content":"ping"}]}"""
        val connection = try {
            (java.net.URI(url).toURL().openConnection() as java.net.HttpURLConnection)
        } catch (t: Throwable) {
            return t.message ?: t.javaClass.simpleName
        }
        return try {
            connection.apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 20_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                when {
                    provider == Provider.ANTHROPIC -> {
                        setRequestProperty("x-api-key", key)
                        setRequestProperty("anthropic-version", "2023-06-01")
                    }
                    key.isNotBlank() -> setRequestProperty("Authorization", "Bearer $key")
                }
            }
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }?.trim().orEmpty()
            if (code in 200..299) "ok" else "HTTP $code: ${text.take(300).ifBlank { connection.responseMessage ?: "error" }}"
        } catch (t: Throwable) {
            t.message ?: t.javaClass.simpleName
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun jsonEscape(text: String): String =
        text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
}
