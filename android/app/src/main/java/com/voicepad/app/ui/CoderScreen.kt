@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Article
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
import com.voicepad.app.RecordingController
import com.voicepad.app.coder.AgentEventsList
import com.voicepad.app.coder.AgentKind
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.Provider
import com.voicepad.app.coder.CoderController.Mode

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
    val snackbar = remember { SnackbarHostState() }

    val recording = speechState?.isRecording == true
    val liveText = speechState?.liveText.orEmpty()
    // Fold / split-screen: panes stack on narrow windows, sit side by side when wide.
    val compact = currentWidthIsCompact()

    LaunchedEffect(Unit) { controller.refresh() }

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

    // The Observe toggle owns the microphone while it is on.
    LaunchedEffect(state.observing, speechState?.isRecording) {
        val s = speech ?: return@LaunchedEffect
        if (state.observing && speechState?.isRecording != true) s.start()
        if (!state.observing && state.mode == Mode.OBSERVE && speechState?.isRecording == true) s.stop()
    }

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
                                else speech?.start() ?: controller.say("Microphone isn't available here.")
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
                                else speech?.start() ?: controller.say("Microphone isn't available here.")
                            },
                        )
                    }
                }
                SteeringStrip(controller, state)
                AgentStatusStrip(
                    state = state,
                    onHalt = { state.busy?.let(controller::halt) ?: state.focused?.let(controller::halt) ?: controller.say("Nothing is running.") },
                    onAttach = { line -> controller.toast(line) },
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
    }

    logSlug?.let { slug ->
        AgentLogSheet(
            state = state,
            slug = slug,
            onRefresh = { controller.refreshLog(slug) },
            onClear = { controller.clearLog(slug) },
            onGlasses = onShowOnGlasses,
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

    if (showSettings) CoderSettingsSheet(controller, state, activity, onDismiss = { showSettings = false }) { showSettings = false; showSetupHelp = true }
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
) {
    Surface(color = CoderInk) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Close, "Close the coder", tint = CoderDim, modifier = Modifier.size(18.dp))
            }
            Text("Coder", color = CoderText, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(14.dp))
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
            IconButton(onClick = onOpenNotes, modifier = Modifier.size(34.dp)) {
                Icon(Icons.AutoMirrored.Filled.Article, "Transcription / notes", tint = CoderDim, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onPrompts, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Bookmark, "Prompt library", tint = CoderDim, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onGlasses, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Visibility, "Show the log on the glasses", tint = CoderDim, modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onSettings, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Settings, "Coder settings", tint = CoderDim, modifier = Modifier.size(18.dp))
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
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel) {
        Column(Modifier.fillMaxWidth().height(420.dp).padding(horizontal = 16.dp)) {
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
                Box(Modifier.weight(1f)) { AgentEventsList(state.events) }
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
                MonoLine("Termux: ${if (state.termuxInstalled) "installed" else "not installed"}", size = 11, color = if (state.termuxInstalled) CoderGreen else CoderAmber)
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
    onSetupHelp: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) controller.pickWorkspace(uri)
    }
    var token by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var agent by remember { mutableStateOf(state.agent) }
    // The allow-list rows need the account's repos in hand.
    LaunchedEffect(Unit) { controller.refreshRepos() }

    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel) {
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

            SectionLabel("agent")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AgentKind.entries.forEach { kind ->
                    PillButton(kind.label, agent.kind == kind, { agent = agent.copy(kind = kind) })
                }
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
            }
            Text(
                "The key lives in this app's private settings and is exported to Termux for one run.",
                color = CoderDim,
                fontSize = 9.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(40.dp))
        }
    }
}
