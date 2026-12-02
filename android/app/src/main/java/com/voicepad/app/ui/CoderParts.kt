@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.coder.AgentEvent
import com.voicepad.app.coder.AgentEvents
import com.voicepad.app.coder.BuildKind
import com.voicepad.app.coder.Carrying
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.CoderProject
import com.voicepad.app.coder.ProjectPhase
import com.voicepad.app.coder.ProjectStatuses
import com.voicepad.app.coder.TermuxBridge
import kotlinx.coroutines.delay

// The whole screen is one dark instrument panel: near-black ground, one
// slightly lighter card, a hairline border, and purple *only* where the user
// selected something or where the agent is live.
internal val CoderInk = Color(0xFF0D0A12)
internal val CoderPanel = Color(0xFF16121F)
internal val CoderPanelRaised = Color(0xFF1D1728)
internal val CoderLine = Color(0xFF2A2237)
internal val CoderText = Color(0xFFE9E3F4)
internal val CoderDim = Color(0xFF9A8FB2)
internal val CoderPurple = Color(0xFF9B5CFF)
internal val CoderGreen = Color(0xFF7BD88F)
internal val CoderAmber = Color(0xFFFFC46B)
internal val CoderRed = Color(0xFFFF8A80)

internal val Mono = FontFamily.Monospace

/**
 * WindowSizeClass Compact breakpoint: below 600 dp of width the panes stack in
 * one scrollable column; at or above it (Medium/Expanded) they sit side by
 * side. Derived from the window's own size, so it tracks folds and split-screen
 * (a configuration change only re-lays-out — the state lives in the controller).
 */
@Composable
internal fun currentWidthIsCompact(): Boolean {
    val density = LocalDensity.current
    val container = LocalWindowInfo.current.containerSize
    val widthDp = with(density) { container.width.toDp().value }
    return remember(widthDp) { widthDp < 600f }
}

/** A section label: small, wide, dim, uppercase. */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier,
        color = CoderDim,
        fontSize = 10.sp,
        letterSpacing = 1.2.sp,
        fontWeight = FontWeight.Medium,
    )
}

