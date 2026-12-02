package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The parts of [ScreenCapture] that don't need Android: shell quoting for the
 * `sh -c` command and the PNG check that keeps a bogus file from being
 * reported as a screenshot. Both are pure JVM code.
 */
class ScreenCapturePathsTest {

    @Test fun plainPathsAreSingleQuoted() {
        assertEquals("'/sdcard/a.png'", screenCaptureShellQuote("/sdcard/a.png"))
        assertEquals("'/data/user/0/com.voicepad.app/files/shot.png'", screenCaptureShellQuote("/data/user/0/com.voicepad.app/files/shot.png"))
    }

    @Test fun spacesAreSafeInsideSingleQuotes() {
        val quoted = screenCaptureShellQuote("/sdcard/My Screenshots/shot 1.png")
        assertEquals("'/sdcard/My Screenshots/shot 1.png'", quoted)
        assertTrue(quoted.startsWith("'") && quoted.endsWith("'"))
    }

    @Test fun embeddedQuotesAreEscaped() {
        val quoted = screenCaptureShellQuote("/sdcard/it's.png")
        assertEquals("'/sdcard/it'\\''s.png'", quoted)
        // Every quote is closed: the payload never escapes single-quote context
        // (five quote chars: the pair around the payload plus '\'').
        assertEquals(5, quoted.count { it == '\'' })
    }

    @Test fun shellMetacharactersSurviveQuoting() {
        val quoted = screenCaptureShellQuote("/tmp/a; rm -rf /; \$(id).png")
        assertTrue(quoted.startsWith("'"))
        assertTrue(quoted.endsWith("'"))
        // The dangerous characters sit inside the quotes, not in the command.
        assertTrue(quoted.contains("; rm -rf /;"))
    }

    @Test fun pngSignatureIsRecognised() {
        val dir = File(System.getProperty("java.io.tmpdir"), "voicepad-capture-test-${System.nanoTime()}")
        assertTrue(dir.mkdirs())
        try {
            val valid = File(dir, "shot.png")
            valid.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01))
            assertTrue(screenCaptureIsPng(valid))
            assertTrue(valid.length() > 8)

            val jpeg = File(dir, "shot.jpg")
            jpeg.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 0, 0, 0))
            assertFalse(screenCaptureIsPng(jpeg))

            val truncated = File(dir, "short.png")
            truncated.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E))
            assertFalse(screenCaptureIsPng(truncated))

            val empty = File(dir, "empty.png")
            empty.writeBytes(ByteArray(0))
            assertFalse(screenCaptureIsPng(empty))

            assertFalse(screenCaptureIsPng(File(dir, "missing.png")))
            assertFalse(screenCaptureIsPng(dir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
