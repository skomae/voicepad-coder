package com.voicepad.app.coder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pure, Android-free half of draw-to-crop: vector stroke capture plus the
 * hit-test that names what a scribble circled. No device, no Compose — the
 * tree text comes straight from [PhoneControl.encodeNode]'s format.
 */
class ScribbleCaptureTest {

    private fun element(cls: String, id: String?, text: String?, b: String, clickable: Boolean = true) =
        ScribbleCapture.Element(cls, id, text, ScribbleCapture.parseBounds(b)!!, clickable)

    private fun stroke(vararg xy: Float) =
        ScribbleCapture.Stroke(xy.toList().chunked(2).map { ScribbleCapture.Point(it[0], it[1]) })

    // region Tree parsing

    @Test fun parsesTheEncodeNodeFormat() {
        val tree = PhoneControl.encodeTree(
            listOf(
                PhoneControl.Node("android.widget.Button", "com.x:id/ok", "OK", "0,0,100,40", true, false),
                PhoneControl.Node("android.widget.EditText", null, "type here", "0,50,200,90", false, true),
            ),
        )
        val elements = ScribbleCapture.parseTree(tree)
        assertEquals(2, elements.size)

        val button = elements[0]
        assertEquals("Button", button.className)
        assertEquals("ok", button.resourceId)
        assertEquals("OK", button.text)
        assertTrue(button.clickable)
        assertEquals(100f, button.bounds.right)

        val edit = elements[1]
        assertNull(edit.resourceId)
        assertFalse(edit.clickable)
        assertEquals("EditText", edit.className)
    }

    @Test fun textFieldSurvivesEmbeddedPipes() {
        // text = "a | b" must round-trip, not split the line apart.
        val line = PhoneControl.encodeNode(
            PhoneControl.Node("TextView", "id/label", "a | b", "0,0,50,50", false, false),
        )
        val element = ScribbleCapture.parseTree(line).single()
        assertEquals("a | b", element.text)
        assertEquals(50f, element.bounds.bottom)
    }

    @Test fun malformedBoundsAreSkippedNotThrown() {
        val tree = "Button | ok | OK | 0,0,100,40 | c\nButton | - |  | broken | c\n"
        val elements = ScribbleCapture.parseTree(tree)
        assertEquals(1, elements.size)
    }

    @Test fun parseBoundsRejectsGarbage() {
        assertNull(ScribbleCapture.parseBounds("1,2,3"))
        assertNull(ScribbleCapture.parseBounds("a,b,c,d"))
        assertNull(ScribbleCapture.parseBounds(""))
    }

    // endregion

    // region Hit-testing

    @Test fun namesTheSmallestNamedElementUnderTheBox() {
        val elements = listOf(
            element("LinearLayout", null, null, "0,0,400,800"),
            element("Button", "save_btn", "Save", "100,300,200,360"),
            element("TextView", null, "Save", "110,310,190,350"), // inside the button, smaller
        )
        val named = ScribbleCapture.nameStrokes(
            listOf(stroke(120f, 320f, 180f, 340f)),
            elements,
        ).single()
        assertEquals("save_btn", named.element?.resourceId)
    }

    @Test fun prefersIdentityOverMereSize() {
        // A slightly larger element with an id beats a smaller anonymous one.
        val elements = listOf(
            element("FrameLayout", null, null, "98,298,202,362"),
            element("Button", "go_btn", "Go", "100,300,200,360"),
        )
        val named = ScribbleCapture.nameStrokes(
            listOf(stroke(110f, 310f, 190f, 350f)),
            elements,
        ).single()
        assertEquals("go_btn", named.element?.resourceId)
    }

    @Test fun strokeOverEmptySpaceNamesNothing() {
        val elements = listOf(element("Button", "a", "A", "0,0,100,100"))
        val named = ScribbleCapture.nameStrokes(
            listOf(stroke(500f, 500f, 600f, 600f)),
            elements,
        ).single()
        assertNull(named.element)
    }

    @Test fun eachStrokeIsNamedIndependently() {
        val elements = listOf(
            element("Button", "a", "A", "0,0,100,100"),
            element("Button", "b", "B", "200,200,300,300"),
        )
        val named = ScribbleCapture.nameStrokes(
            listOf(stroke(10f, 10f, 50f, 50f), stroke(210f, 210f, 250f, 250f)),
            elements,
        )
        assertEquals(listOf("a", "b"), named.map { it.element?.resourceId })
    }

    // endregion

    // region Stroke geometry + transcript

    @Test fun strokeBoundsEncloseAllPoints() {
        val box = stroke(10f, 20f, 30f, 5f, 15f, 40f).bounds!!
        assertEquals(10f, box.left)
        assertEquals(5f, box.top)
        assertEquals(30f, box.right)
        assertEquals(40f, box.bottom)
    }

    @Test fun emptyStrokeHasNoBounds() {
        assertNull(ScribbleCapture.Stroke(emptyList()).bounds)
    }

    @Test fun describeNamesClassIdAndBounds() {
        val elements = listOf(element("Button", "save_btn", "Save", "100,300,200,360"))
        val named = ScribbleCapture.nameStrokes(listOf(stroke(120f, 320f, 180f, 340f)), elements)
        val text = ScribbleCapture.describe(named)
        assertTrue(text, text.contains("Button"))
        assertTrue(text, text.contains("save_btn"))
        assertTrue(text, text.contains("100,300,200,360"))
    }

    @Test fun describeMarksUnnamedStrokes() {
        val named = ScribbleCapture.nameStrokes(listOf(stroke(500f, 500f, 600f, 600f)), emptyList())
        assertTrue(ScribbleCapture.describe(named).contains("nothing named"))
    }

    // endregion
}
