@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.CoderProject
import com.voicepad.app.coder.GitHubApi
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Screen-level actions the mode panels don't own (the log sheet and the repo dialog live there). */
internal class ProjectActions(
    val onLog: (String) -> Unit,
    val onAttachRepo: (String) -> Unit,
    val onDirection: (String) -> Unit,
    val onImportDirection: (String) -> Unit,
)

// ---------------------------------------------------------------- idea mode

/**
 * Idea: the live transcript, the mic, one primary button, and — when the
 * on-device model wrote a brief — a collapsed preview the user can throw away
 * with one tap. Projects line the right-hand column.
 */
@Composable
internal fun IdeaMode(
    controller: CoderController,
    state: CoderController.UiState,
    recording: Boolean,
    liveText: String,
    onMic: () -> Unit,
    actions: ProjectActions,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (compact) {
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            IdeaComposer(controller, state, recording, liveText, onMic, compact = true, modifier = Modifier.fillMaxWidth())
            DirectionCard(
                state = state,
                onEdit = { slug -> actions.onDirection(slug) },
                onImport = { slug -> actions.onImportDirection(slug) },
                modifier = Modifier.fillMaxWidth(),
            )
            WatchedReposCard(controller, state)
            ProjectsColumn(controller, state, actions, Modifier.fillMaxWidth(), compact = true)
        }
    } else {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IdeaComposer(controller, state, recording, liveText, onMic, compact = false, modifier = Modifier.weight(1.15f).fillMaxHeight())
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                DirectionCard(
                    state = state,
                    onEdit = { slug -> actions.onDirection(slug) },
                    onImport = { slug -> actions.onImportDirection(slug) },
                    modifier = Modifier.fillMaxWidth(),
                )
                WatchedReposCard(controller, state)
                ProjectsColumn(controller, state, actions, Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun IdeaComposer(
    controller: CoderController,
    state: CoderController.UiState,
    recording: Boolean,
    liveText: String,
    onMic: () -> Unit,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    PanelCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("what should it do?")
            Spacer(Modifier.weight(1f))
            SharpenToggle(controller, state)
        }
        Spacer(Modifier.height(8.dp))
        IdeaField(
            value = state.draft,
            onChange = controller::setDraft,
            recording = recording,
            liveText = liveText,
            modifier = if (compact) Modifier.fillMaxWidth().heightIn(min = 128.dp) else Modifier.weight(1f).fillMaxWidth(),
        )
        if (recording && liveText.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                liveText,
                color = CoderPurple.copy(alpha = 0.9f),
                fontSize = 12.sp,
                fontStyle = FontStyle.Italic,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (state.sharpening) {
            Spacer(Modifier.height(8.dp))
            Working("sharpening…")
        }
        state.sharpened?.let { spec ->
            if (spec.usedModel && !state.escaped) {
                Spacer(Modifier.height(8.dp))
                BriefPreview(spec.text, spec.modelName, onUseMyWords = controller::useMyWords)
            } else if (state.sharpenIdeas && !spec.usedModel) {
                Spacer(Modifier.height(6.dp))
                Text("model didn't help — your words go as spoken", color = CoderDim, fontSize = 10.sp)
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MicOrb(recording = recording, onClick = onMic)
            PillButton(
                text = "Create & vibe",
                selected = true,
                onClick = { controller.createAndVibe() },
                enabled = state.draft.isNotBlank() && state.workspacePath != null,
            )
            TextButton(
                onClick = { controller.createFromDraft() },
                enabled = state.draft.isNotBlank() && state.workspacePath != null,
            ) {
                Text("Create only", color = CoderDim, fontSize = 12.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(
                if (state.workspacePath == null) "pick a folder in settings" else state.workspacePath?.substringAfterLast('/').orEmpty(),
                color = CoderDim,
                fontSize = 10.sp,
                fontFamily = Mono,
            )
        }
        if (!state.hasToken) {
            Spacer(Modifier.height(4.dp))
            MonoLine("GitHub token missing · needs repo + workflow (read/write) scopes", size = 9, color = CoderAmber)
        }
        if (!state.termuxInstalled) {
            Spacer(Modifier.height(4.dp))
            MonoLine("Termux not installed (needed for the on-device agent)", size = 9, color = CoderAmber)
        }
    }
}

@Composable
private fun SharpenToggle(controller: CoderController, state: CoderController.UiState) {
    val enabled = state.modelReady
    Column(horizontalAlignment = Alignment.End) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MonoLine("sharpen", size = 10, color = if (enabled) CoderDim else CoderDim.copy(alpha = 0.45f))
            Switch(
                // With no model there is nothing to switch on: show it off, not
                // on-but-greyed, which reads as a broken control.
                checked = enabled && state.sharpenIdeas,
                onCheckedChange = { if (enabled) controller.setSharpenIdeas(it) },
                enabled = enabled,
                modifier = Modifier.height(20.dp),
            )
        }
        if (!enabled) {
            Text(
                "drop a GGUF in files/llm, or words are sent as-is",
                color = CoderDim.copy(alpha = 0.45f),
                fontSize = 8.sp,
                fontFamily = Mono,
            )
        }
    }
}

/** The transcript field: plain text, a caret-like border when empty, no chrome. */
@Composable
private fun IdeaField(
    value: String,
    onChange: (String) -> Unit,
    recording: Boolean,
    liveText: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = CoderInk,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (recording) CoderPurple.copy(alpha = 0.5f) else CoderLine),
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 128.dp).padding(12.dp)) {
            if (value.isBlank()) {
                Text(
                    "say what you want to build…",
                    color = CoderDim.copy(alpha = 0.7f),
                    fontSize = 13.sp,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                textStyle = TextStyle(color = CoderText, fontSize = 14.sp, lineHeight = 19.sp),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(CoderPurple),
                modifier = Modifier.fillMaxWidth(),
            )
            if (recording && liveText.isBlank()) {
                Text("listening…", color = CoderPurple.copy(alpha = 0.7f), fontSize = 12.sp, modifier = Modifier.align(Alignment.BottomStart))
            }
        }
    }
}

