package com.voicepad.app.coder

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The pure, Android-free half of phone control: encoding the window tree into
 * one compact line per node, parsing tap/swipe specs out of HTTP query
 * strings, and saving screenshot PNGs. The JVM unit tests (PhoneControlTest)
 * exercise exactly this, with no device attached.
 *
 * The Android-specific half lives in [CoderAccessibilityService]; the service
 * publishes itself into [service] when it connects, so [CoderHostService] can
 * forward loopback HTTP requests to it.
 */
object PhoneControl {

    /** The live accessibility service, published when it connects; null when off. */
    @Volatile
    var service: CoderAccessibilityService? = null

    // region UI tree encoding

    /** One node of the window tree, reduced to its legible parts. */
    data class Node(
        val className: String?,
        val resourceId: String?,
        val text: String?,
        val bounds: String,
        val clickable: Boolean,
        val editable: Boolean,
    )

    /**
     * One line per node, for `vpc ui`. Compact but grep-able: class (no
     * package), resource-id (no package prefix), text truncated and flattened,
     * bounds, and the clickable/editable flags the agent cares about.
     */
    fun encodeNode(node: Node): String {
        val cls = (node.className ?: "").substringAfterLast('.')
        val id = (node.resourceId ?: "").substringAfterLast('/').ifBlank { "-" }
        val text = (node.text ?: "")
            .replace('\n', ' ')
            .replace('\r', ' ')
            .trim()
            .take(TEXT_LIMIT)
        val flags = buildString {
            if (node.clickable) append('c')
            if (node.editable) append('e')
        }
        return listOf(cls, id, text, node.bounds, flags).joinToString(" | ")
    }

    /** The whole tree as newline-separated lines, root first. */
    fun encodeTree(nodes: List<Node>): String = nodes.joinToString("\n") { encodeNode(it) }

    private const val TEXT_LIMIT = 80

    // endregion

    // region Gesture specs

    data class TapSpec(val x: Float, val y: Float)

    data class SwipeSpec(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val ms: Long)

    /** Parses the /tap query. Null spec plus a reason when malformed. */
    fun parseTap(x: String?, y: String?): Pair<TapSpec?, String?> {
        val fx = x?.toFloatOrNull() ?: return null to "bad x"
        val fy = y?.toFloatOrNull() ?: return null to "bad y"
        if (fx < 0f || fy < 0f) return null to "coordinates must be non-negative"
        return TapSpec(fx, fy) to null
    }

    /** Parses the /swipe query; `ms` defaults to [DEFAULT_SWIPE_MS] and is clamped. */
    fun parseSwipe(x1: String?, y1: String?, x2: String?, y2: String?, ms: String?): Pair<SwipeSpec?, String?> {
        val fx1 = x1?.toFloatOrNull() ?: return null to "bad x1"
        val fy1 = y1?.toFloatOrNull() ?: return null to "bad y1"
        val fx2 = x2?.toFloatOrNull() ?: return null to "bad x2"
        val fy2 = y2?.toFloatOrNull() ?: return null to "bad y2"
        val duration = ms?.toLongOrNull()?.coerceIn(1L, 10_000L) ?: DEFAULT_SWIPE_MS
        if (listOf(fx1, fy1, fx2, fy2).any { it < 0f }) return null to "coordinates must be non-negative"
        return SwipeSpec(fx1, fy1, fx2, fy2, duration) to null
    }

    const val DEFAULT_SWIPE_MS = 300L

    // endregion

    // region Screenshot save

    /** "shot-20261127-123456.png" — a name that sorts by time. */
    fun shotName(at: Long = System.currentTimeMillis()): String =
        "shot-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(at)) + ".png"

    /** Writes PNG bytes to [target] (parents created, an existing file replaced). */
    fun savePng(bytes: ByteArray, target: File): Boolean = runCatching {
        target.parentFile?.takeIf { !it.exists() }?.mkdirs()
        target.writeBytes(bytes)
        isPng(bytes)
    }.getOrDefault(false)

    /** True when [bytes] start with the 8-byte PNG signature. */
    fun isPng(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_SIGNATURE.size) return false
        for (i in PNG_SIGNATURE.indices) if (bytes[i] != PNG_SIGNATURE[i]) return false
        return true
    }

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
    )

    // endregion
}
