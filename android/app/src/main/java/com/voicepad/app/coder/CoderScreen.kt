package com.voicepad.app.coder

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The coder: list of apps being vibed, each with its idea, its repo and the
 * two ways to build it. A plain "vibe code an app" front end for the agent
 * running in Termux.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoderScreen(
    controller: CoderController,
    latestNote: String?,
    onBack: () -> Unit,
    onShowOnGlasses: (String) -> Unit = {},
) {
    val state by controller.state.collectAsStateWithLifecycle()
    var showSettings by remember { mutableStateOf(false) }
    var showSetupHelp by remember { mutableStateOf(false) }
    var newIdea by remember { mutableStateOf<String?>(null) }
    var logProject by remember { mutableStateOf<String?>(null) }
    var attachFor by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) { controller.refresh() }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("VoicePad Coder") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to notes") }
                },
                actions = {
                    IconButton(onClick = { showSetupHelp = true }) { Icon(Icons.Default.Terminal, "Termux setup") }
                    IconButton(onClick = { showSettings = true }) { Icon(Icons.Default.Settings, "Coder settings") }
                },
                colors = TopAppBarDefaults.topAppBarColors(),
            )
        },
        floatingActionButton = {
            Button(onClick = { newIdea = "" }) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("New app")
            }
        },
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (state.workspacePath == null) {
                item { WorkspaceCard(controller) }
            }
            if (!state.termuxInstalled) {
                item { MissingTermuxCard(controller) { showSetupHelp = true } }
            }
            items(state.projects, key = { it.slug }) { project ->
                ProjectCard(
                    project = project,
                    state = state,
                    onVibe = { controller.vibe(project.slug) },
                    onBuildCi = { controller.buildInCi(project.slug) },
                    onBuildLocal = { controller.buildLocally(project.slug) },
                    onInstall = { controller.install(project.slug) },
                    onLog = { logProject = project.slug; controller.refreshLog(project.slug) },
                    onAttach = { attachFor = project.slug },
                    onOpenRepo = { controller.openRunUrl(project.slug) },
                    onReset = { controller.resetTemplate(project.slug) },
                    onDelete = { controller.deleteProject(project.slug) },
                )
            }
            if (state.projects.isEmpty() && state.workspacePath != null) {
                item {
                    Text(
                        "Nothing yet. Tap New app and describe what you want — the agent writes it, GitHub (or your Mac) builds it, and it installs here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(8.dp),
                    )
                }
            }
            item { Spacer(Modifier.height(72.dp)) }
        }
    }

        // While the agent works: a purple edge, and one line that says what it
        // is trying to do, with Halt and "show me more" a tap away.
        state.busy?.let { slug ->
            AgentHalo(active = true)
            AgentOverlayPanel(
                state = state,
                onHalt = { controller.halt(slug) },
                onExpand = { logProject = slug; controller.refreshLog(slug) },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 24.dp),
            )
        }
    }

    newIdea?.let { initial ->
        NewProjectDialog(
            controller = controller,
            initial = initial,
            latestNote = latestNote,
            onDismiss = { newIdea = null },
            onCreate = { idea -> newIdea = null; controller.newProject(idea) },
        )
    }

    logProject?.let { slug ->
        LogSheet(
            state = state,
            slug = slug,
            onRefresh = { controller.refreshLog(slug) },
            onClear = { controller.clearLog(slug) },
            onGlasses = { onShowOnGlasses(it) },
            onDismiss = { logProject = null },
        )
    }

    attachFor?.let { slug ->
        AttachRepoDialog(
            suggested = controller.state.value.projects.firstOrNull { it.slug == slug }?.repo.orEmpty(),
            onDismiss = { attachFor = null },
            onConfirm = { full -> attachFor = null; controller.attachRepo(slug, full) },
        )
    }

    if (showSettings) {
        CoderSettingsSheet(controller, state, onDismiss = { showSettings = false })
    }
    if (showSetupHelp) {
        TermuxHelpDialog(controller, state, onDismiss = { showSetupHelp = false })
    }

    state.message?.let { message ->
        AlertDialog(
            onDismissRequest = { controller.dismissMessage() },
            confirmButton = { TextButton(onClick = { controller.dismissMessage() }) { Text("OK") } },
            text = { Text(message) },
        )
    }
}