/** The brief, collapsed to one line until asked for, with the escape hatch. */
@Composable
private fun BriefPreview(text: String, modelName: String?, onUseMyWords: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = CoderInk,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CoderPurple.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp)) {
            CollapseHeader(
                title = "brief",
                subtitle = modelName,
                expanded = expanded,
                onToggle = { expanded = !expanded },
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text,
                color = CoderText.copy(alpha = 0.9f),
                fontSize = 11.sp,
                fontFamily = Mono,
                maxLines = if (expanded) 14 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            TextButton(onClick = onUseMyWords, contentPadding = PaddingValues(0.dp)) {
                Text("model didn't help, use my words", color = CoderDim, fontSize = 11.sp)
            }
        }
    }
}

// ---------------------------------------------------------------- repo mode

@Composable
internal fun RepoMode(
    controller: CoderController,
    state: CoderController.UiState,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.selectedRepo != null) {
                RepoDetailView(controller, state, compact)
            } else {
                RepoPicker(controller, state, compact)
            }
        }
        LaunchTermuxBar(controller, state)
    }
}

/**
 * Pinned under the repo tab: one tap to Termux, where the agent's tmux session
 * lives. Pairs with "tmux attach", which copies the attach line to paste there.
 */
@Composable
private fun LaunchTermuxBar(controller: CoderController, state: CoderController.UiState) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = controller::openTermux) {
            Icon(Icons.Default.Terminal, null, tint = CoderPurple, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                if (state.termuxInstalled) "Launch Termux" else "Get Termux",
                color = CoderPurple,
                fontSize = 12.sp,
            )
        }
    }
}

/** Pick a repo (watched first), or type owner/name. */
@Composable
private fun RepoPicker(controller: CoderController, state: CoderController.UiState, compact: Boolean, modifier: Modifier = Modifier) {
    var typed by remember { mutableStateOf("") }
    if (compact) {
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RepoOpenPane(controller, typed, { typed = it }, Modifier.fillMaxWidth(), scrollable = false)
            RepoListPane(controller, state, compact = true, modifier = Modifier.fillMaxWidth())
        }
    } else {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RepoListPane(controller, state, compact = false, modifier = Modifier.weight(1.2f).fillMaxHeight())
            RepoOpenPane(controller, typed, { typed = it }, Modifier.weight(0.75f).fillMaxHeight())
        }
    }
}

