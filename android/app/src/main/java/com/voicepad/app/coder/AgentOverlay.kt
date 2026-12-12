package com.voicepad.app.coder

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The colour the coder uses for "something is running". */
val CoderPurple = Color(0xFF9B5CFF)
private val HaloDeep = Color(0xFF6A1FD0)

/**
 * A soft purple glow that follows the screen edges while the agent works: six
 * strokes, each wider and fainter than the last, breathing together.
 */
@Composable
fun AgentHalo(
    modifier: Modifier = Modifier,
    color: Color = CoderPurple,
    active: Boolean = true,
) {
    val transition = rememberInfiniteTransition(label = "halo")
    val breath by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600), RepeatMode.Reverse),
        label = "breath",
    )
    val strength = if (active) breath else 0.25f
    Canvas(modifier.fillMaxSize()) {
        val corner = CornerRadius(28.dp.toPx())
        for (layer in 0..5) {
            val grow = layer * 2.2.dp.toPx()
            val inset = 1.5.dp.toPx()
            val alpha = (0.30f - layer * 0.045f).coerceAtLeast(0.04f) * strength
            drawRoundRect(
                color = if (layer == 0) color.copy(alpha = alpha + 0.15f * strength) else HaloDeep.copy(alpha = alpha),
                topLeft = Offset(inset - grow, inset - grow),
                size = Size(size.width - 2 * (inset - grow), size.height - 2 * (inset - grow)),
                cornerRadius = CornerRadius(corner.x + grow / 2, corner.y + grow / 2),
                style = Stroke(width = (2.4f - layer * 0.3f).coerceAtLeast(0.6f).dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * What the agent is doing right now, in one line, with the two things a person
 * watching it wants: stop it, or see more of what it's up to.
 */
@Composable
fun AgentOverlayPanel(
    state: CoderController.UiState,
    onHalt: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val events = state.events
    val phase = AgentEvents.phase(events, state.activity)
    val headline = state.activity.ifBlank { AgentEvents.headline(events) ?: "Starting…" }
    val toolCount = events.count { it.kind == AgentEvent.Kind.TOOL }
    val failed = events.any { it.kind == AgentEvent.Kind.ERROR }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = Color(0xF21B0F2E),
        contentColor = Color(0xFFEADFFF),
        shadowElevation = 12.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, CoderPurple.copy(alpha = 0.55f)),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    if (failed) {
                        Icon(Icons.Default.ErrorOutline, null, Modifier.size(18.dp), tint = Color(0xFFFF8A80))
                    } else {
                        CircularProgressIndicator(
                            Modifier.size(16.dp),
                            color = CoderPurple,
                            strokeWidth = 2.dp,
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        phase,
                        style = MaterialTheme.typography.labelMedium,
                        color = CoderPurple,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        headline,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = onHalt, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Stop, "Halt the agent", tint = Color(0xFFFF8A80))
                }
                IconButton(onClick = onExpand, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.ExpandMore, "What is it doing?")
                }
            }
            if (toolCount > 0) {
                Spacer(Modifier.height(2.dp))
                Text(
                    "$toolCount tool call${if (toolCount == 1) "" else "s"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFFB9A8D6),
                )
            }
        }
    }
}

/** The expanded view: the agent's stream, tool calls and all. */
@Composable
fun AgentEventsList(events: List<AgentEvent>, modifier: Modifier = Modifier) {
    if (events.isEmpty()) {
        Text(
            "Waiting for the agent's first line…",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(16.dp),
        )
        return
    }
    LazyColumn(modifier, contentPadding = PaddingValues(16.dp), reverseLayout = false) {
        items(events) { event -> EventRow(event) }
    }
}

@Composable
private fun EventRow(event: AgentEvent) {
    val (icon, colour) = when (event.kind) {
        AgentEvent.Kind.TOOL -> Icons.Default.Terminal to CoderPurple
        AgentEvent.Kind.TEXT -> Icons.Default.Code to MaterialTheme.colorScheme.onSurface
        AgentEvent.Kind.THINKING -> Icons.Default.Visibility to Color(0xFF8FA0FF)
        AgentEvent.Kind.RESULT -> Icons.Default.Code to Color(0xFF7BD88F)
        AgentEvent.Kind.ERROR -> Icons.Default.ErrorOutline to Color(0xFFFF8A80)
        AgentEvent.Kind.STATUS -> Icons.Default.Code to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Icon(icon, null, Modifier.size(14.dp).padding(top = 2.dp), tint = colour)
        Spacer(Modifier.width(8.dp))
        Column {
            Text(
                event.title,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = if (event.kind == AgentEvent.Kind.TOOL) FontFamily.Monospace else FontFamily.Default,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            event.detail?.takeIf { it != event.title }?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The little purple dot that marks a project the agent is working on. */
@Composable
fun WorkingDot(modifier: Modifier = Modifier, color: Color = CoderPurple) {
    val transition = rememberInfiniteTransition(label = "dot")
    val alpha by transition.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
    Box(modifier.size(8.dp).background(color.copy(alpha = alpha), CircleShape))
}