/** Monospace line for ids, paths and logs. */
@Composable
internal fun MonoLine(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = CoderDim,
    size: Int = 11,
    maxLines: Int = 1,
) {
    Text(
        text,
        modifier = modifier,
        color = color,
        fontFamily = Mono,
        fontSize = size.sp,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A pill button: the mode switch, the observing toggle, small actions. */
@Composable
internal fun PillButton(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
) {
    val bg = when {
        !enabled -> CoderPanel
        selected -> CoderPurple
        else -> CoderPanelRaised
    }
    val fg = when {
        !enabled -> CoderDim.copy(alpha = 0.5f)
        selected -> Color(0xFF15101F)
        else -> CoderText
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        color = bg,
        contentColor = fg,
        border = if (selected) null else androidx.compose.foundation.BorderStroke(1.dp, CoderLine),
        onClick = onClick,
        enabled = enabled,
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon?.invoke()
            Text(text, fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

/** The one true "something is live" dot: purple, breathing. */
@Composable
internal fun LiveDot(size: Int = 7, color: Color = CoderPurple) {
    val transition = rememberInfiniteTransition(label = "live")
    val alpha by transition.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
    Box(Modifier.size(size.dp).background(color.copy(alpha = alpha), CircleShape))
}

/** A small square status chip for a project card. */
@Composable
internal fun PhaseChip(phase: ProjectPhase) {
    val (fg, bg) = when (phase) {
        ProjectPhase.RUNNING -> CoderPurple to CoderPurple.copy(alpha = 0.16f)
        ProjectPhase.READY -> CoderAmber to CoderAmber.copy(alpha = 0.14f)
        ProjectPhase.BUILT -> CoderGreen to CoderGreen.copy(alpha = 0.12f)
        ProjectPhase.FAILED -> CoderRed to CoderRed.copy(alpha = 0.12f)
        ProjectPhase.DRAFT -> CoderDim to Color(0xFF231C30)
    }
    Surface(color = bg, shape = RoundedCornerShape(4.dp)) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (phase == ProjectPhase.RUNNING) LiveDot(size = 5, color = fg)
            Text(phase.label, color = fg, fontSize = 10.sp, fontFamily = Mono)
        }
    }
}

/**
 * The status strip is the single source of truth: phase, the current tool call
 * with its arguments (from the event stream, never a spinner), elapsed, and
 * tokens. Tapping it opens the feed. A failure shows the verbatim message
 * followed by a "next: …" line stating what happens now.
 */
@Composable
internal fun AgentStatusStrip(
    state: CoderController.UiState,
    onHalt: () -> Unit,
    onAttach: (String) -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val slug = state.busy ?: state.focused
    val project = state.projects.firstOrNull { it.slug == slug }
    val live = state.busy != null
    val phase = if (live) AgentEvents.phase(state.events, state.activity) else "idle"

    // The current tool call: the newest TOOL event carries its arguments.
    val tool = state.events.lastOrNull { it.kind == AgentEvent.Kind.TOOL }
    val lastError = state.events.lastOrNull { it.kind == AgentEvent.Kind.ERROR }
    val line = when {
        lastError != null && live -> lastError.title
        tool != null -> tool.title + (tool.detail?.takeIf { it.isNotBlank() && it != tool.title }?.let { " · $it" } ?: "")
        live && state.activity.isNotBlank() -> state.activity
        live -> AgentEvents.headline(state.events) ?: "starting…"
        project != null -> project.status
        else -> "Nothing running"
    }
    val usage = state.events.mapNotNull { it.usage }.lastOrNull()

    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(live, state.startedAt) {
        if (!live) return@LaunchedEffect
        while (true) { now = System.currentTimeMillis(); delay(1000) }
    }
    val elapsedMs = if (live && state.startedAt > 0) (now - state.startedAt).coerceAtLeast(0) else 0L

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = CoderPanel,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (live) CoderPurple.copy(alpha = 0.45f) else CoderLine),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (live) LiveDot() else Box(Modifier.size(7.dp).background(CoderDim.copy(alpha = 0.4f), CircleShape))
            Column(
                Modifier.weight(1f).clickable(onClick = onExpand),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        phase,
                        color = if (live) CoderPurple else CoderDim,
                        fontSize = 10.sp,
                        fontFamily = Mono,
                        letterSpacing = 0.8.sp,
                    )
                    if (slug != null) {
                        Text("·", color = CoderDim, fontSize = 10.sp)
                        Text(slug, color = CoderDim, fontSize = 10.sp, fontFamily = Mono)
                    }
                    if (live && elapsedMs > 0) {
                        Text("·", color = CoderDim, fontSize = 10.sp)
                        Text(fmtElapsed(elapsedMs), color = CoderDim, fontSize = 10.sp, fontFamily = Mono)
                    }
                    // What it has actually done, so "still working" is not the whole story.
                    if (state.events.isNotEmpty() && (live || slug in state.sessions)) {
                        Text("·", color = CoderDim, fontSize = 10.sp)
                        Text(AgentEvents.tally(state.events).line, color = CoderDim, fontSize = 10.sp, fontFamily = Mono)
                    }
                    if (usage != null) {
                        Text("·", color = CoderDim, fontSize = 10.sp)
                        Text("${fmtTokens(usage.input)} in · ${fmtTokens(usage.output)} out", color = CoderDim, fontSize = 10.sp, fontFamily = Mono)
                    }
                }
                Text(
                    line,
                    color = if (lastError != null && live) CoderRed else CoderText,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // Nothing is delivering commands: say which action fixes it, and
                // do not let "Sending to pi…" imply otherwise.
                if (!live && state.carrying == Carrying.NONE) {
                    Text(
                        state.bridgeCommand?.let { "bridge off — in Termux: $it" }
                            ?: "bridge off — pick a workspace folder",
                        color = CoderAmber,
                        fontSize = 10.sp,
                        fontFamily = Mono,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (lastError != null && live) {
                    Text(
                        "next: retry once, then ask you",
                        color = CoderAmber,
                        fontSize = 10.sp,
                        fontFamily = Mono,
                    )
                }
            }
            if (live || slug != null) {
                val attach = state.attach ?: slug?.let { TermuxBridge.attachCommand(it) }
                if (attach != null) {
                    MonoLine(
                        text = "tmux attach",
                        modifier = Modifier
                            .clickable { onAttach(attach) }
                            .padding(vertical = 2.dp),
                        color = CoderPurple.copy(alpha = 0.9f),
                        size = 10,
                    )
                }
            }
            IconButton(onClick = onExpand, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Terminal, "Agent events", tint = CoderDim, modifier = Modifier.size(18.dp))
            }
            if (live || (slug != null && slug in state.sessions)) {
                IconButton(onClick = onHalt, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Stop, "Halt the agent", tint = CoderRed, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

/** The persistent engine line: provider+model, session id, build path, doctor, attach. */
@Composable
internal fun EnginePeek(
    state: CoderController.UiState,
    onDoctor: () -> Unit,
    onAttach: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val slug = state.busy ?: state.focused
    val project = state.projects.firstOrNull { it.slug == slug }
    val live = state.busy != null
    val sessionName = slug?.let { TermuxBridge.tmuxSession(it) }
    val sessionLive = live || (slug != null && slug in state.sessions)
    val buildPath = project?.lastBuild?.kind?.label ?: "local Mac"
    val attach = state.attach ?: slug?.let { TermuxBridge.attachCommand(it) }

    Surface(modifier = modifier.fillMaxWidth(), color = CoderInk, border = androidx.compose.foundation.BorderStroke(1.dp, CoderLine)) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "${state.agent.provider.label}/${state.agent.model}",
                color = CoderDim,
                fontSize = 10.sp,
                fontFamily = Mono,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (sessionLive && sessionName != null) {
                Text(sessionName, color = CoderPurple.copy(alpha = 0.9f), fontSize = 10.sp, fontFamily = Mono)
            }
            Text(buildPath, color = CoderDim, fontSize = 10.sp, fontFamily = Mono)
            Spacer(Modifier.weight(1f))
            Text("doctor", color = CoderPurple.copy(alpha = 0.85f), fontSize = 10.sp, fontFamily = Mono, modifier = Modifier.clickable(onClick = onDoctor))
            if (attach != null && sessionName != null) {
                Text(
                    "tmux attach -t $sessionName",
                    color = CoderPurple.copy(alpha = 0.85f),
                    fontSize = 10.sp,
                    fontFamily = Mono,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable { onAttach(attach) },
                )
            }
        }
    }
}

private fun fmtElapsed(ms: Long): String {
    val s = ms / 1000
    val m = s / 60
    val h = m / 60
    return when {
        h > 0 -> "${h}h${m % 60}m${s % 60}s"
        m > 0 -> "${m}m${s % 60}s"
        else -> "${s}s"
    }
}

private fun fmtTokens(n: Long): String = when {
    n >= 1_000_000 -> "${n / 1_000_000}M"
    n >= 1_000 -> "${n / 1_000}k"
    else -> "$n"
}

/**
 * One project, dense: name, the id and repo in mono, a status chip that says
 * which of the four states it is in, and only the actions that state allows.
 */
@Composable
internal fun ProjectCard(
    project: CoderProject,
    state: CoderController.UiState,
    focused: Boolean,
    onFocus: () -> Unit,
    onVibe: () -> Unit,
    onInstall: () -> Unit,
    onBuild: () -> Unit,
    onCi: () -> Unit,
    onLog: () -> Unit,
    onAttachRepo: () -> Unit,
    onPull: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit,
    onOpenRepo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val busy = state.busy == project.slug
    val hasApk = project.slug in state.installable || state.readyToInstall == project.slug
    val phase = ProjectStatuses.phase(
        busy = busy,
        status = project.status,
        hasApk = hasApk,
        built = ProjectStatuses.looksBuilt(project.status) || project.lastBuild?.state?.name == "SUCCESS",
    )
    var menu by remember { mutableStateOf(false) }
    val border = if (focused) CoderPurple.copy(alpha = 0.55f) else CoderLine

    Surface(
        modifier = modifier.fillMaxWidth().clickable(onClick = onFocus),
        color = if (focused) CoderPanelRaised else CoderPanel,
        shape = RoundedCornerShape(10.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, border),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        project.name,
                        color = CoderText,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MonoLine(project.appId, size = 10)
                }
                PhaseChip(phase)
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.MoreVert, "More", tint = CoderDim, modifier = Modifier.size(16.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(if (project.repo == null) "Work in a repo…" else "Change repo…") },
                            onClick = { menu = false; onAttachRepo() },
                        )
                        DropdownMenuItem(
                            text = { Text("Open on GitHub") },
                            enabled = project.repo != null,
                            onClick = { menu = false; onOpenRepo() },
                        )
                        DropdownMenuItem(
                            text = { Text("Pull latest") },
                            enabled = project.repo != null,
                            onClick = { menu = false; onPull() },
                        )
                        DropdownMenuItem(
                            text = { Text("Restore template") },
                            onClick = { menu = false; onReset() },
                        )
                        DropdownMenuItem(
                            text = { Text("Delete", color = CoderRed) },
                            onClick = { menu = false; onDelete() },
                        )
                    }
                }
            }
            if (project.repo != null) {
                Spacer(Modifier.height(2.dp))
                MonoLine(project.repo, size = 10, color = CoderPurple.copy(alpha = 0.85f))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (busy) state.activity.ifBlank { project.status } else project.status,
                color = CoderDim,
                fontSize = 11.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                // Only what this state can actually do.
                when (phase) {
                    ProjectPhase.RUNNING -> {
                        ActionChip("events", Icons.Default.Terminal, onLog)
                        ActionChip("stop", Icons.Default.Stop, { onVibe() }, accent = CoderRed)
                    }
                    ProjectPhase.READY -> {
                        ActionChip("install", Icons.Default.Download, onInstall, accent = CoderAmber, primary = true)
                        // Local build needs no GitHub token; the CI path does.
                        ActionChip("build", Icons.Default.Build, onBuild)
                        ActionChip("ci build", Icons.Default.CloudUpload, onCi)
                    }
                    ProjectPhase.BUILT -> {
                        ActionChip("install", Icons.Default.Download, onInstall, primary = true)
                        ActionChip("build", Icons.Default.Build, onBuild)
                        ActionChip("ci build", Icons.Default.CloudUpload, onCi)
                    }
                    ProjectPhase.FAILED -> {
                        ActionChip("retry", Icons.Default.PlayArrow, onVibe, primary = true)
                        ActionChip("events", Icons.Default.Terminal, onLog)
                    }
                    ProjectPhase.DRAFT -> {
                        ActionChip("vibe", Icons.Default.PlayArrow, onVibe, primary = true)
                        ActionChip("events", Icons.Default.Terminal, onLog)
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    accent: Color = CoderText,
    primary: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (primary) CoderPurple.copy(alpha = 0.16f) else CoderPanelRaised,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (primary) CoderPurple.copy(alpha = 0.5f) else CoderLine),
        onClick = onClick,
    ) {
        Row(
            Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, null, tint = if (primary) CoderPurple else accent, modifier = Modifier.size(13.dp))
            Text(label, color = if (primary) CoderPurple else accent, fontSize = 11.sp, fontFamily = Mono)
        }
    }
}

