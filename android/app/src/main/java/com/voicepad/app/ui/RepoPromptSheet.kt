@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.coder.AgentKind
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.DeckAction
import com.voicepad.app.coder.DeckSession
import com.voicepad.app.coder.PromptDeck
import com.voicepad.app.coder.Take
import com.voicepad.app.coder.TakeState
import kotlinx.coroutines.delay

/**
 * Prompt against a repo: the deck.
 *
 * The mic is already listening when this appears, and each utterance the speech
 * engine finishes becomes its own take — text plus `send`, `cue` and
 * `interrupt` — so a second thought does not have to wait for the first to be
 * sent. The chips along the top say which agent takes it; the line under them
 * says what each press will actually do against whatever is running now.
 *
 * While it listens the sheet shows its own face: a level meter, the clock, and
 * the newest words only, in an area of fixed height — so the takes below never
 * jump under a sentence. When the microphone goes quiet the meter and the mic
 * turn amber and say so, instead of the deck looking open and hearing nothing.
 *
 * The typed field is the fallback: no mic, a noisy room, or a prompt pasted from
 * somewhere else. It becomes a take like anything spoken.
 */
@Composable
internal fun RepoPromptSheet(
    controller: CoderController,
    state: CoderController.UiState,
    recording: Boolean,
    liveText: String,
    onMic: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fullName = state.repoPromptFor ?: return
    val session = controller.deckSession()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Polled, not pushed: the level changes many times a second and none of it
    // belongs in the screen's state.
    var level by remember { mutableFloatStateOf(0f) }
    var noAudio by remember { mutableStateOf(false) }
    var elapsed by remember { mutableLongStateOf(0L) }
    var since by remember { mutableLongStateOf(0L) }
    LaunchedEffect(recording) {
        if (!recording) {
            level = 0f
            noAudio = false
            elapsed = 0L
            return@LaunchedEffect
        }
        since = System.currentTimeMillis()
        while (true) {
            level = controller.speechLevel
            noAudio = controller.speechCaptureError != null
            elapsed = (System.currentTimeMillis() - since) / 1000
            delay(80)
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("prompt against")
                Spacer(Modifier.width(8.dp))
                MonoLine(fullName, size = 10, color = CoderPurple, maxLines = 1)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, "Close the deck", tint = CoderDim, modifier = Modifier.size(15.dp))
                }
            }

            // What the background warm-up is doing. It starts as the sheet opens,
            // so by the time a take is sent the repo is usually already staged.
            state.repoWarm?.let { warm ->
                Text(warm, color = if (warm.startsWith("ready") || warm.startsWith("session live")) CoderGreen else CoderDim, fontSize = 10.sp, fontFamily = Mono)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                for (kind in DeckAgents) {
                    PillButton(
                        text = kind.short,
                        selected = state.deckAgent == kind,
                        onClick = { controller.setDeckAgent(kind) },
                    )
                }
                Spacer(Modifier.weight(1f))
                if (state.heldTakes > 0) {
                    Text("${state.heldTakes} held", color = CoderAmber, fontSize = 10.sp, fontFamily = Mono)
                }
            }
            Text(PromptDeck.hint(state.deckAgent, session), color = CoderDim, fontSize = 10.sp, lineHeight = 14.sp)

            if (recording) {
                ListeningPanel(level = level, noAudio = noAudio, elapsed = elapsed, liveText = liveText)
            }

            if (state.repoTakes.isEmpty()) {
                if (recording) {
                    Spacer(Modifier.weight(1f))
                } else {
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center) {
                        Text(
                            "Tap the mic and talk, or type below. Every finished sentence becomes a take.",
                            color = CoderDim,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                    }
                }
            } else {
                LazyColumn(
                    Modifier.weight(1f).fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // Newest first: the take just spoken sits directly under the chips.
                    items(state.repoTakes.reversed(), key = { it.id }) { take ->
                        TakeRow(
                            take = take,
                            session = session,
                            onSend = { controller.sendRepoTake(take.id) },
                            onCue = { controller.cueRepoTake(take.id) },
                            onInterrupt = { controller.interruptRepoTake(take.id) },
                            onDrop = { controller.dropRepoTake(take.id) },
                        )
                    }
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MicOrb(recording = recording, onClick = onMic, trouble = noAudio)
                OutlinedTextField(
                    value = state.repoPromptDraft,
                    onValueChange = controller::setRepoPromptDraft,
                    placeholder = { Text("or type one…", color = CoderDim, fontSize = 12.sp) },
                    textStyle = TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                    singleLine = true,
                    modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                )
                PillButton(
                    text = "add",
                    selected = false,
                    onClick = { controller.addDraftTake() },
                    enabled = state.repoPromptDraft.isNotBlank(),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        noAudio -> "mic on · no audio is arriving — check the mic or the Bluetooth input"
                        recording -> "mic on · say the next one whenever"
                        else -> "mic off · tap to keep talking"
                    },
                    color = if (noAudio) CoderAmber else CoderDim,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                )
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) {
                    Text("Done", color = CoderDim, fontSize = 12.sp)
                }
            }
        }
    }
}

