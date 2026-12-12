package com.voicepad.app.coder

/**
 * The pure, Android-free half of draw-to-crop: recording a scribble as a list
 * of vector strokes (points, not pixels), then hit-testing each stroke's
 * bounding box against the accessibility UI tree (the one-node-per-line text
 * [PhoneControl.encodeTree] produces) to name what the user circled.
 *
 * Nothing here touches Android, so [ScribbleCaptureTest] runs it on the JVM
 * with no device. The overlay half (capturing the touch points and showing the
 * named result) lives in [HudOverlay].
 */
object ScribbleCapture {

    /** One point of a stroke, in the same screen space as the UI tree's bounds. */
    data class Point(val x: Float, val y: Float)

    /** A scribble stroke: the polyline the finger traced. */
    data class Stroke(val points: List<Point>) {
        /** The axis-aligned box enclosing the stroke, or null for an empty stroke. */
        val bounds: Bounds?
            get() {
                if (points.isEmpty()) return null
                var l = Float.MAX_VALUE
                var t = Float.MAX_VALUE
                var r = -Float.MAX_VALUE
                var b = -Float.MAX_VALUE
                for (p in points) {
                    if (p.x < l) l = p.x
                    if (p.y < t) t = p.y
                    if (p.x > r) r = p.x
                    if (p.y > b) b = p.y
                }
                return Bounds(l, t, r, b)
            }
    }

    /** An axis-aligned box, as the accessibility tree reports it (left,top,right,bottom). */
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun area(): Float = (right - left) * (bottom - top)

        fun intersects(other: Bounds): Boolean =
            left <= other.right && right >= other.left && top <= other.bottom && bottom >= other.top
    }

    /** One legible node of the UI tree, reduced for naming what was circled. */
    data class Element(
        val className: String,
        val resourceId: String?,
        val text: String?,
        val bounds: Bounds,
        val clickable: Boolean,
    )

    /** A stroke plus the element its box landed on (null when nothing was under it). */
    data class NamedStroke(val stroke: Stroke, val element: Element?)

    /**
     * Parses the "class | id | text | bounds | flags" lines of [PhoneControl.encodeTree]
     * back into [Element]s. Lines that do not carry a valid four-number bound are
     * skipped rather than erroring, so a partial or foreign tree never breaks naming.
     */
    fun parseTree(text: String): List<Element> {
        val out = ArrayList<Element>()
        for (line in text.lineSequence()) {
            if (line.isBlank()) continue
            // Split on the pipe and trim each field: the text field may itself
            // contain pipes (" | "), and an empty flag leaves a trailing " | "
            // that line.trim() would otherwise weld onto the bounds. The bounds
            // is the rightmost field that parses as four numbers, so it is found
            // by scanning from the right; text is everything between id and it.
            val parts = line.split('|').map { it.trim() }
            var boundsIndex = -1
            for (i in parts.indices.reversed()) {
                if (parseBounds(parts[i]) != null) {
                    boundsIndex = i
                    break
                }
            }
            if (boundsIndex < 2) continue
            val bounds = parseBounds(parts[boundsIndex]) ?: continue
            val flags = parts.getOrNull(boundsIndex + 1).orEmpty()
            val className = parts.firstOrNull().orEmpty()
            val id = parts.getOrNull(1)?.takeIf { it.isNotBlank() && it != "-" }
            val text = parts.subList(2, boundsIndex).joinToString(" | ").takeIf { it.isNotBlank() }
            out += Element(className, id, text, bounds, 'c' in flags)
        }
        return out
    }

    /** "1,2,3,4" -> Bounds(1,2,3,4); null when malformed. */
    fun parseBounds(raw: String): Bounds? {
        val parts = raw.split(',')
        if (parts.size != 4) return null
        val nums = parts.map { it.trim().toFloatOrNull() ?: return null }
        return Bounds(nums[0], nums[1], nums[2], nums[3])
    }

    /** Hit-tests every stroke, naming the element each stroke's box lands on. */
    fun nameStrokes(strokes: List<Stroke>, elements: List<Element>): List<NamedStroke> =
        strokes.map { stroke -> NamedStroke(stroke, stroke.bounds?.let { bestMatch(it, elements) }) }

    /**
     * The element to name for a box: among the elements the box intersects, the
     * smallest one that actually identifies itself — a resource-id first (it is
     * the most precise name), then text, then any node. A scribble usually
     * circles a specific control, and the smallest identified node is that
     * control, not the whole screen it sits on.
     */
    private fun bestMatch(box: Bounds, elements: List<Element>): Element? {
        val hits = elements.filter { it.bounds.intersects(box) }
        if (hits.isEmpty()) return null
        val withId = hits.filter { !it.resourceId.isNullOrBlank() }
        val withText = hits.filter { !it.text.isNullOrBlank() }
        val pool = when {
            withId.isNotEmpty() -> withId
            withText.isNotEmpty() -> withText
            else -> hits
        }
        return pool.minByOrNull { it.bounds.area() }
    }

    /**
     * The named result as the observation's transcript: one line per stroke —
     * class, resource-id and bounds for the circled element, or "nothing named"
     * with the stroke's own box when it landed on empty space.
     */
    fun describe(named: List<NamedStroke>): String =
        named.mapIndexed { i, ns ->
            val element = ns.element
            val strokeBox = ns.stroke.bounds
            when {
                element == null -> "stroke ${i + 1}: nothing named" + strokeBox?.let { " · ${fmt(it)}" }.orEmpty()
                else -> buildString {
                    append("stroke ${i + 1}: ").append(element.className.ifBlank { "?" })
                    append(" · ").append(element.resourceId ?: "-")
                    element.text?.takeIf { it.isNotBlank() }?.let { append(" · \"${it.take(40)}\"") }
                    append(" · ").append(fmt(element.bounds))
                }
            }
        }.joinToString("\n")

    private fun fmt(b: Bounds): String =
        "${b.left.roundInt()},${b.top.roundInt()},${b.right.roundInt()},${b.bottom.roundInt()}"

    private fun Float.roundInt(): Int = kotlin.math.round(this).toInt()
}
