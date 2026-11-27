package com.voicepad.app.coder

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The phone-control AccessibilityService. It publishes itself into
 * [PhoneControl.service] so [CoderHostService] can forward loopback HTTP
 * requests to it, and exposes one method per action (uiTree, tap, swipe,
 * text, key, launch, shot, state). Every action returns a plain string —
 * "ok", "blocked: <why>", or "ERR: <why>" — and never throws, so the HTTP
 * layer can hand the string straight back to the caller.
 */
class CoderAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        PhoneControl.service = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (PhoneControl.service === this) PhoneControl.service = null
        super.onDestroy()
    }

    // region Actions

    /** The window tree as compact one-node-per-line text, or "no-root". */
    fun uiTree(): String = onMain {
        runCatching {
            // A popup (bottom sheet, dialog) is often the "active" window and can
            // report no root; fall back to the first window that has one, so the
            // tree reflects the app underneath rather than a blank overlay.
            val root = rootInActiveWindow
                ?: windows.firstOrNull { it.root != null }?.root
                ?: return@runCatching "no-root"
            val nodes = ArrayList<PhoneControl.Node>()
            collect(root, nodes)
            PhoneControl.encodeTree(nodes)
        }.getOrElse { "ERR: ${it.message ?: it.javaClass.simpleName}" }
    }

    private fun collect(node: AccessibilityNodeInfo, out: MutableList<PhoneControl.Node>) {
        val b = Rect()
        node.getBoundsInScreen(b)
        out += PhoneControl.Node(
            className = node.className?.toString(),
            resourceId = node.viewIdResourceName,
            text = node.text?.toString(),
            bounds = "${b.left},${b.top},${b.right},${b.bottom}",
            clickable = node.isClickable,
            editable = node.isEditable,
        )
        for (i in 0 until node.childCount) node.getChild(i)?.let { collect(it, out) }
    }

    fun tap(x: String?, y: String?): String = onMain {
        val (spec, err) = PhoneControl.parseTap(x, y)
        if (spec == null) {
            "ERR: $err"
        } else {
            val result = dispatchGesture(tapStroke(spec))
            if (result == "ok") HudGestureFeed.tap(spec.x, spec.y)
            result
        }
    }

    fun swipe(x1: String?, y1: String?, x2: String?, y2: String?, ms: String?): String = onMain {
        val (spec, err) = PhoneControl.parseSwipe(x1, y1, x2, y2, ms)
        if (spec == null) {
            "ERR: $err"
        } else {
            val result = dispatchGesture(swipeStroke(spec))
            if (result == "ok") HudGestureFeed.swipe(spec.x1, spec.y1, spec.x2, spec.y2)
            result
        }
    }

    /** Types [text] into the focused editable field via ACTION_SET_TEXT. */
    fun text(text: String): String = onMain {
        val node = findFocusedEditable() ?: return@onMain "blocked: no focused editable field"
        runCatching {
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok" else "blocked: set-text refused"
        }.getOrElse { "ERR: ${it.message ?: it.javaClass.simpleName}" }
    }

    /** back/home/recents/power via performGlobalAction; enter via a click on the focused node. */
    fun key(k: String): String = onMain {
        when (k) {
            "back" -> global(GLOBAL_ACTION_BACK)
            "home" -> global(GLOBAL_ACTION_HOME)
            "recents" -> global(GLOBAL_ACTION_RECENTS)
            "power" -> global(GLOBAL_ACTION_POWER_DIALOG)
            "enter" -> pressEnter()
            else -> "ERR: unknown key '$k'"
        }
    }

    private fun global(action: Int): String = runCatching {
        if (performGlobalAction(action)) "ok" else "blocked: action refused"
    }.getOrElse { "ERR: ${it.message ?: it.javaClass.simpleName}" }

    /** There is no global ENTER; clicking the focused node triggers a button or the IME action. */
    private fun pressEnter(): String = runCatching {
        val focused = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY)
        when {
            focused == null -> "blocked: no focused node"
            focused.isClickable ->
                if (focused.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "ok" else "blocked: click refused"
            else -> "blocked: focused node is not clickable"
        }
    }.getOrElse { "ERR: ${it.message ?: it.javaClass.simpleName}" }

    /** Launches the package's launcher activity, or reports why it can't. */
    fun launch(pkg: String): String {
        if (pkg.isBlank()) return "ERR: empty package"
        return runCatching {
            val intent = packageManager.getLaunchIntentForPackage(pkg)
                ?: return@runCatching "blocked: no launchable activity for $pkg"
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            "ok"
        }.getOrElse { "ERR: ${it.message ?: it.javaClass.simpleName}" }
    }

    /** One-line state for `vpc state`. */
    fun state(): String = "accessibility=on sdk=${Build.VERSION.SDK_INT}"

    /** Takes a screenshot (Android 11+) and saves it; replies with the file path. */
    fun shot(): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "blocked: screenshots need Android 11 (R)"
        }
        val latch = CountDownLatch(1)
        val holder = AtomicReference<String>("ERR: screenshot callback never fired")
        // Post the (async) call to main; the callback fires on the main executor,
        // and the server thread waits on the latch, so nothing deadlocks.
        mainHandler.post {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        holder.set(saveScreenshot(screenshot))
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        holder.set("ERR: takeScreenshot failed (code $errorCode)")
                        latch.countDown()
                    }
                })
            } catch (t: Throwable) {
                holder.set("ERR: ${t.message ?: t.javaClass.simpleName}")
                latch.countDown()
            }
        }
        runCatching { latch.await(8, TimeUnit.SECONDS) }
        return holder.get()
    }

    // endregion

    // region Internals

    private fun dispatchGesture(stroke: GestureDescription.StrokeDescription): String = runCatching {
        val desc = GestureDescription.Builder().addStroke(stroke).build()
        if (dispatchGesture(desc, null, null)) "ok" else "blocked: gesture refused"
    }.getOrElse { "ERR: ${it.message ?: it.javaClass.simpleName}" }

    private fun tapStroke(spec: PhoneControl.TapSpec): GestureDescription.StrokeDescription {
        val path = Path().apply { moveTo(spec.x, spec.y) }
        return GestureDescription.StrokeDescription(path, 0, TAP_MS)
    }

    private fun swipeStroke(spec: PhoneControl.SwipeSpec): GestureDescription.StrokeDescription {
        val path = Path().apply {
            moveTo(spec.x1, spec.y1)
            lineTo(spec.x2, spec.y2)
        }
        return GestureDescription.StrokeDescription(path, 0, spec.ms)
    }

    private fun findFocusedEditable(): AccessibilityNodeInfo? {
        val root = rootInActiveWindow ?: return null
        root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }?.let { return it }
        return findEditable(root)
    }

    private fun findEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { findEditable(it)?.let { f -> return f } }
        }
        return null
    }

    /**
     * Captures the foreground app and files the PNG at the workspace-relative
     * [rel] path (e.g. "notes/slug/shot-…png"). Returns [rel] on success, null
     * on any failure. This is the observe path: it frames whatever is in front
     * — the target app being observed — and needs no Shizuku.
     */
    fun screenshotToWorkspace(rel: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val ws = Workspace.saved(this) ?: return null
        val latch = CountDownLatch(1)
        val holder = AtomicReference<ByteArray?>(null)
        mainHandler.post {
            try {
                takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        holder.set(encodeScreenshot(screenshot))
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        android.util.Log.w("CoderAccessibilityService", "takeScreenshot failed (code $errorCode)")
                        latch.countDown()
                    }
                })
            } catch (t: Throwable) {
                android.util.Log.w("CoderAccessibilityService", "takeScreenshot threw: ${t.message}")
                latch.countDown()
            }
        }
        runCatching { latch.await(8, TimeUnit.SECONDS) }
        val bytes = holder.get() ?: return null
        return if (ws.write(rel, bytes)) rel else null
    }

    private fun encodeScreenshot(s: ScreenshotResult): ByteArray? {
        val buffer = hardwareBufferOf(s) ?: return null
        return runCatching {
            val wrapped = Bitmap.wrapHardwareBuffer(buffer, s.colorSpace)
            val software = wrapped?.copy(Bitmap.Config.ARGB_8888, false) ?: return@runCatching null
            val out = ByteArrayOutputStream()
            software.compress(Bitmap.CompressFormat.PNG, 100, out)
            val bytes = out.toByteArray()
            if (!PhoneControl.isPng(bytes)) null else bytes
        }.getOrNull()
    }

    private fun saveScreenshot(s: ScreenshotResult): String {
        val bytes = encodeScreenshot(s) ?: return "ERR: screenshot did not encode as PNG"
        val name = PhoneControl.shotName()
        // Preferred: the shared workspace, so Termux can open the file too.
        val ws = Workspace.saved(this)
        val real = ws?.realPath
        if (ws != null && real != null && ws.write("shots/$name", bytes)) {
            return "$real/shots/$name"
        }
        // Fallback: this app's own external files dir (adb-shell readable).
        val file = File(getExternalFilesDir(null) ?: cacheDir, "shots/$name")
        return if (PhoneControl.savePng(bytes, file)) file.absolutePath else "ERR: couldn't save the PNG"
    }

    /** getHardwareBuffer() is public only on API 34+; on 30-33 it is @hide, so reflect. */
    private fun hardwareBufferOf(s: ScreenshotResult): HardwareBuffer? {
        if (Build.VERSION.SDK_INT >= 34) return runCatching { s.hardwareBuffer }.getOrNull()
        return runCatching {
            s.javaClass.getMethod("getHardwareBuffer").invoke(s) as? HardwareBuffer
        }.getOrNull()
    }

    /** Runs [block] on the main thread, blocking the caller up to 5s for the result. */
    private fun <T> onMain(block: () -> T): T {
        if (Looper.myLooper() == mainLooper) return block()
        val holder = AtomicReference<T>()
        val latch = CountDownLatch(1)
        mainHandler.post {
            holder.set(block())
            latch.countDown()
        }
        runCatching { latch.await(5, TimeUnit.SECONDS) }
        return holder.get()
    }

    // endregion

    companion object {
        private const val TAP_MS = 50L
    }
}
