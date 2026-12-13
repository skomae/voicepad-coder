@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voicepad.app.AppLog
import com.voicepad.app.RecordingController
import com.voicepad.app.coder.AgentEvent
import com.voicepad.app.coder.AgentEventsList
import com.voicepad.app.coder.AgentKind
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.CoderProject
import com.voicepad.app.coder.DoctorStatus
import com.voicepad.app.coder.FixKind
import com.voicepad.app.coder.Provider
import com.voicepad.app.coder.CoderController.Mode
import com.voicepad.app.coder.Carrying
import com.voicepad.app.coder.Transport
import com.voicepad.app.coder.label

/**
 * Coder: three modes on one dark instrument panel.
 *
 *  - Idea    write an idea (spoken or typed), optionally sharpen it on-device,
 *            then create the project and hand it to the agent.
 *  - Repo    pick one of the user's GitHub repos and work in it.
 *  - Observe say what is wrong about a running app; screenshots ride along.
 *
 * Any mode can be running the agent: the strip along the bottom says what it
 * is doing, how to attach from Termux, and how to stop it. Utterances spoken
 * mid-run queue in the steering strip above it (left dismisses, right sends
 * now) instead of throwing the task away.
 */
@Composable
fun CoderScreen(
    controller: CoderController,
    latestNote: String?,
    onBack: () -> Unit,
    onOpenNotes: () -> Unit,
    onShowOnGlasses: (String) -> Unit = {},
    speech: RecordingController? = null,
) {
    val state by controller.state.collectAsStateWithLifecycle()
    val speechState = if (speech != null) speech.state.collectAsStateWithLifecycle().value else null
    val context = LocalContext.current
    val activity = context as? Activity

    var showSettings by remember { mutableStateOf(false) }
    var showSetupHelp by remember { mutableStateOf(false) }
    var showPrompts by remember { mutableStateOf(false) }
    var promptImportFor by remember { mutableStateOf<String?>(null) }
    var directionFor by remember { mutableStateOf<String?>(null) }
    var logSlug by remember { mutableStateOf<String?>(null) }
    var attachFor by remember { mutableStateOf<String?>(null) }
    var showDoctor by remember { mutableStateOf(false) }
    var helpMode by remember { mutableStateOf(false) }
    var showHelpIndex by remember { mutableStateOf(false) }
    var helpCard by remember { mutableStateOf<HelpEntry?>(null) }
    val snackbar = remember { SnackbarHostState() }

    val recording = speechState?.isRecording == true
    val liveText = speechState?.liveText.orEmpty()
    // Fold / split-screen: panes stack on narrow windows, sit side by side when wide.
    val compact = currentWidthIsCompact()

    LaunchedEffect(Unit) { controller.refresh() }

    // First run: the capabilities screen, once. Skip leaves defaults.
    if (!state.onboardingDone) {
        OnboardingScreen(controller, state)
        return
    }

    // Back into the app (or into this screen) re-reads the shared folder, so an
    // APK dropped there by the Mac build shows its install action.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) controller.refresh() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // Shizuku needs a runtime grant before screencap/pm install can run. Ask the
    // first time Observe is opened rather than at launch.
    LaunchedEffect(state.mode, state.shizukuReady) {
        if (state.mode == Mode.OBSERVE && !state.shizukuReady && activity != null) {
            controller.requestShizuku(activity!!)
        }
    }

    // The observe session's microphone lives on the HUD widget (push-to-talk),
    // not here: observing launches the target app and backgrounds the coder, and
    // nothing records continuously while it is on.

    state.message?.let { message ->
        LaunchedEffect(message) {
            snackbar.showSnackbar(message)
            controller.dismissMessage()
        }
    }

    val actions = remember(controller, onShowOnGlasses) {
        ProjectActions(
            onLog = { slug -> logSlug = slug; controller.refreshLog(slug) },
            onAttachRepo = { slug -> attachFor = slug },
            onDirection = { slug -> directionFor = slug },
            onImportDirection = { slug -> promptImportFor = slug; showPrompts = true },
        )
    }

    val stopTalking: ((String) -> Unit) -> Unit = { onSaid ->
        val s = speech
        if (s == null) {
            // No speech plumbing on this host: say something rather than nothing.
            controller.say("Microphone isn't available here — type the idea instead.")
        } else {
            val said = s.state.value.liveText
            s.stop()
            if (said.isNotBlank()) onSaid(said) else controller.say("Nothing was picked up.")
        }
    }

    // Prompt-against-repo starts with your voice: the mic opens with the deck,
    // and closes with it (a swipe-away shouldn't leave a recording running).
    var repoPromptWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.repoPromptFor) {
        val open = state.repoPromptFor != null
        if (open && !repoPromptWasOpen) {
            if (speech != null && !speech.state.value.isRecording) speech.start()
        } else if (!open && repoPromptWasOpen && speech?.state?.value?.isRecording == true) {
            speech.stop()
        }
        repoPromptWasOpen = open
    }

    // While the deck is open, each utterance the engine commits becomes a take
    // with its own buttons — words are acted on as they land, not at Stop.
    DisposableEffect(speech, state.repoPromptFor) {
        if (speech != null && state.repoPromptFor != null) {
            // Whatever was said before the deck opened is not a take.
            speech.skipHeardText()
            speech.onUtterance = { said -> controller.addRepoTake(said) }
        }
        onDispose { speech?.onUtterance = null }
    }

    Box(Modifier.fillMaxSize().background(CoderInk)) {
        Scaffold(
            containerColor = CoderInk,
            snackbarHost = { SnackbarHost(snackbar) },
            topBar = {
                CoderTopBar(
                    state = state,
                    latestNote = latestNote,
                    onBack = onBack,
                    onOpenNotes = onOpenNotes,
                    onMode = controller::setMode,
                    onLastNote = { latestNote?.let { controller.setDraft(it) } ?: controller.say("No transcript yet.") },
                    onPrompts = { promptImportFor = null; showPrompts = true },
                    onGlasses = { onShowOnGlasses(state.log) },
                    onSettings = { showSettings = true },
                    onHelp = { helpMode = !helpMode; helpCard = null },
                    onHelpIndex = { showHelpIndex = true },
                    helpActive = helpMode,
                )
            },
        ) { insets ->
            Column(Modifier.fillMaxSize().padding(insets).navigationBarsPadding()) {
                Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                    when (state.mode) {
                        Mode.IDEA -> IdeaMode(
                            controller = controller,
                            state = state,
                            recording = recording,
                            liveText = liveText,
                            compact = compact,
                            onMic = {
                                if (recording) stopTalking { said -> controller.addTranscript(said) }
                                else startSpeech(speech, controller)
                            },
                            actions = actions,
                        )
                        Mode.REPO -> RepoMode(controller, state, compact = compact)
                        Mode.OBSERVE -> ObserveMode(
                            controller = controller,
                            state = state,
                            recording = recording,
                            liveText = liveText,
                            compact = compact,
                            onMic = {
                                if (recording) stopTalking { said -> controller.handleUtterance(said) }
                                else startSpeech(speech, controller)
                            },
                        )
                    }
                }
                SteeringStrip(controller, state)
                EnginePeek(
                    state = state,
                    onDoctor = {
                        showDoctor = true
                        activity?.let { controller.ensureTermuxPermission(it) }
                        controller.runDoctor()
                    },
                    onAttach = controller::copyAttach,
                )
                AgentStatusStrip(
                    state = state,
                    onHalt = { state.busy?.let(controller::halt) ?: state.focused?.let(controller::halt) ?: controller.say("Nothing is running.") },
                    onAttach = controller::copyAttach,
                    onExpand = {
                        state.busy?.let { logSlug = it; controller.refreshLog(it) }
                            ?: state.focused?.let { logSlug = it; controller.refreshLog(it) }
                            ?: controller.say("No agent has run yet.")
                    },
                )
            }
        }

        // The neon halo stays on the agent overlay only: it breathes along the
        // screen edge while a run is live, and nowhere else.
        if (state.busy != null) {
            com.voicepad.app.coder.AgentHalo(active = true, modifier = Modifier.fillMaxSize())
        }
        // Explain mode dims the UI; the overlay above shows what each element does.
        if (helpMode) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)))
        }
    }

    if (helpMode) {
        HelpOverlay(state = state, onEntry = { helpCard = it }, onDone = { helpMode = false })
    }
    if (showHelpIndex) {
        HelpIndexSheet(state = state, onDismiss = { showHelpIndex = false })
    }
    if (showDoctor) {
        DoctorPanel(controller = controller, state = state, onDismiss = { showDoctor = false })
    }
    helpCard?.let { entry ->
        HelpCard(entry = entry, state = state, onDismiss = { helpCard = null })
    }

    logSlug?.let { slug ->
        AgentLogSheet(
            state = state,
            slug = slug,
            onRefresh = { controller.refreshLog(slug) },
            onClear = { controller.clearLog(slug) },
            onGlasses = onShowOnGlasses,
            onOpenRunUrl = { controller.openRunUrl(slug) },
            onDismiss = { logSlug = null },
        )
    }

    attachFor?.let { slug ->
        AttachRepoDialog(
            suggested = state.projects.firstOrNull { it.slug == slug }?.repo.orEmpty(),
            onDismiss = { attachFor = null },
            onConfirm = { full -> attachFor = null; controller.openRepo(full) },
        )
    }

    if (showSettings) CoderSettingsSheet(controller, state, activity, onDismiss = { showSettings = false }, onHelpIndex = { showSettings = false; showHelpIndex = true }) { showSettings = false; showSetupHelp = true }
    if (showSetupHelp) TermuxHelpDialog(controller, state, onDismiss = { showSetupHelp = false })

    if (showPrompts) {
        PromptLibrarySheet(
            controller = controller,
            state = state,
            importFor = promptImportFor,
            onDismiss = { showPrompts = false; promptImportFor = null },
        )
    }
    directionFor?.let { slug ->
        DirectionSheet(
            controller = controller,
            state = state,
            slug = slug,
            onImport = { directionFor = null; promptImportFor = slug; showPrompts = true },
            onDismiss = { directionFor = null },
        )
    }
    if (state.repoPromptFor != null) {
        RepoPromptSheet(
            controller = controller,
            state = state,
            recording = recording,
            liveText = liveText,
            onMic = {
                // Stopping is enough: the final pass commits the last utterance
                // and the callback below turns it into a take, so nothing is
                // added twice.
                if (recording) speech?.stop() ?: Unit
                else startSpeech(speech, controller, "Microphone isn't available here — type the prompt instead.")
            },
            onDismiss = { controller.closeRepoPrompt() },
        )
    }
}