@Composable
private fun ProjectCard(
    project: CoderProject,
    state: CoderController.UiState,
    onVibe: () -> Unit,
    onBuildCi: () -> Unit,
    onBuildLocal: () -> Unit,
    onInstall: () -> Unit,
    onLog: () -> Unit,
    onAttach: () -> Unit,
    onOpenRepo: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
) {
    val busy = state.busy == project.slug
    var menu by remember { mutableStateOf(false) }
    var buildMenu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Code, null, Modifier.size(18.dp), tint = colors.primary)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(project.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        project.appId,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (project.repo == null) "Use a repo…" else "Change repo…") },
                            leadingIcon = { Icon(Icons.Default.Folder, null) },
                            onClick = { menu = false; onAttach() },
                        )
                        DropdownMenuItem(
                            text = { Text("Open on GitHub") },
                            leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                            enabled = project.repo != null,
                            onClick = { menu = false; onOpenRepo() },
                        )
                        DropdownMenuItem(
                            text = { Text("Restore template") },
                            leadingIcon = { Icon(Icons.Default.Refresh, null) },
                            onClick = { menu = false; onReset() },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = colors.error) },
                            leadingIcon = { Icon(Icons.Default.Delete, null, tint = colors.error) },
                            onClick = { menu = false; onDelete() },
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                project.idea,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (busy) {
                    WorkingDot()
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    if (busy) state.activity.ifBlank { project.status } else project.status,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (project.repo != null || project.lastBuild != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    listOfNotNull(
                        project.repo,
                        project.lastBuild?.let { build -> "${build.kind.label}: ${build.state.name.lowercase()}" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onVibe, enabled = !busy && state.workspacePath != null) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Vibe")
                }
                FilledTonalButton(onClick = { buildMenu = true }, enabled = !busy && state.workspacePath != null) {
                    Icon(Icons.Default.Build, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Build")
                }
                Box {
                    DropdownMenu(expanded = buildMenu, onDismissRequest = { buildMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Build on GitHub Actions") },
                            leadingIcon = { Icon(Icons.Default.Build, null) },
                            enabled = state.hasToken,
                            onClick = { buildMenu = false; onBuildCi() },
                        )
                        DropdownMenuItem(
                            text = { Text("Build on this Mac") },
                            leadingIcon = { Icon(Icons.Default.Terminal, null) },
                            onClick = { buildMenu = false; onBuildLocal() },
                        )
                    }
                }
                if (state.readyToInstall == project.slug || ApkInstaller.installed(LocalContext.current, project.appId)) {
                    IconButton(onClick = onInstall) { Icon(Icons.Default.Download, "Install") }
                }
                IconButton(onClick = onLog) { Icon(Icons.Default.Terminal, "Log") }
            }
        }
    }
}

@Composable
private fun WorkspaceCard(controller: CoderController) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) controller.pickWorkspace(uri)
    }
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.errorContainer) {
        Column(Modifier.padding(14.dp)) {
            Text("Choose a project folder", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Projects live in a folder Termux can read: Documents/VoicePadCoder on this phone. The app and the agent both work in it.",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = { picker.launch(null) }) { Text("Pick folder") }
        }
    }
}

@Composable
private fun MissingTermuxCard(controller: CoderController, onHelp: () -> Unit) {
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
        Column(Modifier.padding(14.dp)) {
            Text("Termux is where the agent runs", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(4.dp))
            Text(
                "Install Termux from F-Droid, then run `pkg install nodejs git` and `npm i -g @earendil-works/pi-coding-agent` inside it.",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onHelp) { Text("Setup help") }
        }
    }
}

