package com.edex.jarviscall

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class JarvisCallService : Service() {

    companion object {
        const val PREFS_NAME = "jarvis_call_prefs"
        const val KEY_TOPIC = "ntfy_topic"
        const val KEY_SERVICE_ACTIVE = "service_active"

        const val CHANNEL_STATUS = "jarvis_status"
        const val CHANNEL_CALL = "jarvis_call_alarm_v2"
        const val NOTIF_STATUS_ID = 1001
        const val NOTIF_CALL_ID = 2002

        const val ACTION_START = "com.edex.jarviscall.ACTION_START"
        const val ACTION_STOP = "com.edex.jarviscall.ACTION_STOP"
        const val ACTION_DECLINE_CALL = "com.edex.jarviscall.ACTION_DECLINE_CALL"
        const val ACTION_STATUS_UPDATE = "com.edex.jarviscall.STATUS_UPDATE"
        const val ACTION_DATA_UPDATED = "com.edex.jarviscall.DATA_UPDATED"
        const val EXTRA_STATUS = "status"
        const val EXTRA_EVENT = "event"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_TITLE = "title"
        const val EXTRA_AUTO_ACCEPT = "auto_accept"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        var currentStatus: String = "STANDBY"
            private set

        private val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }

        fun sendCommand(
            context: Context,
            payload: JSONObject,
            onResult: ((Boolean, String?) -> Unit)? = null
        ) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val topic = prefs.getString(KEY_TOPIC, "")?.trim().orEmpty()
            if (topic.length < 6) {
                onResult?.invoke(false, "Arm your secret topic in SETUP first.")
                return
            }

            val body = payload.toString().toRequestBody("text/plain; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("https://ntfy.sh/${topic}__cmd")
                .header("Priority", "high")
                .post(body)
                .build()

            sharedHttpClient.newCall(req).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    onResult?.invoke(false, e.message ?: "Network error")
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        onResult?.invoke(res.isSuccessful, if (res.isSuccessful) null else "HTTP ${res.code}")
                    }
                }
            })
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val seenIds = LinkedHashSet<String>()
    private var currentTopic: String = ""
    private var activeWebSocket: WebSocket? = null
    private var shouldReconnect = false
    private var reconnectDelayMs = 3000L

    private val wsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .pingInterval(25, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    private val reconnectRunnable = Runnable {
        if (shouldReconnect && currentTopic.isNotEmpty()) {
            connectWebSocket()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                CallRingtoneManager.stop()
                CallRingtoneManager.dismissCallNotification(this)
                stopServiceGracefully()
                return START_NOT_STICKY
            }
            ACTION_DECLINE_CALL -> {
                CallRingtoneManager.stop()
                CallRingtoneManager.dismissCallNotification(this)
                emitStatus("LINKED // WSS", "Call declined")
                return START_STICKY
            }
        }

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val topic = prefs.getString(KEY_TOPIC, "")?.trim().orEmpty()
        if (topic.length < 6) {
            stopServiceGracefully()
            return START_NOT_STICKY
        }

        currentTopic = topic
        shouldReconnect = true
        isRunning = true
        prefs.edit().putBoolean(KEY_SERVICE_ACTIVE, true).apply()

        val statusNotif = buildStatusNotification("Connecting to $topic...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_STATUS_ID,
                statusNotif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIF_STATUS_ID, statusNotif)
        }

        connectWebSocket()
        return START_STICKY
    }

    override fun onDestroy() {
        shouldReconnect = false
        isRunning = false
        handler.removeCallbacks(reconnectRunnable)
        closeWebSocket()
        super.onDestroy()
    }

    private fun stopServiceGracefully() {
        shouldReconnect = false
        isRunning = false
        handler.removeCallbacks(reconnectRunnable)
        closeWebSocket()
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SERVICE_ACTIVE, false)
            .apply()
        emitStatus("STANDBY", "Listener stopped")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun closeWebSocket() {
        try {
            activeWebSocket?.close(1000, "Reset")
        } catch (_: Exception) {
        }
        activeWebSocket = null
    }

    private fun connectWebSocket() {
        closeWebSocket()
        emitStatus("CONNECTING", "Linking wss://ntfy.sh/$currentTopic/ws")
        updateStatusNotification("Connecting ($currentTopic)...")

        val request = Request.Builder()
            .url("wss://ntfy.sh/$currentTopic/ws")
            .build()

        activeWebSocket = wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectDelayMs = 3000L
                emitStatus("LINKED // WSS", "Online — ready for calls & global chat")
                updateStatusNotification("Armed: $currentTopic")
                // Ask PC for initial telemetry + reminders sync on connect
                sendCommand(this@JarvisCallService, JSONObject().put("cmd", "sync"))
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingPayload(text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (shouldReconnect) {
                    emitStatus("RECONNECTING", "Link closed ($code), retrying...")
                    scheduleReconnect()
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (shouldReconnect) {
                    emitStatus("RECONNECTING", "Retrying in ${reconnectDelayMs / 1000}s")
                    updateStatusNotification("Reconnecting ($currentTopic)...")
                    scheduleReconnect()
                }
            }
        })
    }

    private fun scheduleReconnect() {
        handler.removeCallbacks(reconnectRunnable)
        handler.postDelayed(reconnectRunnable, reconnectDelayMs)
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(30_000L)
    }

    private fun handleIncomingPayload(raw: String) {
        try {
            val json = JSONObject(raw)
            if (json.optString("event", "") != "message") return

            val id = json.optString("id", "")
            if (id.isNotEmpty()) {
                if (seenIds.contains(id)) return
                seenIds.add(id)
                if (seenIds.size > 150) {
                    val iter = seenIds.iterator()
                    if (iter.hasNext()) {
                        iter.next()
                        iter.remove()
                    }
                }
            }

            val title = json.optString("title", "")
            val priority = json.optInt("priority", 3)
            val message = json.optString("message", "").trim()
            if (message.isEmpty()) return

            when {
                title == "JARVIS_SYNC" -> {
                    JarvisAppStore.saveSyncPayload(this, message)
                    emitDataUpdated()
                }
                title == "JARVIS_CHAT" -> {
                    JarvisAppStore.appendChat(this, "JARVIS", message)
                    emitDataUpdated()
                }
                title == "JARVIS_CALL" || priority >= 5 -> {
                    JarvisAppStore.appendChat(this, "SYS", "Reminder Call: $message")
                    emitDataUpdated()
                    emitStatus("LINKED // WSS", "CALL: $message")
                    triggerIncomingCall(title.ifEmpty { "INCOMING CALL // J.A.R.V.I.S." }, message)
                }
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerIncomingCall(title: String, message: String) {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "JarvisCallLink:CallWakeLock"
        )
        wakeLock.acquire(15_000L)

        CallRingtoneManager.start(this)

        val callIntent = Intent(this, IncomingCallActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_MESSAGE, message)
        }

        val acceptIntent = Intent(this, IncomingCallActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_MESSAGE, message)
            putExtra(EXTRA_AUTO_ACCEPT, true)
        }

        val declineIntent = Intent(this, JarvisCallService::class.java).apply {
            action = ACTION_DECLINE_CALL
        }

        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            2002,
            callIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val acceptPendingIntent = PendingIntent.getActivity(
            this,
            2003,
            acceptIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declinePendingIntent = PendingIntent.getService(
            this,
            2004,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val callNotif = NotificationCompat.Builder(this, CHANNEL_CALL)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("INCOMING CALL // J.A.R.V.I.S.")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_call, "ACCEPT", acceptPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "DECLINE", declinePendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setContentIntent(fullScreenPendingIntent)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_CALL_ID, callNotif)

        try {
            startActivity(callIntent)
        } catch (_: Exception) {
        }
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val statusChannel = NotificationChannel(
                CHANNEL_STATUS,
                "JARVIS Link Listener",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps encrypted ntfy call & global chat relay connected"
            }

            val callChannel = NotificationChannel(
                CHANNEL_CALL,
                "JARVIS Reminder Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Full-screen incoming reminder calls from JARVIS / eDEX-UI"
                setSound(null, null)
                enableVibration(true)
                setBypassDnd(true)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }

            nm.createNotificationChannel(statusChannel)
            nm.createNotificationChannel(callChannel)
        }
    }

    private fun buildStatusNotification(text: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            1001,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("J.A.R.V.I.S. Mobile Deck")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .build()
    }

    private fun updateStatusNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_STATUS_ID, buildStatusNotification(text))
    }

    private fun emitStatus(status: String, eventText: String) {
        currentStatus = status
        val i = Intent(ACTION_STATUS_UPDATE).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATUS, status)
            putExtra(EXTRA_EVENT, eventText)
        }
        sendBroadcast(i)
    }

    private fun emitDataUpdated() {
        val i = Intent(ACTION_DATA_UPDATED).apply {
            setPackage(packageName)
        }
        sendBroadcast(i)
    }
}
