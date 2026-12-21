package com.edex.jarviscall

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

data class ChatEntry(
    val sender: String,
    val text: String,
    val timeIst: String,
    val explainTitle: String = "",
    val explainBullets: List<String> = emptyList(),
    val explainHighlight: String = ""
)

data class ReminderEntry(
    val id: String,
    val message: String,
    val targetEpochMs: Long,
    val timeLabelIst: String,
    val dateLabelIst: String,
    val status: String
)

data class TaskEntry(
    val id: String,
    val text: String,
    val done: Boolean,
    val priority: String = "normal"
)

data class PcSyncState(
    val pcOnline: Boolean = false,
    val jarvisRunning: Boolean = false,
    val cpuPct: Double = 0.0,
    val ramPct: Double = 0.0,
    val mode: String = "globe",
    val istTime: String = "",
    val lastSyncMs: Long = 0L
)

/** Persistent store for mobile Gemini settings, synced tasks, IST reminders, chat, and PC state. */
object JarvisAppStore {

    private const val KEY_CHAT = "chat_history_json"
    private const val KEY_SYNC = "pc_sync_json"
    private const val KEY_TASKS = "tasks_local_json"
    private const val KEY_REMINDERS = "reminders_local_json"
    private const val KEY_SYNC_TS = "pc_sync_ts"
    private const val KEY_GEMINI_KEY = "gemini_api_key"
    private const val KEY_USE_PHONE_AI = "use_phone_gemini"
    private const val KEY_AUTO_SPEAK = "auto_speak_replies"
    private const val MAX_CHAT_ITEMS = 60

    private fun nowIstShort(): String {
        val fmt = SimpleDateFormat("hh:mm a", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }
        return fmt.format(Date())
    }