/** Starts the mic, and says so when the model behind it is still arriving. */
private fun startSpeech(
    speech: RecordingController?,
    controller: CoderController,
    unavailable: String = "Microphone isn't available here.",
) {
    if (speech == null) {
        controller.say(unavailable)
        return
    }
    if (!speech.isEngineReady) {
        controller.say("The speech model isn't downloaded yet — fetching it now; type instead if you're in a hurry.")
    }
    speech.start()
}

// ---------------------------------------------------------------- chrome

@Composable
private fun CoderTopBar(
    state: CoderController.UiState,
    latestNote: String?,
    onBack: () -> Unit,
    onOpenNotes: () -> Unit,
    onMode: (Mode) -> Unit,
    onLastNote: () -> Unit,
    onPrompts: () -> Unit,
    onGlasses: () -> Unit,
    onSettings: () -> Unit,
    onHelp: () -> Unit,
    onHelpIndex: () -> Unit,
    helpActive: Boolean,
) {
    // The narrow (folded) screen is 1140px wide: the title and the 34dp icons
    // together push the last icon — the settings gear — past the right edge, so
    // on a compact screen the title goes and the icons shrink to fit.
    val compact = currentWidthIsCompact()
    val iconButton = if (compact) 30.dp else 34.dp
    val iconSize = if (compact) 16.dp else 18.dp
    Surface(color = CoderInk) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Close, "Close the coder", tint = CoderDim, modifier = Modifier.size(18.dp))
            }
            if (!compact) {
                Text("Coder", color = CoderText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(14.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Mode.entries.forEach { mode ->
                    PillButton(text = mode.label, selected = state.mode == mode, onClick = { onMode(mode) })
                }
            }
            Spacer(Modifier.weight(1f))
            if (state.mode == Mode.IDEA && !latestNote.isNullOrBlank()) {
                PillButton(
                    text = "last note",
                    selected = false,
                    onClick = onLastNote,
                    icon = { Icon(Icons.Default.Mic, null, tint = CoderDim, modifier = Modifier.size(12.dp)) },
                )
                Spacer(Modifier.width(8.dp))
            }
            if (state.busy != null) {
                LiveDot(size = 6)
                Spacer(Modifier.width(4.dp))
                Text("agent", color = CoderPurple, fontSize = 10.sp, fontFamily = Mono)
                Spacer(Modifier.width(10.dp))
            }
            if (state.shizukuReady) {
                MonoLine("shizuku", size = 9, color = CoderGreen.copy(alpha = 0.8f))
                Spacer(Modifier.width(6.dp))
            }
            IconButton(onClick = onOpenNotes, modifier = Modifier.size(iconButton)) {
                Icon(Icons.AutoMirrored.Filled.Article, "Transcription / notes", tint = CoderDim, modifier = Modifier.size(iconSize))
            }
            IconButton(onClick = onPrompts, modifier = Modifier.size(iconButton)) {
                Icon(Icons.Default.Bookmark, "Prompt library", tint = CoderDim, modifier = Modifier.size(iconSize))
            }
            IconButton(onClick = onGlasses, modifier = Modifier.size(iconButton)) {
                Icon(Icons.Default.Visibility, "Show the log on the glasses", tint = CoderDim, modifier = Modifier.size(iconSize))
            }
            Box(
                Modifier.size(iconButton).combinedClickable(
                    onClick = onHelp,
                    onLongClick = onHelpIndex,
                ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Filled.Help, "Explain the screen", tint = if (helpActive) CoderPurple else CoderDim, modifier = Modifier.size(iconSize))
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(iconButton)) {
                Icon(Icons.Default.Settings, "Coder settings", tint = CoderDim, modifier = Modifier.size(iconSize))
            }
        }
    }
}