@Composable
private fun RepoListPane(controller: CoderController, state: CoderController.UiState, compact: Boolean, modifier: Modifier = Modifier) {
    PanelCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("your repos")
            Spacer(Modifier.width(6.dp))
            MonoLine("${state.watched.size} watched", size = 10, color = CoderPurple.copy(alpha = 0.9f))
            Spacer(Modifier.weight(1f))
            if (state.reposLoading) Working("loading…") else {
                IconButton(onClick = controller::refreshRepos, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Default.Refresh, "Refresh repos", tint = CoderDim, modifier = Modifier.size(15.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        when {
            !state.hasToken -> Column {
                EmptyLine("GitHub token missing.")
                MonoLine("needs repo + workflow (read/write), or the fine-grained equivalents", size = 9, maxLines = 2)
            }
            state.reposError != null -> MonoLine(state.reposError, size = 11, color = CoderAmber, maxLines = 3)
            state.repos.isEmpty() && !state.reposLoading -> EmptyLine("No repos yet — refresh, or type owner/name.")
            else -> LazyColumn(
                Modifier.fillMaxWidth().then(if (compact) Modifier.heightIn(max = 360.dp) else Modifier.weight(1f)),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(state.repos.sortedByDescending { it.fullName in state.watched }, key = { it.fullName }) { repo ->
                    RepoRowItem(
                        fullName = repo.fullName,
                        private = repo.private,
                        pushedAt = repo.pushedAt,
                        watched = repo.fullName in state.watched,
                        onClick = { controller.openRepoDetail(repo.fullName) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RepoOpenPane(controller: CoderController, typed: String, onTyped: (String) -> Unit, modifier: Modifier = Modifier, scrollable: Boolean = true) {
    Column(
        if (scrollable) modifier.verticalScroll(rememberScrollState()) else modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PanelCard(Modifier.fillMaxWidth()) {
            SectionLabel("open by name")
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = onTyped,
                    placeholder = { Text("owner/name", color = CoderDim, fontSize = 12.sp) },
                    singleLine = true,
                    textStyle = TextStyle(color = CoderText, fontSize = 13.sp, fontFamily = Mono),
                    modifier = Modifier.weight(1f),
                )
                PillButton(
                    text = "Open",
                    selected = true,
                    onClick = { val name = typed.trim(); if (name.isNotEmpty()) { onTyped(""); controller.openRepoDetail(name) } },
                    enabled = typed.isNotBlank(),
                )
            }
        }
        PanelCard(Modifier.fillMaxWidth()) {
            SectionLabel("pick a repo")
            Spacer(Modifier.height(4.dp))
            MonoLine("Tapping a repo opens its commits, CI runs and releases. Watched repos are surfaced elsewhere; anything else stays inert until picked here.", size = 10, maxLines = 4)
        }
    }
}

/** The repo detail: commits with files, recently changed files, CI runs, releases, prompt-against. */
@Composable
private fun RepoDetailView(
    controller: CoderController,
    state: CoderController.UiState,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val detail = state.repoDetail
    val fullName = state.selectedRepo ?: detail?.fullName ?: return
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PanelCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = controller::closeRepoDetail, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to repos", tint = CoderDim, modifier = Modifier.size(16.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(fullName, color = CoderText, fontSize = 14.sp, fontFamily = Mono, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    MonoLine(detail?.let { "branch ${it.branch}" } ?: "loading…", size = 10)
                }
                if (fullName in state.watched) {
                    Surface(color = CoderPurple.copy(alpha = 0.14f), shape = RoundedCornerShape(3.dp)) {
                        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            LiveDot(size = 5, color = CoderGreen)
                            Text("watched", color = CoderPurple, fontSize = 9.sp, fontFamily = Mono)
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                }
                PillButton("Prompt against this repo", selected = true, onClick = { controller.openRepoPrompt(fullName) }, enabled = state.busy == null)
                IconButton(onClick = { controller.loadRepoDetail(fullName) }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Refresh, "Refresh", tint = CoderDim, modifier = Modifier.size(16.dp))
                }
            }
        }
        when {
            state.repoDetailLoading -> PanelCard(Modifier.fillMaxWidth()) { Working("loading commits, CI and releases…") }
            state.repoDetailError != null -> PanelCard(Modifier.fillMaxWidth()) { MonoLine(state.repoDetailError, size = 11, color = CoderAmber, maxLines = 4) }
            detail != null -> if (compact) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PanelCard(Modifier.fillMaxWidth()) { CommitsSection(detail) }
                    PanelCard(Modifier.fillMaxWidth()) { BuildsSection(controller, state, detail) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PanelCard(Modifier.weight(1.3f)) { CommitsSection(detail) }
                    PanelCard(Modifier.weight(0.9f)) { BuildsSection(controller, state, detail) }
                }
            }
            else -> PanelCard(Modifier.fillMaxWidth()) { EmptyLine("Fetching the repo…") }
        }
    }
}

@Composable
private fun CommitsSection(detail: GitHubApi.RepoDetail) {
    SectionLabel("recent commits · ${detail.commits.size}")
    Spacer(Modifier.height(4.dp))
    if (detail.commits.isEmpty()) {
        EmptyLine("No commits yet.")
    } else {
        detail.commits.forEach { c ->
            Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MonoLine(c.sha8, size = 11, color = CoderPurple)
                    Spacer(Modifier.width(8.dp))
                    Text(c.subject, color = CoderText, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    MonoLine(human(c.committedAt), size = 9)
                }
                MonoLine(c.author, size = 9, color = CoderDim)
                if (c.files.isNotEmpty()) {
                    Spacer(Modifier.height(2.dp))
                    Text(c.files.take(6).joinToString(", "), color = CoderDim, fontSize = 9.sp, fontFamily = Mono, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (c.files.size > 6) MonoLine("+${c.files.size - 6} more", size = 9, color = CoderDim.copy(alpha = 0.7f))
                }
            }
            Hairline()
        }
    }
    Spacer(Modifier.height(8.dp))
    SectionLabel("recently changed · ${detail.changedFiles.size}")
    Spacer(Modifier.height(4.dp))
    if (detail.changedFiles.isEmpty()) {
        EmptyLine("Nothing changed yet.")
    } else {
        Text(detail.changedFiles.take(30).joinToString("\n"), color = CoderDim, fontSize = 9.sp, fontFamily = Mono, maxLines = 12, overflow = TextOverflow.Ellipsis)
    }
}

/** The builds toggle: switch between CI workflow runs and official releases. */
private enum class BuildsTab { CI, RELEASES }

@Composable
private fun BuildsSection(controller: CoderController, state: CoderController.UiState, detail: GitHubApi.RepoDetail) {
    var tabName by rememberSaveable { mutableStateOf(BuildsTab.CI.name) }
    val tab = runCatching { BuildsTab.valueOf(tabName) }.getOrDefault(BuildsTab.CI)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        PillButton(
            text = "CI builds · ${detail.runs.size}",
            selected = tab == BuildsTab.CI,
            onClick = { tabName = BuildsTab.CI.name },
            modifier = Modifier.weight(1f),
        )
        PillButton(
            text = "Releases · ${detail.releases.size}",
            selected = tab == BuildsTab.RELEASES,
            onClick = { tabName = BuildsTab.RELEASES.name },
            modifier = Modifier.weight(1f),
        )
    }
    Spacer(Modifier.height(10.dp))
    when (tab) {
        BuildsTab.CI -> CiSectionBody(controller, state, detail)
        BuildsTab.RELEASES -> ReleasesSectionBody(controller, state, detail)
    }
}

@Composable
private fun CiSectionBody(controller: CoderController, state: CoderController.UiState, detail: GitHubApi.RepoDetail) {
    if (detail.runs.isEmpty()) {
        EmptyLine("No workflow runs yet.")
        return
    }
    detail.runs.take(8).forEach { run ->
        val ok = run.conclusion == "success"
        val running = run.status == "in_progress" || run.status == "queued" || run.status == "waiting"
        val failed = run.conclusion != null && run.conclusion != "success"
        val color = when { running -> CoderAmber; ok -> CoderGreen; failed -> CoderRed; else -> CoderDim }
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).background(color, CircleShape))
                Spacer(Modifier.width(6.dp))
                Text(run.name.ifBlank { "workflow" }, color = CoderText, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(6.dp))
                MonoLine(run.status + (run.conclusion?.let { " · $it" } ?: ""), size = 9, color = color)
            }
            MonoLine("run ${run.id} · ${human(run.createdAt)}", size = 9)
            BuildLinks(detail.fullName, run.headSha, run.pullRequests, run.htmlUrl)
            if (ok) {
                Spacer(Modifier.height(2.dp))
                PillButton(
                    text = "Download APK + install",
                    selected = true,
                    onClick = { controller.installCiRunApk(detail.fullName, run.id) },
                    enabled = state.busy == null,
                    icon = { Icon(Icons.Default.Download, null, tint = Color(0xFF15101F), modifier = Modifier.size(13.dp)) },
                )
            }
        }
        Hairline()
    }
}

