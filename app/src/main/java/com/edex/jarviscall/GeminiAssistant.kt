package com.edex.jarviscall

import android.content.Context
import android.content.Intent
import android.net.Uri
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class GeminiResult(
    val ok: Boolean,
    val replyText: String,
    val explainTitle: String = "",
    val explainBullets: List<String> = emptyList(),
    val explainHighlight: String = ""
)

/** Direct mobile Gemini engine with synced eDEX/Roamie tool execution. */
object GeminiAssistant {

    private val fallbackModels = listOf(
        "gemini-3.5-flash-lite",
        "gemini-3.5-flash",
        "gemini-2.5-flash-lite"
    )

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    fun ask(context: Context, userMessage: String, callback: (GeminiResult) -> Unit) {
        val apiKey = JarvisAppStore.getGeminiKey(context)
        if (apiKey.isEmpty()) {
            callback(
                GeminiResult(
                    ok = false,
                    replyText = "Add your Gemini API key in Setup (⚙ icon) to use J.A.R.V.I.S. directly on mobile, or switch AI mode to PC JARVIS."
                )
            )
            return
        }

        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val nowIst = SimpleDateFormat("EEE dd MMM yyyy HH:mm 'IST'", Locale.US).apply { timeZone = tz }.format(Date())
        val tasks = JarvisAppStore.getTasks(context)
        val reminders = JarvisAppStore.getReminders(context)
        val pc = JarvisAppStore.getPcState(context)

        val tasksSummary = if (tasks.isEmpty()) "none" else tasks.joinToString("; ") {
            "${if (it.done) "[DONE]" else "[OPEN]"} ${it.text}"
        }
        val remSummary = if (reminders.isEmpty()) "none" else reminders.filter { it.status != "dismissed" }.joinToString("; ") {
            "${it.timeLabelIst}: ${it.message}"
        }

        val sysPrompt = """
You are J.A.R.V.I.S. (Mark LVIII mobile assistant + Roamie sidekick) talking concisely to Sir.
Current IST time: $nowIst
Home PC status: ${if (pc.lastSyncMs > 0) "last synced (CPU ${pc.cpuPct.toInt()}%, JARVIS ${if (pc.jarvisRunning) "ON" else "OFF"})" else "unknown/offline"}
Current Tasks: $tasksSummary
Current IST Reminders: $remSummary

Rules:
1. Keep spoken/chat replies concise, sharp, natural, and helpful.
2. When the user asks to perform an action, create/complete a task, set an IST reminder, start focus mode, explain a concept visually, or control their PC/eDEX-UI, append ONE block at the very end in exact format:
<ACTIONS>[{"op":"..."}]</ACTIONS>
Allowed ops:
- {"op":"task_add","text":"..."}
- {"op":"task_toggle","query":"partial text","done":true}
- {"op":"task_delete","query":"partial text"}
- {"op":"task_clear_done"}
- {"op":"reminder_add","time":"HH:MM","message":"..."}  (time must be 24h IST)
- {"op":"focus_start","minutes":25,"task":"..."}
- {"op":"pc_cmd","cmd":"edex_close|pc_lock|jarvis_launch|jarvis_close|jarvis_mute|jarvis_unmute|mode_globe|mode_crypto|mode_chrono"}
- {"op":"explain_card","title":"Topic","bullets":["point 1","point 2","point 3"],"highlight":"One crisp key takeaway"}
3. Never output fake JSON outside <ACTIONS>...</ACTIONS>.
""".trim()

        val history = JarvisAppStore.getChat(context).takeLast(8)
        val contents = JSONArray()
        for (h in history) {
            if (h.sender != "USER" && h.sender != "JARVIS") continue
            contents.put(
                JSONObject()
                    .put("role", if (h.sender == "USER") "user" else "model")
                    .put("parts", JSONArray().put(JSONObject().put("text", h.text)))
            )
        }
        if (history.lastOrNull()?.text != userMessage || history.lastOrNull()?.sender != "USER") {
            contents.put(
                JSONObject()
                    .put("role", "user")
                    .put("parts", JSONArray().put(JSONObject().put("text", userMessage)))
            )
        }

        val root = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", sysPrompt))))
            .put("contents", contents)

        postWithFallback(context, apiKey, root.toString(), 0, callback)
    }