/** The agents the deck can hand a take to, in the order the chips show them. */
private val DeckAgents = AgentKind.offered

/**
 * The listening face of the deck: how loud, how long, and the newest words only.
 * Every part of it keeps its size while you talk, so the takes underneath never
 * move under a sentence that is still arriving.
 */
@Composable
private fun ListeningPanel(level: Float, noAudio: Boolean, elapsed: Long, liveText: String) {
    val accent = if (noAudio) CoderAmber else CoderPurple
    Surface(color = CoderPanelRaised, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LevelBars(level = level, tint = accent)
                Text(
                    if (noAudio) "no audio" else "listening",
                    color = accent,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                )
                if (noAudio) {
                    Text("the mic isn't delivering", color = CoderAmber, fontSize = 10.sp, fontFamily = Mono)
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "%d:%02d".format(elapsed / 60, elapsed % 60),
                    color = CoderDim,
                    fontSize = 10.sp,
                    fontFamily = Mono,
                )
            }
            // The newest words, never the whole take: the tail is what you are
            // still saying, and the committed sentences are in the takes below.
            val tail = liveText.lines().filter(String::isNotBlank).takeLast(3).joinToString("\n")
            Box(Modifier.fillMaxWidth().height(46.dp)) {
                Text(
                    tail.ifBlank { "say it — every finished sentence lands below as a take" },
                    color = if (tail.isBlank()) CoderDim else CoderPurple.copy(alpha = 0.95f),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontStyle = if (tail.isBlank()) FontStyle.Normal else FontStyle.Italic,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Seven bars, bottom-aligned, moving with the live input level. */
@Composable
private fun LevelBars(level: Float, tint: Color) {
    val clamped = level.coerceIn(0f, 1f)
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        repeat(7) { i ->
            // Uneven multipliers so the row reads as sound, not as a progress bar.
            val factor = 0.45f + ((i * 7) % 5) / 5f
            Box(
                Modifier
                    .width(3.dp)
                    .height((3 + clamped * 22f * factor).dp)
                    .background(tint.copy(alpha = 0.8f), RoundedCornerShape(1.dp)),
            )
        }
    }
}

@Composable
private fun TakeRow(
    take: Take,
    session: DeckSession,
    onSend: () -> Unit,
    onCue: () -> Unit,
    onInterrupt: () -> Unit,
    onDrop: () -> Unit,
) {
    val open = take.state == TakeState.HELD
    Surface(
        color = if (open) CoderPanelRaised else CoderPanel,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                take.text,
                color = if (open) CoderText else CoderDim,
                fontSize = 13.sp,
                fontFamily = Mono,
                lineHeight = 18.sp,
                maxLines = 8,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (open) take.agent.short else "${take.agent.short} · ${take.state.label}",
                    color = if (open) CoderPurple else CoderDim,
                    fontSize = 9.sp,
                    fontFamily = Mono,
                )
                Spacer(Modifier.weight(1f))
                if (open) {
                    DeckButton(DeckAction.SEND.label, CoderGreen, PromptDeck.effect(DeckAction.SEND, session, take.agent), onSend)
                    DeckButton(DeckAction.CUE.label, CoderAmber, PromptDeck.effect(DeckAction.CUE, session, take.agent), onCue)
                    DeckButton(DeckAction.INTERRUPT.label, CoderRed, PromptDeck.effect(DeckAction.INTERRUPT, session, take.agent), onInterrupt)
                }
                DeckButton("×", CoderDim, if (open) "discard this take" else "remove it", onDrop)
            }
        }
    }
}

@Composable
private fun DeckButton(text: String, tint: androidx.compose.ui.graphics.Color, effect: String, onClick: () -> Unit) {
    Surface(
        color = tint.copy(alpha = 0.12f),
        contentColor = tint,
        shape = RoundedCornerShape(6.dp),
        onClick = onClick,
        modifier = Modifier.semantics { contentDescription = "$text — $effect" },
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            fontSize = 10.sp,
            fontFamily = Mono,
            maxLines = 1,
        )
    }
}