@Composable
private fun ReleasesSectionBody(controller: CoderController, state: CoderController.UiState, detail: GitHubApi.RepoDetail) {
    if (detail.releases.isEmpty()) {
        EmptyLine("No releases yet.")
        return
    }
    detail.releases.take(5).forEach { rel ->
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            MonoLine(rel.tag, size = 11, color = CoderPurple)
            rel.name?.takeIf { it.isNotBlank() && it != rel.tag }?.let { Text(it, color = CoderDim, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            BuildLinks(detail.fullName, rel.commit, rel.pullRequests)
            rel.assets.filter { it.name.endsWith(".apk", ignoreCase = true) }.forEach { asset ->
                Spacer(Modifier.height(2.dp))
                PillButton(
                    text = "install ${asset.name}",
                    selected = true,
                    onClick = { controller.installReleaseApk(detail.fullName, asset.downloadUrl, "${rel.tag} · ${asset.name}") },
                    enabled = state.busy == null,
                    icon = { Icon(Icons.Default.Download, null, tint = Color(0xFF15101F), modifier = Modifier.size(13.dp)) },
                )
            }
            if (rel.assets.none { it.name.endsWith(".apk", ignoreCase = true) }) {
                MonoLine("no .apk assets", size = 9)
            }
        }
        Hairline()
    }
}

/**
 * Where a build came from: its commit and pull request(s), each opening on
 * GitHub, plus the run itself when there is one. Nothing shows when unknown.
 */
@Composable
private fun BuildLinks(fullName: String, sha: String?, pulls: List<Int>, runUrl: String? = null) {
    if (sha == null && pulls.isEmpty() && runUrl.isNullOrBlank()) return
    val uri = LocalUriHandler.current
    val base = "https://github.com/$fullName"
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 1.dp)) {
        sha?.let { s ->
            MonoLine(
                "commit ${s.take(8)}",
                size = 9,
                color = CoderPurple,
                modifier = Modifier.clickable { runCatching { uri.openUri("$base/commit/$s") } },
            )
        }
        pulls.take(3).forEach { n ->
            MonoLine(
                "PR #$n",
                size = 9,
                color = CoderPurple,
                modifier = Modifier.clickable { runCatching { uri.openUri("$base/pull/$n") } },
            )
        }
        if (!runUrl.isNullOrBlank()) {
            MonoLine(
                "run log",
                size = 9,
                color = CoderPurple.copy(alpha = 0.75f),
                modifier = Modifier.clickable { runCatching { uri.openUri(runUrl) } },
            )
        }
    }
}

