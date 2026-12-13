package com.voicepad.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.voicepad.app.transmit.SinkStatus
import com.voicepad.app.ui.CoderScreen
import com.voicepad.app.ui.CrashReportDialog
import com.voicepad.app.ui.LocalTypeOnKeyboard
import com.voicepad.app.ui.VoicePadScreen
import com.voicepad.app.ui.VoicePadTheme
import com.voicepad.app.ui.isDark

class MainActivity : ComponentActivity() {
    private val app get() = application as VoicePadApplication
    private val controller get() = app.controller
    private val coder get() = app.coder
    private var askedForPermission = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // If the mic was denied, this surfaces an explanation in the UI. The
        // coder never auto-records; only the notes screen does.
        controller.appBecameActive(autoRecord = !coder.state.value.visible)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by controller.state.collectAsStateWithLifecycle()
            val coderState by coder.state.collectAsStateWithLifecycle()
            val dark = state.themeMode.isDark()
            // Status/navigation bar icons follow the app's theme, not the phone's.
            LaunchedEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                    navigationBarStyle = if (dark) SystemBarStyle.dark(Color.TRANSPARENT)
                    else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
                )
            }
            VoicePadTheme(state.themeMode) {
                CrashReportDialog()
                val connected = state.transmitStatus == SinkStatus.CONNECTED
                val typeOnKeyboard: ((String) -> Unit)? =
                    remember(connected) { if (connected) controller::typeText else null }
                CompositionLocalProvider(LocalTypeOnKeyboard provides typeOnKeyboard) {
                    LaunchedEffect(coderState.visible) {
                        // Auto-copy on finish only applies while the transcript view is up.
                        controller.setTranscriptVisible(!coderState.visible)
                    }
                    if (coderState.visible) {
                        CoderScreen(
                            controller = coder,
                            latestNote = controller.latestTranscript(),
                            onBack = { finish() },
                            onOpenNotes = coder::close,
                            onShowOnGlasses = { text -> app.glasses.show(text) },
                            speech = controller,
                        )
                    } else {
                        VoicePadScreen(controller, coder)
                        // The embedded VoicePad is a view inside the coder, not the
                        // app's root: Back always returns to the coder. Registered
                        // after the screen so it wins over its own handlers (search);
                        // sheets and dialogs are windows and still close first.
                        BackHandler { coder.open() }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Auto-record belongs to the notes screen only: when the coder is the
        // screen on top, just make sure the engine is ready for the coder's mic.
        if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
            controller.appBecameActive(autoRecord = !coder.state.value.visible)
        } else if (!askedForPermission) {
            // Ask once per launch; the permission dialog itself pauses and
            // resumes the activity.
            askedForPermission = true
            val wanted = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            }
            permissionLauncher.launch(wanted.toTypedArray())
        }
    }

    private fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
