package com.voicepad.app.coder

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.voicepad.app.MainActivity
import com.voicepad.app.R
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * A foreground service hosting the loopback phone-control HTTP API on
 * 127.0.0.1:8790. The agent (pi, inside Termux) drives the phone through the
 * `vpc` curl wrapper, which talks to this server. It is a raw
 * java.net.ServerSocket — no new dependency — that parses only the request
 * line and query string, forwards each action to the accessibility service
 * (via [PhoneControl.service]), and answers in plain text.
 *
 * Every response is a plain-text body; failures start with "ERR: ". The bind
 * is loopback-only, so nothing off the device can reach it.
 */
class CoderHostService : Service() {

    companion object {
        const val PORT = 8790
        private const val CHANNEL_ID = "coder_control"
        private const val NOTIFICATION_ID = 2

        /** Whether the observe session needs the microphone FGS type (the PTT mic runs in the background). */
        @Volatile
        var microphone = false
            private set

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, CoderHostService::class.java)) }
        }

        /** Flips the microphone FGS type on/off; re-enters the service so goForeground re-applies it. */
        fun setMicrophone(context: Context, on: Boolean) {
            if (microphone == on) return
            microphone = on
            start(context)
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, CoderHostService::class.java)) }
        }
    }

    @Volatile
    private var running = false
    private var server: ServerSocket? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        goForeground()
        startServer()
        return START_STICKY
    }

    override fun onDestroy() {
        stopServer()
        super.onDestroy()
    }

    private fun startServer() {
        if (running) return
        running = true
        Thread({ serve() }, "vpc-http").apply { isDaemon = true; start() }
    }

    private fun stopServer() {
        running = false
        runCatching { server?.close() }
        server = null
    }

    private fun serve() {
        try {
            val s = ServerSocket(PORT, 50, InetAddress.getByName("127.0.0.1"))
            server = s
            while (running) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                runCatching { handle(client) }
                runCatching { client.close() }
            }
        } catch (t: Throwable) {
            // Closed on stop, or the bind failed (port in use); the FGS stays up.
        }
    }

    private fun handle(socket: Socket) {
        runCatching { socket.soTimeout = 5000 }
        val reader = runCatching { socket.getInputStream().bufferedReader(StandardCharsets.UTF_8) }.getOrNull()
        if (reader == null) {
            write(socket, "ERR: could not read request")
            return
        }
        val requestLine = runCatching { reader.readLine() }.getOrNull()
        if (requestLine.isNullOrBlank()) {
            write(socket, "ERR: empty request")
            return
        }
        // Consume (and ignore) the rest of the headers.
        runCatching {
            while (true) if (reader.readLine().orEmpty().isEmpty()) break
        }
        val parts = requestLine.trim().split(' ')
        val target = parts.getOrNull(1)
        if (target == null) {
            write(socket, "ERR: bad request")
            return
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "")
        write(socket, route(path, query))
    }

    private fun write(socket: Socket, body: String) {
        runCatching {
            val bytes = body.toByteArray(StandardCharsets.UTF_8)
            val head = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/plain; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            val out = socket.getOutputStream()
            out.write(head.toByteArray(StandardCharsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }
    }

    private fun route(path: String, query: String): String {
        val q = parseQuery(query)
        val svc = PhoneControl.service
        return when (path) {
            "/ping" -> "pong"
            "/state" -> (svc?.state() ?: "accessibility=off") + " host=up port=$PORT"
            "/observe" -> {
                // Debug hook: file an observation (with screenshot) without the mic,
                // so the observe path can be exercised over adb (`adb forward` + curl).
                val text = q["q"] ?: ""
                if (text.isBlank()) "ERR: missing q"
                else coderController?.let { it.debugObserve(text, q["slug"]); "ok" } ?: "no coder"
            }
            "/observing" -> {
                // Debug hook: turn the observe session (and its HUD widget) on/off.
                val on = q["on"] == "1" || q["on"].equals("true", ignoreCase = true)
                coderController?.let { it.setObserving(on); "ok" } ?: "no coder"
            }
            "/mic" -> {
                // Debug hook: toggle the observe PTT mic (start/stop AudioRecord),
                // so recording in the background can be exercised over adb.
                coderController?.let { it.toggleObserveComment(); "ok" } ?: "no coder"
            }
            else -> {
                if (svc == null) return "no-root"
                when (path) {
                    "/ui" -> svc.uiTree()
                    "/shot" -> svc.shot()
                    "/tap" -> svc.tap(q["x"], q["y"])
                    "/swipe" -> svc.swipe(q["x1"], q["y1"], q["x2"], q["y2"], q["ms"])
                    "/text" -> svc.text(q["q"] ?: "")
                    "/key" -> svc.key(q["k"] ?: "")
                    "/launch" -> svc.launch(q["pkg"] ?: "")
                    else -> "ERR: unknown endpoint $path"
                }
            }
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val map = HashMap<String, String>()
        for (pair in query.split('&')) {
            val key = urlDecode(pair.substringBefore('='))
            val value = urlDecode(pair.substringAfter('=', ""))
            map[key] = value
        }
        return map
    }

    private fun urlDecode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private fun goForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= 34) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (microphone) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTIFICATION_ID, notification, type)
        } else if (Build.VERSION.SDK_INT >= 30 && microphone) {
            // Android 11-13: a background mic is legal only under a foreground
            // service with the microphone type, so the observe PTT stays alive
            // while the target app is in front.
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): android.app.Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("Phone control")
            .setContentText("Loopback control API on 127.0.0.1:$PORT")
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Phone control", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Keeps the loopback phone-control API alive while the agent drives the phone"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }
}