/** Watched repos surfaced in the Idea view; tapping opens the repo detail. */
@Composable
private fun WatchedReposCard(controller: CoderController, state: CoderController.UiState) {
    if (state.watched.isEmpty()) return
    PanelCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("watched")
            Spacer(Modifier.width(6.dp))
            MonoLine("${state.watched.size}", size = 10, color = CoderPurple.copy(alpha = 0.9f))
            Spacer(Modifier.weight(1f))
            MonoLine("tap to open", size = 9)
        }
        Spacer(Modifier.height(4.dp))
        state.watched.sorted().forEach { full ->
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = CoderInk,
                border = androidx.compose.foundation.BorderStroke(1.dp, CoderLine),
                onClick = { controller.openRepoDetail(full) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
            ) {
                Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    LiveDot(size = 5, color = CoderGreen)
                    Spacer(Modifier.width(6.dp))
                    Text(full, color = CoderText, fontSize = 11.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun RepoRowItem(
    fullName: String,
    private: Boolean,
    pushedAt: String?,
    watched: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = if (watched) CoderPanelRaised else CoderInk,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, if (watched) CoderPurple.copy(alpha = 0.45f) else CoderLine),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(fullName, color = CoderText, fontSize = 12.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MonoLine(pushedAt?.let { "pushed ${human(pushedAt)}" } ?: "never pushed", size = 9)
            }
            if (private) {
                Surface(color = CoderPurple.copy(alpha = 0.14f), shape = RoundedCornerShape(3.dp)) {
                    Text("private", color = CoderPurple, fontSize = 9.sp, fontFamily = Mono, modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                }
            }
            if (watched) {
                Spacer(Modifier.width(6.dp))
                LiveDot(size = 5, color = CoderGreen)
            }
        }
    }
}

/** "2026-11-27T04:31:00Z" → "3m ago". */
private fun human(iso: String): String = runCatching {
    val then = Instant.parse(iso)
    val seconds = java.time.Duration.between(then, Instant.now()).seconds.coerceAtLeast(0)
    when {
        seconds < 60 -> "${seconds}s ago"
        seconds < 3600 -> "${seconds / 60}m ago"
        seconds < 86_400 -> "${seconds / 3600}h ago"
        seconds < 86_400 * 30 -> "${seconds / 86_400}d ago"
        else -> DateTimeFormatter.ofPattern("d MMM").withZone(ZoneId.systemDefault()).format(then)
    }
}.getOrDefault(iso.take(10))

// ------------------------------------------------------------- observe mode

/**
 * Observe: say what is wrong, screenshots ride along. Every row is one
 * observation; 'Send to agent' hands the lot over.
 */
@Composable
internal fun ObserveMode(
    controller: CoderController,
    state: CoderController.UiState,
    recording: Boolean,
    liveText: String,
    onMic: () -> Unit,
    compact: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val slug = state.focused
    val rows = state.observations.filter { it.slug == slug }
    if (compact) {
        Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ObserveMain(controller, state, recording, liveText, onMic, slug, rows, compact = true, modifier = Modifier.fillMaxWidth())
            ObserveSide(state, slug, Modifier.fillMaxWidth(), scrollable = false)
        }
    } else {
        Row(modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ObserveMain(controller, state, recording, liveText, onMic, slug, rows, compact = false, modifier = Modifier.weight(1.3f).fillMaxHeight())
            ObserveSide(state, slug, Modifier.weight(0.7f).fillMaxHeight())
        }
    }
}

