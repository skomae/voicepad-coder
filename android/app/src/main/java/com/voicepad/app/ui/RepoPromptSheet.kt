@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.coder.CoderController

/**
 * Prompt against a repo: one place for the words, spoken or typed.
 *
 * The mic is already recording when this appears (the screen starts it as the
 * sheet opens), so the first thing that happens is you talking. Its transcript
 * lands in the same field you can type or paste into, so if speaking doesn't
 * work — no mic, noisy room, a long prompt from somewhere else — the field is
 * right there. Send hands the whole text to the agent in that repo.
 */
@Composable
internal fun RepoPromptSheet(
    controller: CoderController,
    state: CoderController.UiState,
    recording: Boolean,
    liveText: String,
    onMic: () -> Unit,
    onSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fullName = state.repoPromptFor ?: return
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = CoderPanel, sheetState = sheetState) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.86f).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("prompt against")
                Spacer(Modifier.width(8.dp))
                MonoLine(fullName, size = 10, color = CoderPurple, maxLines = 1)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDismiss, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, "Close the prompt", tint = CoderDim, modifier = Modifier.size(15.dp))
                }
            }
            Text(
                if (recording) "Listening — say what to do. Tap the mic to stop and keep the words."
                else "Tap the mic to speak, or type and paste below.",
                color = if (recording) CoderPurple else CoderDim,
                fontSize = 11.sp,
                lineHeight = 15.sp,
            )
            OutlinedTextField(
                value = state.repoPromptDraft,
                onValueChange = controller::setRepoPromptDraft,
                placeholder = { Text("what should change in ${fullName}?", color = CoderDim, fontSize = 12.sp) },
                textStyle = TextStyle(color = CoderText, fontSize = 13.sp, fontFamily = Mono, lineHeight = 18.sp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp).weight(1f),
            )
            if (recording && liveText.isNotBlank()) {
                Text(
                    liveText,
                    color = CoderPurple.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontStyle = FontStyle.Italic,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MicOrb(recording = recording, onClick = onMic)
                PillButton(
                    text = "Send to agent",
                    selected = true,
                    onClick = onSend,
                    // What the mic has heard so far counts: you can send without
                    // stopping it first.
                    enabled = (state.repoPromptDraft.isNotBlank() || (recording && liveText.isNotBlank())) && state.busy == null,
                )
                TextButton(onClick = onDismiss) {
                    Text("Cancel", color = CoderDim, fontSize = 12.sp)
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