@Composable
private fun NewProjectDialog(
    controller: CoderController,
    initial: String,
    latestNote: String?,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
) {
    var idea by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("What should it do?") },
        text = {
            Column {
                OutlinedTextField(
                    value = idea,
                    onValueChange = { idea = it },
                    modifier = Modifier.fillMaxWidth().height(160.dp),
                    placeholder = { Text("A shopping list where I add items by speaking, grouped by shop…") },
                )
                if (!latestNote.isNullOrBlank()) {
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = { idea = latestNote }) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Use my last transcript")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCreate(idea) }, enabled = idea.isNotBlank()) { Text("Create") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LogSheet(
    state: CoderController.UiState,
    slug: String,
    onRefresh: () -> Unit,
    onClear: () -> Unit,
    onGlasses: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Agent log · $slug", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh) { Icon(Icons.Default.Refresh, "Refresh") }
                IconButton(onClick = { onGlasses(state.log) }) { Icon(Icons.Default.Visibility, "Show on glasses") }
                TextButton(onClick = onClear) { Text("Clear") }
            }
            Spacer(Modifier.height(8.dp))
            if (state.events.isNotEmpty()) {
                Box(Modifier.fillMaxWidth().height(360.dp)) { AgentEventsList(state.events) }
                Spacer(Modifier.height(8.dp))
                Text("Raw log", style = MaterialTheme.typography.labelMedium)
                Text(
                    state.log.takeLast(4000).ifBlank { "(empty)" },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    state.log.ifBlank { "Nothing yet. Tap Vibe to run the agent." },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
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
        title = { Text("Work in a repo") },
        text = {
            Column {
                Text("owner/name of a private repo. Its code replaces the project here, and builds run there.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("owner/name") }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(name) }, enabled = name.isNotBlank()) { Text("Use repo") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TermuxHelpDialog(controller: CoderController, state: CoderController.UiState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Running the agent on-device") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Termux: ${if (state.termuxInstalled) "installed" else "not installed"}", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(8.dp))
                Text(
                    "1. Termux is installed from F-Droid (not Play).\n" +
                        "2. Allow VoicePad Coder to send it commands: the line below does it.\n" +
                        "3. In Termux: pkg install nodejs git && npm i -g @earendil-works/pi-coding-agent\n" +
                        "4. Set the API key in Coder settings, then tap Vibe.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(12.dp))
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(8.dp)) {
                    Text(
                        controller.termuxSetupCommand(),
                        Modifier.padding(10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Termux setup", controller.termuxSetupCommand()))
                }) { Text("Copy the command") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CoderSettingsSheet(controller: CoderController, state: CoderController.UiState, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) controller.pickWorkspace(uri)
    }
    var token by remember { mutableStateOf("") }
    var apiKey by remember { mutableStateOf("") }
    var agent by remember { mutableStateOf(state.agent) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        ) {
            Text("Coder settings", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(12.dp))

            Text("Project folder", style = MaterialTheme.typography.labelLarge)
            Text(
                state.workspacePath ?: "Not chosen yet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(onClick = { picker.launch(null) }) { Text("Choose folder") }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Text("GitHub", style = MaterialTheme.typography.labelLarge)
            Text(
                "Token with repo + workflow. Used to create private repos, push, run builds and fetch the APK.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text(if (state.hasToken) "Replace token" else "Token") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            TextButton(onClick = { controller.setToken(token); token = "" }) { Text("Save token") }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))

            Text("Agent", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AgentKind.entries.forEach { kind ->
                    FilterChip(
                        selected = agent.kind == kind,
                        onClick = { agent = agent.copy(kind = kind) },
                        label = { Text(kind.label) },
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text("Provider", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Provider.entries.chunked(2).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { provider ->
                            FilterChip(
                                selected = agent.provider == provider,
                                onClick = {
                                    agent = agent.copy(
                                        provider = provider,
                                        model = if (agent.model == agent.provider.defaultModel) provider.defaultModel else agent.model,
                                    )
                                },
                                label = { Text(provider.label) },
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = agent.model,
                onValueChange = { agent = agent.copy(model = it) },
                label = { Text("Model") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            if (agent.provider == Provider.LOCAL) {
                OutlinedTextField(
                    value = agent.baseUrl,
                    onValueChange = { agent = agent.copy(baseUrl = it) },
                    label = { Text("Endpoint (http://192.168.1.10:1234/v1)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            if (agent.kind == AgentKind.CUSTOM) {
                OutlinedTextField(
                    value = agent.extraArgs,
                    onValueChange = { agent = agent.copy(extraArgs = it) },
                    label = { Text("Command (the prompt is appended)") },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("${agent.provider.label} API key") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Text(
                "Stored in this app's private settings, exported to Termux only for the length of one run.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    controller.setAgent(agent)
                    if (apiKey.isNotBlank()) controller.setApiKey(apiKey)
                    apiKey = ""
                    controller.toast("Coder settings saved")
                }) { Text("Save") }
                if (state.hasToken) TextButton(onClick = { controller.setToken("") }) { Text("Forget GitHub token") }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text("Termux", style = MaterialTheme.typography.labelLarge)
            Text(
                if (state.termuxInstalled) "Installed. If Vibe does nothing, allow external apps (see the terminal icon)."
                else "Not installed. Install it from F-Droid to run the agent on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(48.dp))
        }
    }
}

/** Small status pill used by the cards. */
@Composable
private fun Pill(text: String, color: Color) {
    Surface(color = color.copy(alpha = 0.15f), shape = RoundedCornerShape(6.dp)) {
        Text(
            text,
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
    }
}