/** The steering strip: one row per utterance waiting out its six seconds. */
@Composable
private fun SteeringStrip(controller: CoderController, state: CoderController.UiState) {
    if (state.steering.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        state.steering.take(3).forEach { item ->
            SteeringRow(
                text = item.text,
                remaining = item.remaining,
                modelLabel = null,
                onDismiss = { controller.dismissSteer(item.id) },
                onSubmitNow = { controller.sendSteerNow(item.id) },
            )
        }
    }
}

// ---------------------------------------------------------------- sheets

@Composable
private fun AgentLogSheet(
    state: CoderController.UiState,
    slug: String,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onGlasses: (String) -> Unit,
    onOpenRunUrl: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel) {
        Column(Modifier.fillMaxWidth().height(440.dp).padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("agent · $slug")
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onRefresh) { Text("refresh", color = CoderDim, fontSize = 11.sp, fontFamily = Mono) }
                TextButton(onClick = { onGlasses(state.log) }) { Text("glasses", color = CoderDim, fontSize = 11.sp, fontFamily = Mono) }
                IconButton(onClick = onClear, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Delete, "Clear the log", tint = CoderDim, modifier = Modifier.size(16.dp))
                }
            }
            Hairline()
            Spacer(Modifier.height(4.dp))
            if (state.events.isNotEmpty()) {
                // L1 (feed rows) expand to L2 (the raw event); build/install rows link to L3 (the artifact).
                FeedList(state = state, slug = slug, onOpenRunUrl = onOpenRunUrl, modifier = Modifier.weight(1f))
                Hairline()
                Text(
                    state.log.takeLast(2000).ifBlank { "(empty)" },
                    color = CoderDim,
                    fontSize = 9.sp,
                    fontFamily = Mono,
                    maxLines = 6,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(vertical = 6.dp),
                )
            } else {
                Text(
                    state.log.ifBlank { "Nothing yet. Vibe a project and its stream lands here." },
                    color = CoderDim,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                )
            }
        }
    }
}