    private fun postWithFallback(
        context: Context,
        apiKey: String,
        jsonBody: String,
        modelIdx: Int,
        callback: (GeminiResult) -> Unit
    ) {
        val model = fallbackModels.getOrElse(modelIdx) { fallbackModels.first() }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${Uri.encode(apiKey)}"
        val req = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                callback(GeminiResult(false, "Gemini network error: ${e.message}"))
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    val raw = res.body?.string().orEmpty()
                    if (!res.isSuccessful) {
                        val errMsg = try {
                            JSONObject(raw).optJSONObject("error")?.optString("message") ?: "HTTP ${res.code}"
                        } catch (_: Exception) {
                            "HTTP ${res.code}"
                        }
                        val lowerErr = errMsg.lowercase(Locale.US)
                        val isModelRetired = (res.code == 404 || lowerErr.contains("no longer available") || lowerErr.contains("not found"))
                        if (isModelRetired && modelIdx + 1 < fallbackModels.size) {
                            postWithFallback(context, apiKey, jsonBody, modelIdx + 1, callback)
                            return
                        }
                        callback(GeminiResult(false, "Gemini error: $errMsg"))
                        return
                    }
                    try {
                        val rootJson = JSONObject(raw)
                        val textOut = rootJson.optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text", "")
                            ?.trim()
                            .orEmpty()
                        val parsed = parseAndExecuteActions(context, textOut)
                        callback(parsed)
                    } catch (e: Exception) {
                        callback(GeminiResult(false, "Parse error: ${e.message}"))
                    }
                }
            }
        })
    }

    private fun parseAndExecuteActions(context: Context, rawText: String): GeminiResult {
        val regex = Regex("<ACTIONS>([\\s\\S]*?)</ACTIONS>", RegexOption.IGNORE_CASE)
        val match = regex.find(rawText)
        val cleanReply = regex.replace(rawText, "").trim().ifEmpty { "Done, Sir." }

        var expTitle = ""
        var expBullets = emptyList<String>()
        var expHighlight = ""

        if (match != null) {
            try {
                val arr = JSONArray(match.groupValues[1].trim())
                for (i in 0 until arr.length()) {
                    val act = arr.optJSONObject(i) ?: continue
                    val op = act.optString("op", "").trim().lowercase(Locale.US)
                    when (op) {
                        "task_add" -> {
                            val txt = act.optString("text", "").trim()
                            if (txt.isNotEmpty()) {
                                JarvisAppStore.addTaskLocal(context, txt)
                                JarvisCallService.sendCommand(context, JSONObject().put("cmd", "task_add").put("text", txt))
                            }
                        }
                        "task_toggle", "task_complete" -> {
                            val q = act.optString("query", "").trim()
                            val doneVal = if (act.has("done")) act.optBoolean("done") else true
                            if (q.isNotEmpty()) {
                                JarvisAppStore.toggleTaskLocal(context, q, doneVal)
                                JarvisCallService.sendCommand(
                                    context,
                                    JSONObject().put("cmd", "task_toggle").put("query", q).put("done", doneVal)
                                )
                            }
                        }
                        "task_delete" -> {
                            val q = act.optString("query", "").trim()
                            if (q.isNotEmpty()) {
                                JarvisAppStore.deleteTaskLocal(context, q)
                                JarvisCallService.sendCommand(context, JSONObject().put("cmd", "task_delete").put("query", q))
                            }
                        }
                        "task_clear_done" -> {
                            JarvisAppStore.clearDoneTasksLocal(context)
                            JarvisCallService.sendCommand(context, JSONObject().put("cmd", "task_clear_done"))
                        }
                        "reminder_add" -> {
                            val t = act.optString("time", "").trim()
                            val msg = act.optString("message", "Reminder").trim()
                            if (t.isNotEmpty()) {
                                JarvisAppStore.addOfflineReminderLocal(context, msg, t)
                                JarvisCallService.sendCommand(
                                    context,
                                    JSONObject().put("cmd", "reminder_add").put("time", t).put("message", msg)
                                )
                            }
                        }
                        "focus_start" -> {
                            val mins = act.optInt("minutes", 25).coerceIn(5, 180)
                            val task = act.optString("task", "Deep Focus").trim()
                            JarvisCallService.sendCommand(
                                context,
                                JSONObject().put("cmd", "focus_start").put("minutes", mins).put("task", task)
                            )
                        }
                        "pc_cmd" -> {
                            val c = act.optString("cmd", "").trim().lowercase(Locale.US)
                            val mapped = when (c) {
                                "mode_globe" -> JSONObject().put("cmd", "mode").put("value", "globe")
                                "mode_crypto" -> JSONObject().put("cmd", "mode").put("value", "crypto")
                                "mode_chrono" -> JSONObject().put("cmd", "mode").put("value", "chrono")
                                else -> JSONObject().put("cmd", c)
                            }
                            if (c.isNotEmpty()) JarvisCallService.sendCommand(context, mapped)
                        }
                        "explain_card" -> {
                            expTitle = act.optString("title", "JARVIS EXPLAINS").trim()
                            val bArr = act.optJSONArray("bullets")
                            val list = mutableListOf<String>()
                            if (bArr != null) {
                                for (j in 0 until bArr.length()) list.add(bArr.optString(j))
                            }
                            expBullets = list
                            expHighlight = act.optString("highlight", "").trim()
                            JarvisCallService.sendCommand(
                                context,
                                JSONObject()
                                    .put("cmd", "explain_sync")
                                    .put("title", expTitle)
                                    .put("bullets", bArr ?: JSONArray())
                                    .put("highlight", expHighlight)
                            )
                        }
                    }
                }
                context.sendBroadcast(Intent(JarvisCallService.ACTION_DATA_UPDATED).setPackage(context.packageName))
            } catch (_: Exception) {
            }
        }

        return GeminiResult(true, cleanReply, expTitle, expBullets, expHighlight)
    }
}
