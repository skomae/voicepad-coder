@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.voicepad.app.ui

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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voicepad.app.coder.CoderController
import com.voicepad.app.coder.Provider

private val DeepSeekModels = listOf("deepseek-flash", "deepseek-chat", "deepseek-reasoner")

/**
 * First run: one screen, not a wizard. Each capability is a row the user can
 * grant or leave off, stated precisely. Skip leaves the defaults; every row is
 * reachable later in Settings. Nothing here asks Android for a permission at
 * launch — Shizuku/Accessibility grants are only requested when the user turns
 * the row on and taps the enable action.
 */
@Composable
fun OnboardingScreen(
    controller: CoderController,
    state: CoderController.UiState,
) {
    var caps by remember { mutableStateOf(state.capabilities) }
    var token by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var model by remember { mutableStateOf(state.agent.model.ifBlank { Provider.DEEPSEEK.defaultModel }) }
    var modelMenu by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) controller.pickWorkspace(uri)
    }

    Box(Modifier.fillMaxSize().background(CoderInk)) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
        ) {
            Text("VoicePad Coder", color = CoderText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "what the on-device agent may use. Each row is independent; nothing is requested until you turn it on.",
                color = CoderDim,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            Spacer(Modifier.height(16.dp))

            CapabilityRow(
                title = "screen control",
                detail = "AccessibilityService · canPerformGestures · canRetrieveWindowContent",
                checked = caps.screenControl,
                onToggle = { caps = caps.copy(screenControl = it) },
            )
            CapabilityRow(
                title = "screen capture",
                detail = "takeScreenshot",
                checked = caps.screenCapture,
                onToggle = { caps = caps.copy(screenCapture = it) },
            )
            CapabilityRow(
                title = "install packages",
                detail = "Shizuku · uid 2000",
                checked = caps.install,
                onToggle = { caps = caps.copy(install = it) },
            )

            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = CoderLine)

            // GitHub: off until a token is pasted.
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("GitHub", color = CoderText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("repo scope", color = CoderDim, fontSize = 11.sp, fontFamily = Mono)
                    }
                    Switch(checked = caps.github, onCheckedChange = { caps = caps.copy(github = it) })
                }
                if (caps.github) {
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text(if (state.hasToken) "replace token" else "token", color = CoderDim) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Text(
                        "scopes: repo + workflow (read/write), or the fine-grained equivalents",
                        color = CoderDim,
                        fontSize = 9.sp,
                        fontFamily = Mono,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = CoderLine)

            // Provider spend: off until a key is pasted; test reports ok / verbatim error.
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("provider spend", color = CoderText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("deepseek · $model", color = CoderDim, fontSize = 11.sp, fontFamily = Mono)
                    }
                    Switch(checked = caps.provider, onCheckedChange = { caps = caps.copy(provider = it) })
                }
                if (caps.provider) {
                    OutlinedTextField(
                        value = key,
                        onValueChange = { key = it; testResult = null },
                        label = { Text(if (state.hasApiKey) "replace key" else "key", color = CoderDim) },
                        singleLine = true,
                        textStyle = androidx.compose.ui.text.TextStyle(color = CoderText, fontSize = 12.sp, fontFamily = Mono),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        Box {
                            TextButton(onClick = { modelMenu = true }) {
                                Text(model, color = CoderPurple, fontSize = 12.sp, fontFamily = Mono)
                                Icon(Icons.Default.ArrowDropDown, null, tint = CoderDim)
                            }
                            DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                                DeepSeekModels.forEach { m ->
                                    DropdownMenuItem(
                                        text = { Text(m, fontFamily = Mono) },
                                        onClick = { modelMenu = false; model = m; testResult = null },
                                    )
                                }
                            }
                        }
                        PillButton(
                            text = if (testing) "testing…" else "test",
                            selected = true,
                            enabled = !testing,
                            onClick = {
                                if (key.isBlank() && !state.hasApiKey) {
                                    testResult = "paste a key first"
                                    return@PillButton
                                }
                                testing = true
                                val effectiveKey = if (key.isBlank()) null else key
                                // With no key pasted but a stored one, ask the controller to use it.
                                if (effectiveKey == null) {
                                    controller.testStoredProvider(Provider.DEEPSEEK, model) { r -> testing = false; testResult = r }
                                } else {
                                    controller.testProvider(Provider.DEEPSEEK, model, effectiveKey, "") { r -> testing = false; testResult = r }
                                }
                            },
                        )
                    }
                    testResult?.let {
                        Text(
                            it,
                            color = if (it == "ok") CoderGreen else CoderAmber,
                            fontSize = 11.sp,
                            fontFamily = Mono,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }

            HorizontalDivider(Modifier.padding(vertical = 10.dp), color = CoderLine)

            // Workspace: default path, or pick via SAF.
            Column {
                Text("workspace", color = CoderText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(
                    state.workspacePath ?: "/sdcard/Documents/VoicePadCoder (default — pick a folder to confirm)",
                    color = CoderDim,
                    fontSize = 11.sp,
                    fontFamily = Mono,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (state.workspacePath == null) "Termux sees this folder, so it must be on-device storage." else "Projects, builds and installs live here.",
                        color = CoderDim,
                        fontSize = 10.sp,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { picker.launch(null) }) { Text("choose", color = CoderPurple, fontSize = 11.sp, fontFamily = Mono) }
                }
            }

            Spacer(Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                PillButton(
                    text = "Done",
                    selected = true,
                    onClick = {
                        controller.setCapabilities(caps)
                        if (token.isNotBlank()) controller.setToken(token)
                        if (key.isNotBlank()) controller.setApiKey(key)
                        if (model.isNotBlank()) controller.setAgent(state.agent.copy(provider = Provider.DEEPSEEK, model = model))
                        controller.completeOnboarding()
                    },
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        // Skip leaves defaults: capabilities off, no token/key saved.
                        controller.setCapabilities(caps)
                        controller.completeOnboarding()
                    },
                ) { Text("Skip", color = CoderDim, fontSize = 13.sp) }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun CapabilityRow(
    title: String,
    detail: String,
    checked: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = CoderText, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = CoderDim, fontSize = 10.sp, fontFamily = Mono, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Switch(checked = checked, onCheckedChange = onToggle)
    }
}