@Composable
private fun AttachRepoDialog(suggested: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf(suggested) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CoderPanel,
        title = { Text("Work in a repo", color = CoderText, fontSize = 16.sp) },
        text = {
            Column {
                MonoLine("owner/name of a private repo", size = 10)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 13.sp, fontFamily = Mono),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text("Attach", color = CoderPurple) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel", color = CoderDim) } },
    )
}

@Composable
private fun TermuxHelpDialog(controller: CoderController, state: CoderController.UiState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CoderPanel,
        title = { Text("The agent runs in Termux", color = CoderText, fontSize = 16.sp) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                MonoLine("Termux: ${if (controller.termuxInstalled()) "installed" else "not installed"}", size = 11, color = if (controller.termuxInstalled()) CoderGreen else CoderAmber)
                Spacer(Modifier.height(8.dp))
                Text(
                    "1. Termux from F-Droid (not Play).\n" +
                        "2. Allow VoicePad Coder to send it commands — the line below does that.\n" +
                        "3. In Termux: pkg install nodejs git tmux && npm i -g @earendil-works/pi-coding-agent\n" +
                        "4. Add the API key in settings, then vibe.",
                    color = CoderText,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Spacer(Modifier.height(10.dp))
                Surface(color = CoderInk, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        controller.termuxSetupCommand(),
                        Modifier.padding(8.dp),
                        color = CoderText,
                        fontSize = 10.sp,
                        fontFamily = Mono,
                    )
                }
                Spacer(Modifier.height(6.dp))
                // No clipboard anywhere in this app: the line is on screen to copy by hand.
                TextButton(onClick = { controller.toast("Run the line above in Termux once") }) {
                    Text("how do I run it?", color = CoderDim, fontSize = 11.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = CoderPurple) } },
    )
}