    fun getGeminiKey(context: Context): String =
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GEMINI_KEY, "")?.trim().orEmpty()

    fun saveGeminiKey(context: Context, key: String) {
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_GEMINI_KEY, key.trim()).apply()
    }

    fun isPhoneGeminiMode(context: Context): Boolean {
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_USE_PHONE_AI)) return getGeminiKey(context).isNotEmpty()
        return prefs.getBoolean(KEY_USE_PHONE_AI, true)
    }

    fun setPhoneGeminiMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_USE_PHONE_AI, enabled).apply()
    }

    fun isAutoSpeak(context: Context): Boolean =
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_SPEAK, true)

    fun setAutoSpeak(context: Context, enabled: Boolean) {
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_SPEAK, enabled).apply()
    }

    @Synchronized
    fun appendChat(
        context: Context,
        sender: String,
        text: String,
        explainTitle: String = "",
        explainBullets: List<String> = emptyList(),
        explainHighlight: String = ""
    ) {
        val cleanText = text.trim()
        if (cleanText.isEmpty() && explainTitle.isEmpty()) return
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try {
            JSONArray(prefs.getString(KEY_CHAT, "[]") ?: "[]")
        } catch (_: Exception) {
            JSONArray()
        }
        val item = JSONObject().apply {
            put("sender", sender)
            put("text", cleanText)
            put("timeIst", nowIstShort())
            if (explainTitle.isNotEmpty()) put("explainTitle", explainTitle)
            if (explainBullets.isNotEmpty()) put("explainBullets", JSONArray(explainBullets))
            if (explainHighlight.isNotEmpty()) put("explainHighlight", explainHighlight)
        }
        arr.put(item)

        val trimmed = JSONArray()
        val start = (arr.length() - MAX_CHAT_ITEMS).coerceAtLeast(0)
        for (i in start until arr.length()) trimmed.put(arr.getJSONObject(i))
        prefs.edit().putString(KEY_CHAT, trimmed.toString()).apply()
    }

    @Synchronized
    fun getChat(context: Context): List<ChatEntry> {
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val out = mutableListOf<ChatEntry>()
        try {
            val arr = JSONArray(prefs.getString(KEY_CHAT, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val bulletsArr = obj.optJSONArray("explainBullets")
                val bullets = mutableListOf<String>()
                if (bulletsArr != null) {
                    for (j in 0 until bulletsArr.length()) bullets.add(bulletsArr.optString(j))
                }
                out.add(
                    ChatEntry(
                        sender = obj.optString("sender", "SYS"),
                        text = obj.optString("text", ""),
                        timeIst = obj.optString("timeIst", ""),
                        explainTitle = obj.optString("explainTitle", ""),
                        explainBullets = bullets,
                        explainHighlight = obj.optString("explainHighlight", "")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    @Synchronized
    fun clearChat(context: Context) {
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_CHAT, "[]").apply()
    }

    @Synchronized
    fun saveSyncPayload(context: Context, rawJson: String) {
        try {
            val obj = JSONObject(rawJson)
            val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            val editor = prefs.edit()
                .putString(KEY_SYNC, rawJson)
                .putLong(KEY_SYNC_TS, System.currentTimeMillis())

            obj.optJSONArray("reminders")?.let { editor.putString(KEY_REMINDERS, it.toString()) }
            obj.optJSONArray("tasks")?.let { editor.putString(KEY_TASKS, it.toString()) }
            editor.apply()

            OfflineReminderReceiver.syncOfflineAlarms(context, getReminders(context))
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun getPcState(context: Context): PcSyncState {
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SYNC, "") ?: ""
        val syncTs = prefs.getLong(KEY_SYNC_TS, 0L)
        if (raw.isEmpty()) return PcSyncState()
        return try {
            val obj = JSONObject(raw)
            PcSyncState(
                pcOnline = obj.optBoolean("pcOnline", true),
                jarvisRunning = obj.optBoolean("jarvisRunning", false),
                cpuPct = obj.optDouble("cpuPct", 0.0),
                ramPct = obj.optDouble("ramPct", 0.0),
                mode = obj.optString("mode", "globe"),
                istTime = obj.optString("istTime", ""),
                lastSyncMs = syncTs
            )
        } catch (_: Exception) {
            PcSyncState()
        }
    }

    @Synchronized
    fun getReminders(context: Context): List<ReminderEntry> {
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_REMINDERS, "[]") ?: "[]"
        val list = mutableListOf<ReminderEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val r = arr.getJSONObject(i)
                list.add(
                    ReminderEntry(
                        id = r.optString("id", ""),
                        message = r.optString("message", "Reminder"),
                        targetEpochMs = r.optLong("targetEpochMs", 0L),
                        timeLabelIst = r.optString("timeLabelIst", ""),
                        dateLabelIst = r.optString("dateLabelIst", ""),
                        status = r.optString("status", "scheduled")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list
    }

    @Synchronized
    fun addOfflineReminderLocal(context: Context, message: String, time24: String): ReminderEntry? {
        val parts = time24.trim().split(":")
        if (parts.size != 2) return null
        val hh = parts[0].toIntOrNull() ?: return null
        val mm = parts[1].toIntOrNull() ?: return null
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val cal = java.util.Calendar.getInstance(tz).apply {
            set(java.util.Calendar.HOUR_OF_DAY, hh.coerceIn(0, 23))
            set(java.util.Calendar.MINUTE, mm.coerceIn(0, 59))
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(java.util.Calendar.DAY_OF_YEAR, 1)
        }
        val tFmt = SimpleDateFormat("hh:mm a 'IST'", Locale.US).apply { timeZone = tz }
        val dFmt = SimpleDateFormat("EEE, dd MMM yyyy", Locale.US).apply { timeZone = tz }
        val entry = ReminderEntry(
            id = "loc_${UUID.randomUUID().toString().take(8)}",
            message = message.trim().ifEmpty { "Reminder" },
            targetEpochMs = cal.timeInMillis,
            timeLabelIst = tFmt.format(cal.time).uppercase(Locale.US),
            dateLabelIst = dFmt.format(cal.time),
            status = "scheduled"
        )
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val arr = try { JSONArray(prefs.getString(KEY_REMINDERS, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
        arr.put(JSONObject().apply {
            put("id", entry.id)
            put("message", entry.message)
            put("targetEpochMs", entry.targetEpochMs)
            put("timeLabelIst", entry.timeLabelIst)
            put("dateLabelIst", entry.dateLabelIst)
            put("status", entry.status)
        })
        prefs.edit().putString(KEY_REMINDERS, arr.toString()).apply()
        OfflineReminderReceiver.syncOfflineAlarms(context, getReminders(context))
        return entry
    }

    @Synchronized
    fun getTasks(context: Context): List<TaskEntry> {
        val prefs = context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_TASKS, "[]") ?: "[]"
        val out = mutableListOf<TaskEntry>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                out.add(
                    TaskEntry(
                        id = obj.optString("id", ""),
                        text = obj.optString("text", "Task"),
                        done = obj.optBoolean("done", false),
                        priority = obj.optString("priority", "normal")
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    @Synchronized
    private fun saveTasks(context: Context, tasks: List<TaskEntry>) {
        val arr = JSONArray()
        for (t in tasks) {
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("text", t.text)
                put("done", t.done)
                put("priority", t.priority)
            })
        }
        context.getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_TASKS, arr.toString()).apply()
    }

    @Synchronized
    fun addTaskLocal(context: Context, text: String): TaskEntry {
        val clean = text.trim().take(120)
        val list = getTasks(context).toMutableList()
        val entry = TaskEntry(id = "tsk_${UUID.randomUUID().toString().take(8)}", text = clean, done = false)
        list.add(entry)
        saveTasks(context, list)
        return entry
    }

    @Synchronized
    fun toggleTaskLocal(context: Context, idOrQuery: String, forceDone: Boolean? = null): TaskEntry? {
        val q = idOrQuery.trim().lowercase(Locale.US)
        val list = getTasks(context).toMutableList()
        val idx = list.indexOfFirst { it.id == idOrQuery || (q.isNotEmpty() && it.text.lowercase(Locale.US).contains(q)) }
        if (idx < 0) return null
        val cur = list[idx]
        val updated = cur.copy(done = forceDone ?: !cur.done)
        list[idx] = updated
        saveTasks(context, list)
        return updated
    }

    @Synchronized
    fun deleteTaskLocal(context: Context, idOrQuery: String) {
        val q = idOrQuery.trim().lowercase(Locale.US)
        val list = getTasks(context).filterNot { it.id == idOrQuery || (q.isNotEmpty() && it.text.lowercase(Locale.US).contains(q)) }
        saveTasks(context, list)
    }

    @Synchronized
    fun clearDoneTasksLocal(context: Context) {
        saveTasks(context, getTasks(context).filterNot { it.done })
    }
}
