package com.voicepad.app.coder

import android.content.Context
import android.media.MediaRecorder
import com.voicepad.app.audio.AudioRecorder
import java.io.File

/**
 * Push-to-talk microphone for the observe HUD widget. The mic is held only
 * while the user is actually talking: [start] opens a short capture, [stop]
 * returns the 16 kHz mono samples and releases the microphone immediately.
 * Nothing here listens in the background between comments — explicit control
 * only.
 */
class ObserveMic(private val context: Context) {

    private val recorder = AudioRecorder()
    private var file: File? = null

    val isRecording: Boolean get() = recorder.isRunning
    val level: Float get() = recorder.level

    fun start(): Boolean {
        if (recorder.isRunning) return true
        val target = File(context.cacheDir, "observe-comment-${System.currentTimeMillis()}.wav")
        return try {
            recorder.start(target, null, MediaRecorder.AudioSource.VOICE_RECOGNITION)
            file = target
            true
        } catch (t: Throwable) {
            android.util.Log.w("ObserveMic", "start failed: ${t.message}")
            false
        }
    }

    /** Stops the capture and returns everything recorded (empty if too short to be speech). */
    fun stop(): FloatArray {
        val samples = if (recorder.isRunning) recorder.samples(0, recorder.sampleCount) else FloatArray(0)
        recorder.stop()
        file?.delete()
        file = null
        return samples
    }

    fun cancel() {
        recorder.stop()
        file?.delete()
        file = null
    }
}