@Composable
private fun CoderSettingsSheet(
    controller: CoderController,
    state: CoderController.UiState,
    activity: Activity?,
    onDismiss: () -> Unit,
    onHelpIndex: () -> Unit,
    onSetupHelp: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) controller.pickWorkspace(uri)
    }
    var token by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var agent by remember { mutableStateOf(state.agent) }
    val context = LocalContext.current
    // Bumped by a delete, so the size line re-reads the folder instead of
    // showing a stale number for as long as the sheet is open.
    var logsVersion by remember { mutableStateOf(0) }
    var logging by remember(logsVersion) { mutableStateOf(AppLog.enabled()) }
    var showLogs by remember { mutableStateOf(false) }
    // The allow-list rows need the account's repos in hand.
    LaunchedEffect(Unit) { controller.refreshRepos() }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel) {
        if (showLogs) LogViewerDialog(onDismiss = { showLogs = false })
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            SectionLabel("coder settings")
            Spacer(Modifier.height(10.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    SectionLabel("project folder")
                    MonoLine(state.workspacePath ?: "not chosen — needed before anything can be written", size = 10, maxLines = 2)
                }
                TextButton(onClick = { picker.launch(null) }) { Text("choose", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono) }
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("capabilities · consent")
            MonoLine("granted once, revocable here; a missing capability is reported as a state, never re-prompted.", size = 9, maxLines = 2)
            Spacer(Modifier.height(4.dp))
            CapabilityToggle("screen control", "AccessibilityService · gestures · content", state.capabilities.screenControl) { controller.setCapabilities(state.capabilities.copy(screenControl = it)) }
            CapabilityToggle("screen capture", "takeScreenshot", state.capabilities.screenCapture) { controller.setCapabilities(state.capabilities.copy(screenCapture = it)) }
            CapabilityToggle("install packages", "Shizuku · uid 2000", state.capabilities.install) { controller.setCapabilities(state.capabilities.copy(install = it)) }
            CapabilityToggle("GitHub", "repo scope", state.capabilities.github) { controller.setCapabilities(state.capabilities.copy(github = it)) }
            CapabilityToggle("provider spend", "deepseek · deepseek-flash", state.capabilities.provider) { controller.setCapabilities(state.capabilities.copy(provider = it)) }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("sharpen ideas on-device")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (state.modelReady) "A small GGUF rewrites the idea as a brief before it is sent."
                    else "Off: no 0.5B model in files/llm, so spoken ideas are sent exactly as said.",
                    color = CoderDim,
                    fontSize = 11.sp,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = state.modelReady && state.sharpenIdeas,
                    onCheckedChange = { if (state.modelReady) controller.setSharpenIdeas(it) },
                    enabled = state.modelReady,
                )
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("screenshots · Shizuku")
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLine(
                    if (state.shizukuReady) "running and allowed" else "not running or not allowed",
                    size = 10,
                    color = if (state.shizukuReady) CoderGreen else CoderDim,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { activity?.let { controller.requestShizuku(it) } ?: controller.toast("No activity to ask from") }) {
                    Text("allow", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono)
                }
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("phone control · AccessibilityService")
            MonoLine("tap, swipe, type, read the screen, screenshot and launch apps — exposed to the agent as `vpc` in Termux", size = 9, maxLines = 2)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLine(
                    if (state.phoneControlReady) "enabled" else "not enabled",
                    size = 10,
                    color = if (state.phoneControlReady) CoderGreen else CoderDim,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { activity?.let { controller.openAccessibilitySettings(it) } ?: controller.openAccessibilitySettings() }) {
                    Text(if (state.phoneControlReady) "settings" else "enable", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLine("loopback server · 127.0.0.1:8790", size = 9, modifier = Modifier.weight(1f))
                TextButton(onClick = { controller.startPhoneControl(activity) }) { Text("start host", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono) }
                TextButton(onClick = { controller.stopPhoneControl() }) { Text("stop host", color = CoderDim, fontSize = 11.sp, fontFamily = Mono) }
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("display over other apps · HUD")
            MonoLine("the floating HUD — L0 line, pause/steer/halt, deploy banner, draw-to-crop — floats over the target app and needs this", size = 9, maxLines = 2)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLine(
                    if (state.overlayGranted) "granted" else "not granted — draw mode and the deploy banner are unavailable",
                    size = 10,
                    color = if (state.overlayGranted) CoderGreen else CoderAmber,
                    maxLines = 2,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { activity?.let { controller.openOverlaySettings(it) } ?: controller.openOverlaySettings() }) {
                    Text(if (state.overlayGranted) "settings" else "enable", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLine("draw mode · circle what you mean, then name it", size = 10, modifier = Modifier.weight(1f))
                Switch(
                    checked = state.drawMode,
                    onCheckedChange = { controller.setDrawMode(it) },
                    enabled = state.overlayGranted,
                    modifier = Modifier.height(24.dp),
                )
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("GitHub · repo and CI builds only")
            MonoLine("vibing and the Mac build need no token; repos, pushes and Actions do", size = 9, maxLines = 2)
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(if (state.hasToken) "replace token" else "token", color = CoderDim) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            Row {
                TextButton(onClick = { controller.setToken(token); token = ""; controller.refreshRepos() }) {
                    Text("save token", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono)
                }
                if (state.hasToken) {
                    TextButton(onClick = { controller.setToken(""); controller.refreshRepos() }) {
                        Text("forget", color = CoderDim, fontSize = 11.sp, fontFamily = Mono)
                    }
                }
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            SectionLabel("watched repos · ${state.watched.size}")
            MonoLine("Watched repos are the only ones surfaced proactively and the only ones the agent may read.", size = 9, maxLines = 2)
            Spacer(Modifier.height(6.dp))
            when {
                !state.hasToken -> MonoLine("add a token above to list repos", size = 10)
                state.reposLoading -> Working("loading repos…")
                state.repos.isEmpty() && state.reposError == null -> MonoLine("no repos yet", size = 10)
                state.reposError != null -> MonoLine(state.reposError, size = 10, color = CoderAmber, maxLines = 2)
                else -> state.repos.forEach { repo ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(repo.fullName, color = CoderText, fontSize = 12.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Switch(
                            checked = repo.fullName in state.watched,
                            onCheckedChange = { controller.toggleWatched(repo.fullName) },
                            modifier = Modifier.height(24.dp),
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                MonoLine("new repos start", size = 10)
                Spacer(Modifier.weight(1f))
                PillButton(
                    text = if (state.newReposPrivate) "private" else "public",
                    selected = false,
                    onClick = { controller.setNewReposPrivate(!state.newReposPrivate) },
                )
            }
            Hairline(Modifier.padding(vertical = 10.dp))

            // How a command reaches Termux is a fact, not a setting to trust:
            // show what is carrying it and, when nothing is, the line that fixes it.
            SectionLabel("transport")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Transport.entries.forEach { kind ->
                    PillButton(kind.label(), state.transportChoice == kind, { controller.setTransport(kind) })
                }
            }
            Spacer(Modifier.height(4.dp))
            MonoLine(
                when (state.carrying) {
                    Carrying.QUEUE -> "queue · the Termux daemon is answering"
                    Carrying.INTENT -> "intent · Termux's RUN_COMMAND service"
                    Carrying.NONE ->
                        if (state.bridgeCommand != null) "off · the ROM blocks the intent path — start the bridge below"
                        else "off · pick a workspace folder first"
                    null -> "checking…"
                },
                color = CoderDim,
                size = 9,
                maxLines = 2,
            )
            if (state.carrying != Carrying.QUEUE) {
                state.bridgeCommand?.let { command ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        MonoLine(command, color = CoderDim, size = 9, maxLines = 2, modifier = Modifier.weight(1f))
                        TextButton(onClick = { controller.copyExplicit(command) }) {
                            Text("copy", color = CoderPurple, fontSize = 10.sp, fontFamily = Mono)
                        }
                    }
                }
            }

            SectionLabel("agent")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AgentKind.offered.forEach { kind ->
                    PillButton(kind.short, agent.kind == kind, { agent = agent.copy(kind = kind) })
                }
            }
            Spacer(Modifier.height(4.dp))
            // The exact command a run will use, so the agent row isn't a guess.
            MonoLine(
                "${agent.kind.label} · " + agent.command().ifBlank { "custom command (set below)" },
                color = CoderDim,
                size = 9,
                maxLines = 2,
            )
            // A saved codex/custom choice still runs, it just isn't offered.
            if (agent.kind !in AgentKind.offered) {
                MonoLine(
                    "${agent.kind.short} is not offered right now — pick pi, claude or hermes",
                    color = CoderDim,
                    size = 9,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Provider.entries.take(3).forEach { provider ->
                    PillButton(provider.label, agent.provider == provider, {
                        agent = agent.copy(
                            provider = provider,
                            model = if (agent.model == agent.provider.defaultModel) provider.defaultModel else agent.model,
                        )
                    })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Provider.entries.drop(3).forEach { provider ->
                    PillButton(provider.label, agent.provider == provider, {
                        agent = agent.copy(
                            provider = provider,
                            model = if (agent.model == agent.provider.defaultModel) provider.defaultModel else agent.model,
                        )
                    })
                }
            }
            OutlinedTextField(
                value = agent.model,
                onValueChange = { agent = agent.copy(model = it) },
                label = { Text("model", color = CoderDim) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            if (agent.provider == Provider.LOCAL) {
                OutlinedTextField(
                    value = agent.baseUrl,
                    onValueChange = { agent = agent.copy(baseUrl = it) },
                    label = { Text("endpoint", color = CoderDim) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
            if (agent.kind == AgentKind.CUSTOM) {
                OutlinedTextField(
                    value = agent.extraArgs,
                    onValueChange = { agent = agent.copy(extraArgs = it) },
                    label = { Text("command", color = CoderDim) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            } else if (agent.kind != AgentKind.PI) {
                // claude, codex and hermes take extra flags on the same line.
                OutlinedTextField(
                    value = agent.extraArgs,
                    onValueChange = { agent = agent.copy(extraArgs = it) },
                    label = { Text("extra flags (optional)", color = CoderDim) },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                )
            }
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("${agent.provider.label} API key", color = CoderDim) },
                singleLine = true,
                textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton("save agent", true, {
                    controller.setAgent(agent)
                    if (apiKey.isNotBlank()) controller.setApiKey(apiKey)
                    apiKey = ""
                    controller.toast("Coder settings saved")
                })
                TextButton(onClick = onSetupHelp) { Text("Termux setup", color = CoderDim, fontSize = 11.sp, fontFamily = Mono) }
                TextButton(onClick = onHelpIndex) { Text("help", color = CoderDim, fontSize = 11.sp, fontFamily = Mono) }
            }
            Text(
                "The key lives in this app's private settings and is exported to Termux for one run.",
                color = CoderDim,
                fontSize = 9.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Hairline(Modifier.padding(vertical = 10.dp))
            LogsSection(
                logging = logging,
                sizeBytes = remember(logsVersion) { AppLog.size(context) },
                adbPath = AppLog.dir(context).absolutePath.replace("/storage/emulated/0/", "/sdcard/"),
                onLogging = { on -> AppLog.setEnabled(context, on); logging = on },
                onView = { showLogs = true },
                onCopy = {
                    copyToClipboard(context, AppLog.read(context))
                    controller.toast("Logs copied")
                },
                onDelete = {
                    AppLog.clear(context)
                    logsVersion++
                    controller.toast("Logs deleted")
                },
            )
            Spacer(Modifier.height(40.dp))
        }
    }
}

// ---------------------------------------------------------------- help

/** One explainable element: what it does, its effect, its current state. */
private data class HelpEntry(
    val key: String,
    val title: String,
    val what: String,
    val effect: String,
    val current: (CoderController.UiState) -> String,
)

private fun helpIndex(state: CoderController.UiState): List<HelpEntry> {
    val agent = state.agent
    val slug = state.busy ?: state.focused
    val project = state.projects.firstOrNull { it.slug == slug }
    return listOf(
        HelpEntry("idea", "Idea mode", "Turn a spoken description into a project the agent builds.", "\"Create & vibe\" starts a session; \"Create only\" writes the project without running.", { "draft: ${it.draft.ifBlank { "empty" }}" }),
        HelpEntry("repo", "Repo mode", "Work in one of your GitHub repos.", "Lists commits, CI runs and releases; tapping one opens its detail.", { "${it.watched.size} watched repo${if (it.watched.size == 1) "" else "s"}" }),
        HelpEntry("observe", "Observe mode", "Say what is wrong about a running app.", "Screenshots ride along to the agent as notes.", { if (it.observing) "observing" else "idle" }),
        HelpEntry("status", "Status strip", "The single source of truth: phase, tool call with arguments, elapsed, tokens.", "Tap to open the feed; failures show the verbatim message and a \"next:\" line.", { if (it.busy != null) "running ${it.busy}" else "idle" }),
        HelpEntry("steering", "Steering row", "An utterance queued mid-run.", "Swipe right to send now, left to dismiss; otherwise it lands after the turn.", { "${it.steering.size} queued" }),
        HelpEntry("engine", "Engine line", "provider+model, session id, and which build path is active.", "The agent runs in tmux session vpc-<slug>; attach to watch.", { "${agent.provider.label}/${agent.model} · ${project?.lastBuild?.kind?.label ?: "local Mac"}" }),
        HelpEntry("tmux", "tmux attach", "\"tmux attach -t vpc-<slug>\" opens the live agent session in Termux.", "Copies the attach line to the clipboard; paste it in Termux (Launch Termux sits under the repo tab).", { if (slug != null) "vpc-$slug" else "no session" }),
        HelpEntry("doctor", "Doctor", "Checks the Termux ladder: installed → bootstrapped → external apps → toolchain → pi.", "Each failed step offers a fix; steps the app can't fix point at Termux.", { "run it from the engine line" }),
        HelpEntry("project", "Project card", "One app being vibed.", "The chip shows its state and only the actions that state allows.", { "${it.projects.size} project${if (it.projects.size == 1) "" else "s"}" }),
        HelpEntry("settings", "Settings", "Workspace, GitHub token, agent, watched repos and capabilities.", "Every onboarding row is reachable here.", { "gear icon" }),
        HelpEntry("prompts", "Prompt library", "Pinned notes reused as prompts or project direction.", "Tag them, then use as an idea or import to direction.", { "bookmark icon" }),
    )
}

@Composable
private fun HelpOverlay(state: CoderController.UiState, onEntry: (HelpEntry) -> Unit, onDone: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = CoderInk.copy(alpha = 0.96f)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("explain mode")
                Spacer(Modifier.weight(1f))
                PillButton("done", selected = true, onClick = onDone)
            }
            Text("Tap an element to see what it does, its effect, and its current state.", color = CoderDim, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp, bottom = 10.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                items(helpIndex(state), key = { it.key }) { entry ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = CoderPanel,
                        border = androidx.compose.foundation.BorderStroke(1.dp, CoderLine),
                        onClick = { onEntry(entry) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(entry.title, color = CoderText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                Text(entry.what, color = CoderDim, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.width(8.dp))
                            Text(entry.current(state), color = CoderPurple.copy(alpha = 0.9f), fontSize = 10.sp, fontFamily = Mono, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpCard(entry: HelpEntry, state: CoderController.UiState, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CoderPanel,
        title = { Text(entry.title, color = CoderText, fontSize = 16.sp) },
        text = {
            Column {
                Text(entry.what, color = CoderText, fontSize = 12.sp)
                Spacer(Modifier.height(6.dp))
                Text(entry.effect, color = CoderDim, fontSize = 11.sp)
                Spacer(Modifier.height(8.dp))
                MonoLine("now: ${entry.current(state)}", size = 10, color = CoderPurple)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done", color = CoderPurple) } },
    )
}

@Composable
private fun HelpIndexSheet(state: CoderController.UiState, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            SectionLabel("help index")
            Text("long-press '?' for this anywhere in the coder", color = CoderDim, fontSize = 10.sp, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(8.dp))
            helpIndex(state).forEach { entry ->
                Text(entry.title, color = CoderText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(entry.what, color = CoderDim, fontSize = 11.sp, modifier = Modifier.padding(top = 2.dp))
                Text(entry.effect, color = CoderDim, fontSize = 10.sp, modifier = Modifier.padding(bottom = 2.dp))
                MonoLine(entry.current(state), size = 9, color = CoderPurple.copy(alpha = 0.85f))
                Hairline(Modifier.padding(vertical = 8.dp))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---------------------------------------------------------------- doctor

@Composable
private fun DoctorPanel(controller: CoderController, state: CoderController.UiState, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("termux doctor")
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { controller.runDoctor() }) { Text("re-check", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono) }
            }
            Spacer(Modifier.height(8.dp))
            state.doctor?.note?.let { Text(it, color = CoderAmber, fontSize = 10.sp, fontFamily = Mono) }
            val report = state.doctor
            when {
                report == null && state.doctorBusy -> Working("checking…")
                report != null -> report.steps.forEach { step ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(statusGlyph(step.status), color = statusColor(step.status), fontSize = 13.sp, fontFamily = Mono, modifier = Modifier.width(18.dp))
                        Column(Modifier.weight(1f)) {
                            Text(step.title, color = CoderText, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(step.detail, color = CoderDim, fontSize = 11.sp, fontFamily = Mono, maxLines = 3)
                            if (step.status != DoctorStatus.OK && step.fix != null) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        step.fix,
                                        color = CoderPurple.copy(alpha = 0.9f),
                                        fontSize = 10.sp,
                                        fontFamily = Mono,
                                        maxLines = 3,
                                        modifier = Modifier.weight(1f).padding(top = 2.dp),
                                    )
                                    if (step.command != null) {
                                        TextButton(onClick = { controller.copyExplicit(step.command) }) {
                                            Text("copy", color = CoderPurple, fontSize = 10.sp, fontFamily = Mono)
                                        }
                                    }
                                }
                            }
                        }
                        if (step.fixKind != FixKind.NONE && step.status != DoctorStatus.OK) {
                            Spacer(Modifier.width(8.dp))
                            PillButton(
                                text = when (step.fixKind) {
                                    FixKind.SELF_FIX -> "fix"
                                    FixKind.OPEN_TERMUX -> "open Termux"
                                    FixKind.OPEN_FDROID -> "F-Droid"
                                    FixKind.REQUEST_PERMISSION -> "grant"
                                    FixKind.NONE -> ""
                                },
                                selected = true,
                                enabled = !state.doctorBusy,
                                onClick = { controller.applyDoctorFix(step.id) },
                            )
                        }
                    }
                    Hairline()
                }
            }
            if (state.doctorBusy && state.doctor != null) {
                Spacer(Modifier.height(6.dp))
                Working(if (state.doctorFixLog != null) "installing…" else "checking…")
                state.doctorFixLog?.let {
                    Text(it, color = CoderDim, fontSize = 9.sp, fontFamily = Mono, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

private fun statusGlyph(s: DoctorStatus) = when (s) {
    DoctorStatus.OK -> "✓"
    DoctorStatus.FAIL -> "✗"
    DoctorStatus.UNKNOWN -> "?"
    DoctorStatus.CHECKING -> "…"
}

private fun statusColor(s: DoctorStatus) = when (s) {
    DoctorStatus.OK -> CoderGreen
    DoctorStatus.FAIL -> CoderRed
    DoctorStatus.UNKNOWN -> CoderDim
    DoctorStatus.CHECKING -> CoderPurple
}

@Composable
private fun CapabilityToggle(title: String, detail: String, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = CoderText, fontSize = 12.sp)
            MonoLine(detail, size = 9, maxLines = 1)
        }
        Switch(checked = checked, onCheckedChange = onToggle, modifier = Modifier.height(24.dp))
    }
}

// ---------------------------------------------------------------- feed

/** Build/install-related tool calls are the rows that link to the artifact. */
private fun isBuildInstall(title: String): Boolean =
    listOf("gradlew", "assemble", "install", "build", "pm install").any { title.contains(it, ignoreCase = true) }

@Composable
private fun FeedList(
    state: CoderController.UiState,
    slug: String,
    onOpenRunUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf<Int?>(null) }
    val project = state.projects.firstOrNull { it.slug == slug }
    LazyColumn(modifier, contentPadding = PaddingValues(vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        itemsIndexed(state.events, key = { i, _ -> i }) { i, event ->
            EventFeedRow(
                event = event,
                expanded = expanded == i,
                artifact = if (isBuildInstall(event.title)) project else null,
                signer = state.signer,
                onClick = { expanded = if (expanded == i) null else i },
                onOpenRunUrl = onOpenRunUrl,
            )
        }
    }
}

@Composable
private fun EventFeedRow(
    event: AgentEvent,
    expanded: Boolean,
    artifact: CoderProject?,
    signer: String?,
    onClick: () -> Unit,
    onOpenRunUrl: (String) -> Unit,
) {
    val (label, color) = when (event.kind) {
        AgentEvent.Kind.TOOL -> "tool" to CoderPurple
        AgentEvent.Kind.TEXT -> "text" to CoderText
        AgentEvent.Kind.THINKING -> "think" to CoderPurple.copy(alpha = 0.7f)
        AgentEvent.Kind.RESULT -> "result" to CoderGreen
        AgentEvent.Kind.ERROR -> "error" to CoderRed
        AgentEvent.Kind.STATUS -> "status" to CoderDim
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = CoderInk,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (event.kind == AgentEvent.Kind.ERROR) CoderRed.copy(alpha = 0.4f) else CoderLine),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(label, color = color, fontSize = 9.sp, fontFamily = Mono, modifier = Modifier.width(44.dp).padding(top = 1.dp))
                Text(event.title, color = if (event.kind == AgentEvent.Kind.ERROR) CoderRed else CoderText, fontSize = 11.sp, fontFamily = Mono, maxLines = if (expanded) 8 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            }
            if (expanded) {
                event.detail?.takeIf { it.isNotBlank() && it != event.title }?.let {
                    Text(it, color = CoderDim, fontSize = 10.sp, fontFamily = Mono, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
                if (event.kind == AgentEvent.Kind.ERROR) {
                    Text("next: retry once, then ask you", color = CoderAmber, fontSize = 10.sp, fontFamily = Mono, modifier = Modifier.padding(top = 4.dp))
                }
                if (artifact != null) {
                    Hairline(Modifier.padding(vertical = 6.dp))
                    SectionLabel("artifact")
                    MonoLine("versionCode ${artifact.versionCode}", size = 10, modifier = Modifier.padding(top = 2.dp))
                    if (signer != null) MonoLine("signer sha256:$signer", size = 10)
                    artifact.lastCommit?.let { MonoLine("commit $it", size = 10) }
                    artifact.lastBuild?.runUrl?.let { url ->
                        Text("run $url", color = CoderPurple, fontSize = 10.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp).clickable { onOpenRunUrl(url) })
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- logs

/**
 * Where the app's own log is, how big it is, and what can be done with it:
 * read it here, copy it into a bug report, or clear it. The path is printed
 * with the adb command, because reading it from a computer is the point.
 */
@Composable
private fun LogsSection(
    logging: Boolean,
    sizeBytes: Long,
    adbPath: String,
    onLogging: (Boolean) -> Unit,
    onView: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    SectionLabel("diagnostics · logs")
    MonoLine("agent stream, prompts, failures, crashes — everything needed to fix what happened, kept on disk", size = 9, maxLines = 2)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            MonoLine(
                if (logging) "saving" else "off — nothing new is written",
                size = 10,
                color = if (logging) CoderGreen else CoderDim,
            )
            MonoLine("${formatBytes(sizeBytes)} · $adbPath", size = 9, maxLines = 3)
        }
        Switch(
            checked = logging,
            onCheckedChange = onLogging,
            modifier = Modifier.height(24.dp),
        )
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        PillButton("view", selected = false, onClick = onView)
        PillButton("copy", selected = false, onClick = onCopy)
        PillButton("delete", selected = false, onClick = onDelete)
    }
    MonoLine("adb shell cat $adbPath/voicepad.log", size = 9, maxLines = 2)
}

/** The log itself, read-only, newest at the bottom. */
@Composable
private fun LogViewerDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val text = remember { AppLog.read(context, 120_000) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CoderPanel,
        title = { Text("log · newest last", color = CoderText, fontSize = 15.sp) },
        text = {
            SelectionContainer {
                Text(
                    text.ifBlank { "(empty)" },
                    fontFamily = Mono,
                    fontSize = 10.sp,
                    lineHeight = 13.sp,
                    color = CoderDim,
                    modifier = Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { copyToClipboard(context, text); onDismiss() }) { Text("Copy", color = CoderPurple) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close", color = CoderDim) } },
    )
}

/** "0 B", "41 KB", "2 MB" — enough precision to see it growing or cleared. */
private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576 -> "${bytes / 1_048_576} MB"
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