@Composable
private fun ObserveMain(
    controller: CoderController,
    state: CoderController.UiState,
    recording: Boolean,
    liveText: String,
    onMic: () -> Unit,
    slug: String?,
    rows: List<CoderController.Observation>,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    PanelCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ObservingToggle(on = state.observing, onToggle = { controller.setObserving(!state.observing) })
            Spacer(Modifier.width(10.dp))
            Text("say what is wrong; screenshots ride along", color = CoderDim, fontSize = 11.sp)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MicOrb(recording = recording, onClick = onMic)
            Text(
                when {
                    slug == null -> "no project focused"
                    recording -> "listening…"
                    else -> "tap the mic, speak, tap again"
                },
                color = if (recording) CoderPurple else CoderDim,
                fontSize = 11.sp,
            )
            Spacer(Modifier.weight(1f))
            PillButton(
                text = "screenshot",
                selected = false,
                onClick = { slug?.let { controller.captureShot(it) } },
                enabled = slug != null,
                icon = { Icon(Icons.Default.CameraAlt, null, tint = CoderDim, modifier = Modifier.size(13.dp)) },
            )
            PillButton(
                text = "Send to agent",
                selected = true,
                onClick = { slug?.let { controller.sendObservations(it) } },
                enabled = slug != null && rows.isNotEmpty(),
                icon = { Icon(Icons.Default.Send, null, tint = Color(0xFF15101F), modifier = Modifier.size(13.dp)) },
            )
        }
        if (recording && liveText.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(liveText, color = CoderPurple.copy(alpha = 0.9f), fontSize = 12.sp, fontStyle = FontStyle.Italic, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty()) {
            EmptyLine("Nothing observed yet. The agent gets these as notes, images attached.")
        } else {
            LazyColumn(
                Modifier.fillMaxWidth().then(if (compact) Modifier.heightIn(max = 360.dp) else Modifier.weight(1f)),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                items(rows, key = { it.id }) { row ->
                    Surface(
                        color = CoderInk,
                        shape = RoundedCornerShape(6.dp),
                        border = androidx.compose.foundation.BorderStroke(1.dp, CoderLine),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(Modifier.padding(horizontal = 9.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            MonoLine(clock(row.at), size = 9, color = CoderDim, modifier = Modifier.width(46.dp))
                            Text(
                                row.text.ifBlank { "screenshot" },
                                color = CoderText,
                                fontSize = 12.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (row.shot != null) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.Default.CameraAlt, "screenshot attached", tint = CoderPurple, modifier = Modifier.size(13.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ObserveSide(state: CoderController.UiState, slug: String?, modifier: Modifier = Modifier, scrollable: Boolean = true) {
    Column(
        if (scrollable) modifier.verticalScroll(rememberScrollState()) else modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PanelCard(Modifier.fillMaxWidth()) {
            SectionLabel("focused")
            Spacer(Modifier.height(4.dp))
            val focused = state.projects.firstOrNull { it.slug == slug }
            if (focused == null) EmptyLine("Create or pick a project — observations need somewhere to live.")
            else {
                Text(focused.name, color = CoderText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                MonoLine(focused.appId, size = 10)
                Spacer(Modifier.height(6.dp))
                SectionLabel("notes")
                MonoLine(
                    "${state.workspacePath ?: "?"}/notes/${focused.slug}/notes.md",
                    size = 9,
                    color = CoderDim,
                    maxLines = 2,
                )
            }
        }
        PanelCard(Modifier.fillMaxWidth()) {
            SectionLabel("screenshots")
            Spacer(Modifier.height(4.dp))
            Text(
                if (state.shizukuReady) "Shizuku is ready: the screenshot goes straight to the project's notes."
                else "Shizuku not running — screenshots and installs unavailable. Start Shizuku, then allow VoicePad here.",
                color = if (state.shizukuReady) CoderGreen else CoderDim,
                fontSize = 11.sp,
            )
            if (!state.shizukuReady) {
                MonoLine("start: adb shell sh /sdcard/Android/data/moe.shizuku.privileged.api/start.sh", size = 9, maxLines = 2)
            }
        }
    }
}

/**
 * The big switch: it is the mode's whole premise, so it is the largest
 * control on the panel rather than another chip.
 */
@Composable
private fun ObservingToggle(on: Boolean, onToggle: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = if (on) CoderPurple else CoderPanelRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (on) CoderPurple else CoderLine),
        onClick = onToggle,
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (on) LiveDot(size = 7, color = Color(0xFF15101F)) else Box(Modifier.size(7.dp).background(CoderDim.copy(alpha = 0.5f), androidx.compose.foundation.shape.CircleShape))
            Text(
                if (on) "Observing" else "Observe",
                color = if (on) Color(0xFF15101F) else CoderText,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

private fun clock(millis: Long): String =
    DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(millis))

// ------------------------------------------------------------------ projects

@Composable
internal fun ProjectsColumn(
    controller: CoderController,
    state: CoderController.UiState,
    actions: ProjectActions,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    PanelCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("projects")
            Spacer(Modifier.width(6.dp))
            MonoLine("${state.projects.size}", size = 10)
            Spacer(Modifier.weight(1f))
            if (state.projects.any { it.slug in state.installable }) {
                MonoLine("apk ready", size = 9, color = CoderAmber)
            }
        }
        Spacer(Modifier.height(6.dp))
        if (state.projects.isEmpty()) {
            EmptyLine("No project — create an idea, attach a repo, or observe the current app.")
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillButton("idea", state.mode == CoderController.Mode.IDEA, { controller.setMode(CoderController.Mode.IDEA) })
                PillButton("repo", state.mode == CoderController.Mode.REPO, { controller.setMode(CoderController.Mode.REPO) })
                PillButton("observe", state.mode == CoderController.Mode.OBSERVE, { controller.setMode(CoderController.Mode.OBSERVE) })
            }
            return@PanelCard
        }
        LazyColumn(
            Modifier.fillMaxWidth().then(if (compact) Modifier.heightIn(max = 360.dp) else Modifier.weight(1f)),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            items(state.projects, key = { it.slug }) { project ->
                ProjectCard(
                    project = project,
                    state = state,
                    focused = project.slug == state.focused,
                    onFocus = { controller.focusProject(project.slug) },
                    onVibe = {
                        if (state.busy == project.slug) controller.halt(project.slug) else controller.vibe(project.slug)
                    },
                    onInstall = { controller.install(project.slug) },
                    onBuild = { controller.buildLocally(project.slug) },
                    onCi = { controller.buildInCi(project.slug) },
                    onLog = { actions.onLog(project.slug) },
                    onAttachRepo = { actions.onAttachRepo(project.slug) },
                    onPull = { controller.pullLatest(project.slug) },
                    onReset = { controller.resetTemplate(project.slug) },
                    onDelete = { controller.deleteProject(project.slug) },
                    onOpenRepo = { controller.openRunUrl(project.slug) },
                )
            }
        }
    }
}
