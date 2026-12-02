package com.voicepad.app.glasses

import android.content.Context
import androidx.core.content.ContextCompat
import com.voicepad.app.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Puts text on a pair of Even Realities G1 glasses: five 40-column lines a page,
 * newest page only, written when it changes. Used for the agent's output while
 * a project is vibing — the phone can stay in a pocket.
 */
class GlassesController(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val link: GlassesLink = BasisGlassesLink(context, scope)

    val status: StateFlow<GlassesStatus> = link.status

    private var job: Job? = null
    private var sent: List<String>? = null

    fun needsPermission(): Boolean = !BasisGlassesLink.hasPermission(context)

    fun permissions(): Array<String> = BasisGlassesLink.permissions()

    fun hasBluetoothPermission(): Boolean = BasisGlassesLink.hasPermission(context)

    /** Shows [text] on the glasses, connecting them if they aren't already. */
    fun show(text: String) {
        val page = pages(text).firstOrNull() ?: return
        if (page == sent) return
        job?.cancel()
        job = scope.launch {
            AppLog.i("glasses", "show · ${page.firstOrNull().orEmpty()}")
            link.connect()
            val shown = link.show(page)
            if (!shown) AppLog.w("glasses", "page not shown · ${link.status.value}")
            if (shown) sent = page
        }
    }

    fun retry() = link.connect()

    /** Leaves the glasses on their own idle screen. */
    fun stop() {
        job?.cancel()
        job = null
        sent = null
        scope.launch {
            link.clear()
            link.close()
        }
    }

    companion object {
        const val COLUMNS = 40
        const val LINES = 5

        /** The last [LINES] wrapped lines of [text], as one page. */
        fun pages(text: String): List<List<String>> {
            val lines = text.lineSequence()
                .flatMap { wrap(it, COLUMNS) }
                .filter { it.isNotBlank() }
                .toList()
            if (lines.isEmpty()) return emptyList()
            return listOf(lines.takeLast(LINES))
        }

        /** Display columns [text] takes (CJK counts as two). */
        fun width(text: String): Int = text.sumOf { c ->
            if (Character.isIdeographic(c.code) || c.code in 0x1F300..0x1FAFF) 2 else 1
        }

        /** Wraps one line to [columns] display columns (CJK counts as two). */
        fun wrap(text: String, columns: Int = COLUMNS): List<String> {
            if (text.isEmpty()) return listOf("")
            val out = ArrayList<String>()
            val line = StringBuilder()
            var width = 0
            for (c in text) {
                val w = if (Character.isIdeographic(c.code) || c.code in 0x1F300..0x1FAFF) 2 else 1
                if (width + w > columns) {
                    out += line.toString()
                    line.setLength(0)
                    width = 0
                }
                line.append(c)
                width += w
            }
            if (line.isNotEmpty()) out += line.toString()
            return out
        }
    }
}
