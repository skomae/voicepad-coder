package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The pure, Android-free parts of phone control: the one-node-per-line tree
 * encoding, the tap/swipe spec parsing, the screenshot save/PNG check, and —
 * since it is the only test file this task owns — the shape of the `vpc`
 * Termux wrapper and its wiring into the session-start script.
 */
class PhoneControlTest {

    // region Node encoding

    @Test fun nodeLineStripsPackageAndPadsFlags() {
        val line = PhoneControl.encodeNode(
            PhoneControl.Node(
                className = "android.widget.Button",
                resourceId = "com.voicepad.coder:id/ok_btn",
                text = "  OK  ",
                bounds = "0,0,100,40",
                clickable = true,
                editable = false,
            ),
        )
        assertEquals("Button | ok_btn | OK | 0,0,100,40 | c", line)
    }

    @Test fun missingFieldsBecomePlaceholders() {
        val line = PhoneControl.encodeNode(
            PhoneControl.Node(className = null, resourceId = null, text = null, bounds = "1,2,3,4", clickable = false, editable = false),
        )
        assertEquals(" | - |  | 1,2,3,4 | ", line)
    }

    @Test fun textIsFlattenedAndTruncated() {
        val long = "a\nb\nc" + "x".repeat(200)
        val line = PhoneControl.encodeNode(
            PhoneControl.Node(className = "EditText", resourceId = "id/f", text = long, bounds = "0,0,1,1", clickable = false, editable = true),
        )
        val text = line.split(" | ")[2]
        assertTrue(text, !text.contains('\n'))
        assertTrue(text, text.length <= 80)
        assertTrue(line.endsWith(" | e"))
    }

    @Test fun treeIsOneLinePerNode() {
        val tree = PhoneControl.encodeTree(
            listOf(
                PhoneControl.Node("A", "a", "one", "0,0,1,1", false, false),
                PhoneControl.Node("B", "b", "two", "2,2,3,3", true, false),
            ),
        )
        assertEquals(2, tree.split("\n").size)
        assertTrue(tree.contains(" | one |"))
        assertTrue(tree.contains(" | two |"))
    }

    // endregion

    // region Gesture specs

    @Test fun tapParsesFloats() {
        val (spec, err) = PhoneControl.parseTap("12.5", "300")
        assertNull(err)
        assertNotNull(spec)
        assertEquals(12.5f, spec!!.x)
        assertEquals(300f, spec.y)
    }

    @Test fun tapRejectsGarbage() {
        assertNotNull(PhoneControl.parseTap("x", "300").second)
        assertNotNull(PhoneControl.parseTap("1", null).second)
        assertNotNull(PhoneControl.parseTap("-1", "0").second)
    }

    @Test fun swipeDefaultsAndClampsDuration() {
        val (spec, err) = PhoneControl.parseSwipe("0", "0", "100", "200", null)
        assertNull(err)
        assertEquals(PhoneControl.DEFAULT_SWIPE_MS, spec!!.ms)

        val (clamped, _) = PhoneControl.parseSwipe("0", "0", "1", "1", "99999")
        assertEquals(10_000L, clamped!!.ms)

        assertNotNull(PhoneControl.parseSwipe("0", "0", "1", "bad", null).second)
    }

    // endregion

    // region Screenshot save

    @Test fun shotNameSortsByTime() {
        val name = PhoneControl.shotName(1_700_000_000_000L)
        assertTrue(name, name.startsWith("shot-"))
        assertTrue(name, name.endsWith(".png"))
        // A later time yields a name that sorts after an earlier one.
        assertTrue(PhoneControl.shotName(2_000_000_000_000L) > PhoneControl.shotName(1_000_000_000_000L))
    }

    @Test fun savePngWritesAndVerifies() {
        val dir = File(System.getProperty("java.io.tmpdir"), "vpc-png-test-${System.nanoTime()}")
        try {
            val target = File(dir, "nested/shot.png")
            val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)
            assertTrue(PhoneControl.savePng(bytes, target))
            assertTrue(target.isFile)
            assertTrue(PhoneControl.isPng(bytes))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun isPngRejectsNonPngBytes() {
        assertFalse(PhoneControl.isPng(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        assertFalse(PhoneControl.isPng(byteArrayOf(0x89.toByte(), 0x50, 0x4E)))
        assertFalse(PhoneControl.isPng(ByteArray(0)))
    }

    // endregion

    // region vpc wrapper + session wiring

    @Test fun vpcScriptInstallsTheCurlWrapper() {
        val script = TermuxBridge.vpcScript()
        assertTrue(script, script.contains("HOME/.termux/bin"))
        assertTrue(script, script.contains("VPC_DIR/vpc"))
        assertTrue(script, script.contains("chmod 755"))
        assertTrue(script, script.contains("curl -s"))
        assertTrue(script, script.contains("http://127.0.0.1:8790"))
        assertTrue(script, script.contains("data-urlencode"))
        assertTrue(script, script.contains("tap?x="))
        assertTrue(script, script.contains("swipe?x1="))
        assertTrue(script, script.contains("/ui"))
        assertTrue(script, script.contains("/shot"))
        assertTrue(script, script.contains("/state"))
        assertTrue(script, script.contains("/key?k="))
        assertTrue(script, script.contains("/launch?pkg="))
    }

    @Test fun vpcToolListNamesEveryVerb() {
        val blurb = TermuxBridge.vpcToolList()
        for (word in listOf("vpc ui", "vpc shot", "vpc tap", "vpc swipe", "vpc text", "vpc key", "vpc launch", "vpc state")) {
            assertTrue("missing $word", blurb.contains(word))
        }
    }

    @Test fun sessionStartInstallsVpcAndPrependsTheToolList() {
        val shared = "/storage/emulated/0/Documents/VoicePadCoder"
        val settings = AgentSettings(kind = AgentKind.PI, provider = Provider.DEEPSEEK, model = "deepseek-chat")
        val script = TermuxBridge.scriptSessionStart(shared, "notes", settings, "sk-test")

        // The wrapper is installed before the tmux session is created.
        assertTrue(script, script.contains("HOME/.termux/bin"))
        assertTrue(script, script.contains("VPC_DIR/vpc"))
        assertTrue(script, script.contains("curl -s"))
        // The tool list is prepended to the direction (the system-prompt appendix).
        assertTrue(script, script.contains(".direction.vpc"))
        assertTrue(script, script.contains("You can drive the phone with the `vpc` command"))
        assertTrue(script.indexOf("VPC_DIR/vpc") < script.indexOf("tmux new-session"))
    }

    // endregion
}
