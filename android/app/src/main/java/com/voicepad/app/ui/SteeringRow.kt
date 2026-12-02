package com.voicepad.app.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val NeonPurple = Color(0xFF9B5CFF)
private val UrgentRed = Color(0xFFFF8A80)
private val RowBackground = Color(0xF21B0F2E)
private val RowText = Color(0xFFEADFFF)
private val HintText = Color(0xFFB9A8D6)

/** Fraction of the row's width a drag must cross before it counts as a swipe. */
private const val SWIPE_FRACTION = 0.35f

/**
 * One utterance spoken while the agent is running: a compact card with the
 * countdown to it becoming a queued follow-up, the words themselves, and the
 * two gestures that beat the timer — swipe right to interrupt the run now,
 * swipe left to drop it.
 *
 * [remaining] is 0..1 of the wait that is left (e.g.
 * `queue.remainingMillis(id).toFloat() / queue.timeoutMillis`); the purple
 * border gets brighter as it drains and the ring empties. Self-contained: all
 * it needs is the text and the callbacks, both of which fire as soon as the
 * gesture passes [SWIPE_FRACTION] of the width.
 */
@Composable
fun SteeringRow(
    text: String,
    remaining: Float,
    modelLabel: String?,
    onDismiss: () -> Unit,
    onSubmitNow: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = remaining.coerceIn(0f, 1f)
    val urgency = 1f - progress
    val accent = if (progress <= 0.25f) UrgentRed else NeonPurple
    val borderAlpha = (0.30f + 0.70f * urgency * urgency).coerceIn(0.30f, 1f)

    val density = LocalDensity.current
    var widthPx by remember { mutableIntStateOf(0) }
    var offsetX by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val fullWidth = if (widthPx > 0) widthPx.toFloat() else with(density) { 260.dp.toPx() }
    val threshold = fullWidth * SWIPE_FRACTION

    // The drag distance sink: rememberDraggableState keeps the offset in step
    // with the finger, while pointerInput (below) owns the gesture itself.
    val dragState = rememberDraggableState { delta ->
        offsetX = (offsetX + delta).coerceIn(-fullWidth, fullWidth)
    }

    val secondsHint = if (progress <= 0.05f) "about to expire" else "${(progress * 100).roundToInt()}% of the wait left"

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .onSizeChanged { widthPx = it.width }
            .graphicsLayer {
                translationX = offsetX
                alpha = 1f - 0.2f * (abs(offsetX) / fullWidth).coerceIn(0f, 1f)
            }
            .pointerInput(fullWidth) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        // dispatchRawDelta feeds the delta through
                        // rememberDraggableState's sink synchronously, so the
                        // card tracks the finger without a coroutine per frame.
                        dragState.dispatchRawDelta(dragAmount)
                    },
                    onDragEnd = {
                        val travelled = offsetX
                        when {
                            travelled <= -threshold -> {
                                onDismiss()
                                scope.launch { animate(travelled, -fullWidth, animationSpec = tween(120)) { v, _ -> offsetX = v } }
                            }
                            travelled >= threshold -> {
                                onSubmitNow()
                                scope.launch { animate(travelled, fullWidth, animationSpec = tween(120)) { v, _ -> offsetX = v } }
                            }
                            else -> scope.launch {
                                animate(
                                    travelled,
                                    0f,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioMediumBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                ) { v, _ -> offsetX = v }
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch { animate(offsetX, 0f, animationSpec = spring()) { v, _ -> offsetX = v } }
                    },
                )
            }
            .semantics(mergeDescendants = true) {
                contentDescription = "Steering: $text. Swipe right to send now, left to dismiss."
                stateDescription = secondsHint
                customActions = listOf(
                    CustomAccessibilityAction("Send now") { onSubmitNow(); true },
                    CustomAccessibilityAction("Dismiss") { onDismiss(); true },
                )
            },
        shape = RoundedCornerShape(16.dp),
        color = RowBackground,
        contentColor = RowText,
        border = BorderStroke(1.dp, accent.copy(alpha = borderAlpha)),
        shadowElevation = 3.dp + 5.dp * urgency,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CountdownRing(progress = progress, accent = accent)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "right = send now · left = dismiss",
                        style = MaterialTheme.typography.labelSmall,
                        color = HintText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!modelLabel.isNullOrBlank()) {
                        Text(
                            " · $modelLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = NeonPurple,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** A thin ring that empties as [progress] falls; warm red in the last quarter. */
@Composable
private fun CountdownRing(progress: Float, accent: Color) {
    Canvas(Modifier.size(28.dp)) {
        val stroke = 2.5.dp.toPx()
        val inset = stroke / 2f
        val diameter = size.minDimension - stroke
        drawArc(
            color = accent.copy(alpha = 0.20f),
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(diameter, diameter),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
        if (progress > 0f) {
            drawArc(
                color = accent,
                startAngle = -90f,
                sweepAngle = 360f * progress,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(diameter, diameter),
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
        }
    }
}