/** A spinner + label, used for 'sharpening…' and repo loading. */
@Composable
internal fun Working(label: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CircularProgressIndicator(Modifier.size(12.dp), color = CoderPurple, strokeWidth = 1.5.dp)
        Text(label, color = CoderDim, fontSize = 11.sp)
    }
}

/** The empty-state line: one sentence, dim, no decoration. */
@Composable
internal fun EmptyLine(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = CoderDim, fontSize = 12.sp)
}

/** A collapsible header row, used by the brief preview. */
@Composable
internal fun CollapseHeader(
    title: String,
    subtitle: String?,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SectionLabel(title)
        subtitle?.let {
            Spacer(Modifier.width(8.dp))
            MonoLine(it, size = 10, color = CoderPurple.copy(alpha = 0.8f))
        }
        Spacer(Modifier.weight(1f))
        Icon(
            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            null,
            tint = CoderDim,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** The panel a mode sits in: one card, a hairline, 12dp of rhythm. */
@Composable
internal fun PanelCard(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Surface(
        modifier = modifier,
        color = CoderPanel,
        shape = RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, CoderLine),
    ) {
        Column(Modifier.padding(12.dp)) { content() }
    }
}

/** Purple ring used for the mic: the only round, lit thing in the screen. */
@Composable
internal fun MicOrb(recording: Boolean, onClick: () -> Unit, trouble: Boolean = false) {
    val transition = rememberInfiniteTransition(label = "mic")
    val pulse by transition.animateFloat(0.55f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "pulse")
    val accent = when {
        !recording -> CoderPurple
        trouble -> CoderAmber
        else -> CoderRed
    }
    val ring = if (recording) accent.copy(alpha = pulse) else CoderPurple.copy(alpha = 0.7f)
    Box(
        Modifier
            .size(46.dp)
            .background(accent.copy(alpha = if (recording) 0.14f else 0.12f), CircleShape)
            .border(1.5.dp, ring, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (recording) Icons.Default.Stop else Icons.Default.Mic,
            if (trouble) "Stop recording — no audio is arriving" else if (recording) "Stop recording" else "Record",
            tint = accent,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** Thin divider that reads as a rule in a terminal, not as decoration. */
@Composable
internal fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(CoderLine))
}

/** Small helper so a screen can show the same style as the body text. */
@Composable
internal fun BodyLine(text: String, modifier: Modifier = Modifier, color: Color = CoderText) {
    Text(text, modifier = modifier, color = color, style = MaterialTheme.typography.bodySmall, fontSize = 12.sp)
}
