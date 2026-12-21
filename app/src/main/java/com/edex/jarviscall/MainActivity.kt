package com.edex.jarviscall

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private enum class Tab { CHAT, TASKS, REMINDERS, CONTROL, SETUP }

    // Header
    private lateinit var jarvisRingMain: JarvisRingView
    private lateinit var tvServiceStatus: TextView
    private lateinit var tvClockIst: TextView
    private lateinit var tvPcMetrics: TextView
    private lateinit var btnOpenSetup: Button

    // Containers & Nav
    private lateinit var tabChat: View
    private lateinit var tabTasks: View
    private lateinit var tabReminders: View
    private lateinit var tabControl: View
    private lateinit var tabSetup: View
    private lateinit var navChat: Button
    private lateinit var navTasks: Button
    private lateinit var navReminders: Button
    private lateinit var navControl: Button

    // Chat
    private lateinit var btnToggleAiMode: Button
    private lateinit var btnToggleAutoSpeak: Button
    private lateinit var btnClearChat: Button
    private lateinit var scrollChat: ScrollView
    private lateinit var llChatMessages: LinearLayout
    private lateinit var chipMakeTask: Button
    private lateinit var chipExplain: Button
    private lateinit var chipFocus: Button
    private lateinit var chipCloseEdex: Button
    private lateinit var chipLockPc: Button
    private lateinit var btnMicChat: Button
    private lateinit var etChatInput: EditText
    private lateinit var btnSendChat: Button

    // Tasks
    private lateinit var tvTaskProgress: TextView
    private lateinit var pbTaskProgress: ProgressBar
    private lateinit var etTaskInput: EditText
    private lateinit var btnAddTask: Button
    private lateinit var llTasksList: LinearLayout
    private lateinit var btnClearDoneTasks: Button

    // Reminders
    private lateinit var btnSyncReminders: Button
    private lateinit var etRemMessage: EditText
    private lateinit var btnPickRemTime: Button
    private lateinit var btnAddReminder: Button
    private lateinit var llRemindersList: LinearLayout

    // Control
    private lateinit var btnCtrlSync: Button
    private lateinit var tvCtrlTelemetry: TextView
    private lateinit var btnCtrlOpenJarvis: Button
    private lateinit var btnCtrlCloseJarvis: Button
    private lateinit var btnCtrlMuteMic: Button
    private lateinit var btnCtrlUnmuteMic: Button
    private lateinit var btnCtrlLockPc: Button
    private lateinit var btnCtrlCloseEdex: Button
    private lateinit var btnModeGlobe: Button
    private lateinit var btnModeCrypto: Button
    private lateinit var btnModeChrono: Button
    private lateinit var btnFocus25m: Button
    private lateinit var btnStopwatch: Button
    private lateinit var btnCtrlTestRing: Button

    // Setup
    private lateinit var etGeminiKey: EditText
    private lateinit var btnSaveGeminiKey: Button
    private lateinit var etTopic: EditText
    private lateinit var btnToggleService: Button
    private lateinit var btnBatteryOpt: Button
    private lateinit var btnOverlayPerm: Button
    private lateinit var btnTestCall: Button

    private val handler = Handler(Looper.getMainLooper())
    private val topicPattern = Regex("^[a-zA-Z0-9_-]{6,64}$")
    private var currentTab = Tab.CHAT
    private var remHour24 = 21
    private var remMinute = 0
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isWaitingForReply = false
    private var typingDotPhase = 0

    private val typingRunnable = object : Runnable {
        override fun run() {
            if (!isWaitingForReply) return
            typingDotPhase = (typingDotPhase + 1) % 4
            val dots = ".".repeat(typingDotPhase).padEnd(3, ' ')
            val typingTv = llChatMessages.findViewWithTag<TextView>("typing_indicator_text")
            typingTv?.text = "COMPUTING RESPONSE$dots"
            handler.postDelayed(this, 320L)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        startArmedServiceIfValid()
    }

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
            if (!spoken.isNullOrEmpty()) {
                sendChatMessage(spoken)
            }
        }
    }

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                JarvisCallService.ACTION_STATUS_UPDATE -> {
                    val status = intent.getStringExtra(JarvisCallService.EXTRA_STATUS) ?: return
                    applyStatusUi(status)
                }
                JarvisCallService.ACTION_DATA_UPDATED -> {
                    if (!JarvisAppStore.isPhoneGeminiMode(this@MainActivity)) {
                        isWaitingForReply = false
                    }
                    renderAllSyncedData()
                }
            }
        }
    }

    private val clockRunnable = object : Runnable {
        override fun run() {
            updateIstClock()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        initDefaultReminderTime()
        wireActions()
        tts = TextToSpeech(this, this)

        val prefs = getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
        val savedTopic = prefs.getString(JarvisCallService.KEY_TOPIC, "") ?: ""
        etTopic.setText(savedTopic)
        etGeminiKey.setText(JarvisAppStore.getGeminiKey(this))

        val wasActive = prefs.getBoolean(JarvisCallService.KEY_SERVICE_ACTIVE, false)
        if (wasActive && !JarvisCallService.isRunning && topicPattern.matches(savedTopic)) {
            startArmedServiceIfValid()
        }

        val ready = topicPattern.matches(savedTopic) || JarvisAppStore.getGeminiKey(this).isNotEmpty()
        selectTab(if (ready) Tab.CHAT else Tab.SETUP, animate = false)
        updateAiToggleUi()
        renderAllSyncedData()
    }

    override fun onDestroy() {
        handler.removeCallbacks(typingRunnable)
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val res = tts?.setLanguage(Locale("en", "IN"))
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.UK)
            }
            tts?.setSpeechRate(0.98f)
            ttsReady = true
        }
    }

    private fun bindViews() {
        jarvisRingMain = findViewById(R.id.jarvisRingMain)
        tvServiceStatus = findViewById(R.id.tvServiceStatus)
        tvClockIst = findViewById(R.id.tvClockIst)
        tvPcMetrics = findViewById(R.id.tvPcMetrics)
        btnOpenSetup = findViewById(R.id.btnOpenSetup)

        tabChat = findViewById(R.id.tabChat)
        tabTasks = findViewById(R.id.tabTasks)
        tabReminders = findViewById(R.id.tabReminders)
        tabControl = findViewById(R.id.tabControl)
        tabSetup = findViewById(R.id.tabSetup)
        navChat = findViewById(R.id.navChat)
        navTasks = findViewById(R.id.navTasks)
        navReminders = findViewById(R.id.navReminders)
        navControl = findViewById(R.id.navControl)

        btnToggleAiMode = findViewById(R.id.btnToggleAiMode)
        btnToggleAutoSpeak = findViewById(R.id.btnToggleAutoSpeak)
        btnClearChat = findViewById(R.id.btnClearChat)
        scrollChat = findViewById(R.id.scrollChat)
        llChatMessages = findViewById(R.id.llChatMessages)
        chipMakeTask = findViewById(R.id.chipMakeTask)
        chipExplain = findViewById(R.id.chipExplain)
        chipFocus = findViewById(R.id.chipFocus)
        chipCloseEdex = findViewById(R.id.chipCloseEdex)
        chipLockPc = findViewById(R.id.chipLockPc)
        btnMicChat = findViewById(R.id.btnMicChat)
        etChatInput = findViewById(R.id.etChatInput)
        btnSendChat = findViewById(R.id.btnSendChat)

        tvTaskProgress = findViewById(R.id.tvTaskProgress)
        pbTaskProgress = findViewById(R.id.pbTaskProgress)
        etTaskInput = findViewById(R.id.etTaskInput)
        btnAddTask = findViewById(R.id.btnAddTask)
        llTasksList = findViewById(R.id.llTasksList)
        btnClearDoneTasks = findViewById(R.id.btnClearDoneTasks)

        btnSyncReminders = findViewById(R.id.btnSyncReminders)
        etRemMessage = findViewById(R.id.etRemMessage)
        btnPickRemTime = findViewById(R.id.btnPickRemTime)
        btnAddReminder = findViewById(R.id.btnAddReminder)
        llRemindersList = findViewById(R.id.llRemindersList)

        btnCtrlSync = findViewById(R.id.btnCtrlSync)
        tvCtrlTelemetry = findViewById(R.id.tvCtrlTelemetry)
        btnCtrlOpenJarvis = findViewById(R.id.btnCtrlOpenJarvis)
        btnCtrlCloseJarvis = findViewById(R.id.btnCtrlCloseJarvis)
        btnCtrlMuteMic = findViewById(R.id.btnCtrlMuteMic)
        btnCtrlUnmuteMic = findViewById(R.id.btnCtrlUnmuteMic)
        btnCtrlLockPc = findViewById(R.id.btnCtrlLockPc)
        btnCtrlCloseEdex = findViewById(R.id.btnCtrlCloseEdex)
        btnModeGlobe = findViewById(R.id.btnModeGlobe)
        btnModeCrypto = findViewById(R.id.btnModeCrypto)
        btnModeChrono = findViewById(R.id.btnModeChrono)
        btnFocus25m = findViewById(R.id.btnFocus25m)
        btnStopwatch = findViewById(R.id.btnStopwatch)
        btnCtrlTestRing = findViewById(R.id.btnCtrlTestRing)

        etGeminiKey = findViewById(R.id.etGeminiKey)
        btnSaveGeminiKey = findViewById(R.id.btnSaveGeminiKey)
        etTopic = findViewById(R.id.etTopic)
        btnToggleService = findViewById(R.id.btnToggleService)
        btnBatteryOpt = findViewById(R.id.btnBatteryOpt)
        btnOverlayPerm = findViewById(R.id.btnOverlayPerm)
        btnTestCall = findViewById(R.id.btnTestCall)
    }

    private fun pulseView(v: View) {
        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(60).withEndAction {
            v.animate().scaleX(1f).scaleY(1f).setDuration(90).start()
        }.start()
    }

    private fun initDefaultReminderTime() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Kolkata"))
        cal.add(Calendar.MINUTE, 15)
        remHour24 = cal.get(Calendar.HOUR_OF_DAY)
        remMinute = cal.get(Calendar.MINUTE)
        updateRemTimeButtonLabel()
    }

    private fun updateRemTimeButtonLabel() {
        val amPm = if (remHour24 >= 12) "PM" else "AM"
        val hr12 = when (val h = remHour24 % 12) {
            0 -> 12
            else -> h
        }
        btnPickRemTime.text = String.format(Locale.US, "TIME: %02d:%02d %s IST", hr12, remMinute, amPm)
    }

    private fun wireActions() {
        // Interactive header ring triggers pulse + sync
        jarvisRingMain.setOnClickListener { v ->
            pulseView(v)
            jarvisRingMain.setMode(JarvisRingView.Mode.THINKING)
            requestPcSync(silent = false)
            handler.postDelayed({
                jarvisRingMain.setMode(if (JarvisCallService.isRunning) JarvisRingView.Mode.LISTENING else JarvisRingView.Mode.IDLE)
            }, 900L)
        }

        navChat.setOnClickListener { pulseView(it); selectTab(Tab.CHAT) }
        navTasks.setOnClickListener { pulseView(it); selectTab(Tab.TASKS) }
        navReminders.setOnClickListener {
            pulseView(it)
            selectTab(Tab.REMINDERS)
            requestPcSync(silent = true)
        }
        navControl.setOnClickListener {
            pulseView(it)
            selectTab(Tab.CONTROL)
            requestPcSync(silent = true)
        }
        btnOpenSetup.setOnClickListener {
            pulseView(it)
            selectTab(if (currentTab == Tab.SETUP) Tab.CHAT else Tab.SETUP)
        }

        // Chat
        btnToggleAiMode.setOnClickListener {
            pulseView(it)
            val next = !JarvisAppStore.isPhoneGeminiMode(this)
            JarvisAppStore.setPhoneGeminiMode(this, next)
            updateAiToggleUi()
        }
        btnToggleAutoSpeak.setOnClickListener {
            pulseView(it)
            val next = !JarvisAppStore.isAutoSpeak(this)
            JarvisAppStore.setAutoSpeak(this, next)
            if (!next) tts?.stop()
            updateAiToggleUi()
        }
        btnClearChat.setOnClickListener {
            pulseView(it)
            JarvisAppStore.clearChat(this)
            renderChatHistory()
        }
        btnMicChat.setOnClickListener {
            pulseView(it)
            startVoiceInput()
        }
        btnSendChat.setOnClickListener {
            pulseView(it)
            val txt = etChatInput.text.toString().trim()
            if (txt.isEmpty()) return@setOnClickListener
            etChatInput.setText("")
            sendChatMessage(txt)
        }
        etChatInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                btnSendChat.performClick()
                true
            } else false
        }

        chipMakeTask.setOnClickListener {
            pulseView(it)
            etChatInput.setText("Make a task to ")
            etChatInput.setSelection(etChatInput.text.length)
            etChatInput.requestFocus()
        }
        chipExplain.setOnClickListener {
            pulseView(it)
            etChatInput.setText("Explain ")
            etChatInput.setSelection(etChatInput.text.length)
            etChatInput.requestFocus()
        }
        chipFocus.setOnClickListener { pulseView(it); sendChatMessage("Start a 25 minute focus session") }
        chipCloseEdex.setOnClickListener { pulseView(it); sendChatMessage("Close eDEX") }
        chipLockPc.setOnClickListener { pulseView(it); sendChatMessage("Lock my PC") }

        // Tasks
        btnAddTask.setOnClickListener { pulseView(it); addTaskFromInput() }
        etTaskInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                addTaskFromInput()
                true
            } else false
        }
        btnClearDoneTasks.setOnClickListener {
            pulseView(it)
            JarvisAppStore.clearDoneTasksLocal(this)
            renderTasksList()
            updateTabBadges()
        }

        // Reminders
        btnSyncReminders.setOnClickListener { pulseView(it); requestPcSync(silent = false) }
        btnPickRemTime.setOnClickListener {
            pulseView(it)
            TimePickerDialog(
                this,
                { _, h, m ->
                    remHour24 = h
                    remMinute = m
                    updateRemTimeButtonLabel()
                },
                remHour24,
                remMinute,
                false
            ).show()
        }
        btnAddReminder.setOnClickListener { pulseView(it); addReminderFromUi() }

        // Control
        btnCtrlSync.setOnClickListener { pulseView(it); requestPcSync(silent = false) }
        btnCtrlOpenJarvis.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "jarvis_launch"), "Opening JARVIS on PC...") }
        btnCtrlCloseJarvis.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "jarvis_close"), "Closing JARVIS on PC...") }
        btnCtrlMuteMic.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "jarvis_mute"), "Muting PC mic...") }
        btnCtrlUnmuteMic.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "jarvis_unmute"), "Unmuting PC mic...") }
        btnCtrlLockPc.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "pc_lock"), "Locking PC screen...") }
        btnCtrlCloseEdex.setOnClickListener { pulseView(it); confirmCloseEdex() }
        btnModeGlobe.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "mode").put("value", "globe"), "Switched to Globe") }
        btnModeCrypto.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "mode").put("value", "crypto"), "Switched to Crypto") }
        btnModeChrono.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "mode").put("value", "chrono"), "Switched to Chrono") }
        btnFocus25m.setOnClickListener {
            pulseView(it)
            sendPcCommand(JSONObject().put("cmd", "focus_start").put("minutes", 25).put("task", "Deep Work"), "Starting 25m Focus")
        }
        btnStopwatch.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "chrono").put("op", "start_stopwatch"), "Stopwatch Started") }
        btnCtrlTestRing.setOnClickListener { pulseView(it); sendPcCommand(JSONObject().put("cmd", "test_ring"), "Triggering Test Ring...") }

        // Setup
        btnSaveGeminiKey.setOnClickListener {
            pulseView(it)
            val k = etGeminiKey.text.toString().trim()
            JarvisAppStore.saveGeminiKey(this, k)
            if (k.isNotEmpty()) JarvisAppStore.setPhoneGeminiMode(this, true)
            updateAiToggleUi()
            Toast.makeText(this, if (k.isEmpty()) "Gemini key cleared" else "Gemini key saved", Toast.LENGTH_SHORT).show()
        }
        btnToggleService.setOnClickListener {
            pulseView(it)
            if (JarvisCallService.isRunning) {
                stopService(Intent(this, JarvisCallService::class.java).apply {
                    action = JarvisCallService.ACTION_STOP
                })
                applyStatusUi("STANDBY")
            } else {
                requestNeededPermissionsAndStart()
            }
        }
        btnBatteryOpt.setOnClickListener { pulseView(it); openBatteryOptimizationPrompt() }
        btnOverlayPerm.setOnClickListener { pulseView(it); openOverlayPermissionPrompt() }
        btnTestCall.setOnClickListener {
            pulseView(it)
            val fmt = SimpleDateFormat("hh:mm a", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Asia/Kolkata")
            }
            startActivity(Intent(this, IncomingCallActivity::class.java).apply {
                putExtra(JarvisCallService.EXTRA_TITLE, "INCOMING CALL // J.A.R.V.I.S.")
                putExtra(
                    JarvisCallService.EXTRA_MESSAGE,
                    "Hey Sir, test reminder call from J.A.R.V.I.S. at ${fmt.format(Date())} IST."
                )
            })
        }
    }

    private fun selectTab(tab: Tab, animate: Boolean = true) {
        currentTab = tab
        val activeView = when (tab) {
            Tab.CHAT -> tabChat
            Tab.TASKS -> tabTasks
            Tab.REMINDERS -> tabReminders
            Tab.CONTROL -> tabControl
            Tab.SETUP -> tabSetup
        }

        listOf(tabChat, tabTasks, tabReminders, tabControl, tabSetup).forEach { v ->
            v.visibility = if (v == activeView) View.VISIBLE else View.GONE
        }
        if (animate) {
            activeView.alpha = 0f
            activeView.translationY = 12f
            activeView.animate().alpha(1f).translationY(0f).setDuration(150).start()
        }

        styleNavButton(navChat, tab == Tab.CHAT)
        styleNavButton(navTasks, tab == Tab.TASKS)
        styleNavButton(navReminders, tab == Tab.REMINDERS)
        styleNavButton(navControl, tab == Tab.CONTROL)
        btnOpenSetup.setTextColor(getColor(if (tab == Tab.SETUP) R.color.edex_green else R.color.edex_cyan))
    }

    private fun styleNavButton(btn: Button, active: Boolean) {
        btn.setBackgroundResource(if (active) R.drawable.hud_tab_active else R.drawable.hud_tab_idle)
        btn.setTextColor(getColor(if (active) R.color.edex_cyan else R.color.edex_muted))
    }

    private fun updateTabBadges() {
        val openTasks = JarvisAppStore.getTasks(this).count { !it.done }
        val activeRems = JarvisAppStore.getReminders(this).count { it.status == "scheduled" || it.status == "ringing" }
        navTasks.text = if (openTasks > 0) "TASKS ($openTasks)" else "TASKS"
        navReminders.text = if (activeRems > 0) "REMIND ($activeRems)" else "REMIND"
    }

    private fun updateAiToggleUi() {
        val usePhoneGemini = JarvisAppStore.isPhoneGeminiMode(this)
        btnToggleAiMode.text = if (usePhoneGemini) "AI: MOBILE GEMINI" else "AI: PC JARVIS"
        btnToggleAiMode.setTextColor(getColor(if (usePhoneGemini) R.color.edex_cyan else R.color.edex_amber))

        val autoSpeak = JarvisAppStore.isAutoSpeak(this)
        btnToggleAutoSpeak.text = if (autoSpeak) "VOICE: ON" else "VOICE: OFF"
        btnToggleAutoSpeak.setTextColor(getColor(if (autoSpeak) R.color.edex_green else R.color.edex_muted))
    }

    private fun startVoiceInput() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to J.A.R.V.I.S.")
            }
            speechLauncher.launch(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "Voice input unavailable on this device", Toast.LENGTH_SHORT).show()
        }
    }

    private fun sendChatMessage(text: String) {
        JarvisAppStore.appendChat(this, "USER", text)
        isWaitingForReply = true
        typingDotPhase = 0
        jarvisRingMain.setMode(JarvisRingView.Mode.THINKING)
        renderChatHistory()
        handler.removeCallbacks(typingRunnable)
        handler.postDelayed(typingRunnable, 320L)

        if (JarvisAppStore.isPhoneGeminiMode(this)) {
            GeminiAssistant.ask(this, text) { res ->
                runOnUiThread {
                    isWaitingForReply = false
                    handler.removeCallbacks(typingRunnable)
                    jarvisRingMain.setMode(
                        if (JarvisCallService.isRunning) JarvisRingView.Mode.LISTENING else JarvisRingView.Mode.IDLE
                    )
                    JarvisAppStore.appendChat(
                        this,
                        "JARVIS",
                        res.replyText,
                        res.explainTitle,
                        res.explainBullets,
                        res.explainHighlight
                    )
                    renderAllSyncedData()
                    if (res.ok && JarvisAppStore.isAutoSpeak(this) && ttsReady) {
                        tts?.speak(res.replyText, TextToSpeech.QUEUE_FLUSH, null, "jarvis_mobile_chat")
                    }
                }
            }
        } else {
            JarvisCallService.sendCommand(this, JSONObject().put("cmd", "chat").put("text", text)) { ok, err ->
                if (!ok) {
                    runOnUiThread {
                        isWaitingForReply = false
                        handler.removeCallbacks(typingRunnable)
                        jarvisRingMain.setMode(if (JarvisCallService.isRunning) JarvisRingView.Mode.LISTENING else JarvisRingView.Mode.IDLE)
                        JarvisAppStore.appendChat(this, "SYS", "Send failed: ${err ?: "Check Setup"}")
                        renderChatHistory()
                    }
                }
            }
        }
    }

    private fun addTaskFromInput() {
        val txt = etTaskInput.text.toString().trim()
        if (txt.isEmpty()) return
        etTaskInput.setText("")
        JarvisAppStore.addTaskLocal(this, txt)
        renderAllSyncedData()
    }

    private fun sendPcCommand(payload: JSONObject, toastMsg: String) {
        tvServiceStatus.text = "TX -> ${toastMsg.uppercase(Locale.US)}"
        tvServiceStatus.setTextColor(getColor(R.color.edex_amber))
        JarvisCallService.sendCommand(this, payload) { ok, err ->
            runOnUiThread {
                if (ok) {
                    Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, err ?: "PC relay not configured", Toast.LENGTH_SHORT).show()
                }
                handler.postDelayed({ refreshCurrentServiceUi() }, 1200L)
            }
        }
    }

    private fun requestPcSync(silent: Boolean) {
        JarvisCallService.sendCommand(this, JSONObject().put("cmd", "sync")) { ok, err ->
            if (!silent) {
                runOnUiThread {
                    Toast.makeText(this, if (ok) "Synced with PC" else (err ?: "Check Setup"), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun confirmCloseEdex() {
        AlertDialog.Builder(this)
            .setTitle("Shut Down eDEX-UI?")
            .setMessage("Run shutdown sequence and close eDEX-UI + JARVIS on your PC?")
            .setPositiveButton("CLOSE NOW") { _, _ ->
                sendPcCommand(JSONObject().put("cmd", "edex_close"), "Shutting down eDEX-UI...")
            }
            .setNegativeButton("CANCEL", null)
            .show()
    }

    private fun addReminderFromUi() {
        val msg = etRemMessage.text.toString().trim().ifEmpty { "Reminder" }
        val time24 = String.format(Locale.US, "%02d:%02d", remHour24, remMinute)
        etRemMessage.setText("")
        JarvisAppStore.addOfflineReminderLocal(this, msg, time24)
        renderAllSyncedData()
        sendPcCommand(
            JSONObject().put("cmd", "reminder_add").put("message", msg).put("time", time24),
            "Reminder set ($time24 IST)"
        )
    }

    private fun renderAllSyncedData() {
        renderChatHistory()
        renderTasksList()
        renderRemindersList()
        renderPcTelemetry()
        updateTabBadges()
    }

    private fun renderChatHistory() {
        llChatMessages.removeAllViews()
        val entries = JarvisAppStore.getChat(this)
        val dp = resources.displayMetrics.density

        if (entries.isEmpty() && !isWaitingForReply) {
            val welcomeBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((12 * dp).toInt(), (18 * dp).toInt(), (12 * dp).toInt(), (12 * dp).toInt())
            }

            val ring = JarvisRingView(this).apply {
                layoutParams = LinearLayout.LayoutParams((92 * dp).toInt(), (92 * dp).toInt()).apply {
                    bottomMargin = (10 * dp).toInt()
                }
                setMode(if (JarvisCallService.isRunning) JarvisRingView.Mode.LISTENING else JarvisRingView.Mode.IDLE)
            }

            val greet = TextView(this).apply {
                text = "AT YOUR SERVICE, SIR"
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.edex_cyan))
                gravity = Gravity.CENTER
            }
            val sub = TextView(this).apply {
                text = "Tap a starter prompt or press 🎤 to talk"
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(getColor(R.color.edex_muted))
                gravity = Gravity.CENTER
                setPadding(0, (4 * dp).toInt(), 0, (14 * dp).toInt())
            }

            welcomeBox.addView(ring)
            welcomeBox.addView(greet)
            welcomeBox.addView(sub)

            val starters = listOf(
                "Explain black holes in 3 bullet points" to "✦ Explain Black Holes cleanly",
                "Make a task to finish studying today" to "✦ Create an interactive Task",
                "Remind me in 30 minutes to stretch" to "✦ Set an Offline + PC IST Reminder",
                "Plan a focused 2 hour study schedule" to "✦ Generate a Study Schedule"
            )
            for ((prompt, label) in starters) {
                val cardBtn = Button(this).apply {
                    text = label
                    textSize = 11.5f
                    typeface = Typeface.MONOSPACE
                    isAllCaps = false
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setTextColor(getColor(R.color.edex_white))
                    setBackgroundResource(R.drawable.hud_btn_cyan)
                    setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        (40 * dp).toInt()
                    ).apply { bottomMargin = (7 * dp).toInt() }
                    setOnClickListener {
                        pulseView(this)
                        sendChatMessage(prompt)
                    }
                }
                welcomeBox.addView(cardBtn)
            }
            llChatMessages.addView(welcomeBox)
            return
        }

        val maxW = (resources.displayMetrics.widthPixels * 0.78f).toInt()
        for (item in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * dp).toInt() }
                gravity = when (item.sender) {
                    "USER" -> Gravity.END
                    "JARVIS" -> Gravity.START
                    else -> Gravity.CENTER_HORIZONTAL
                }
            }

            val bubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((11 * dp).toInt(), (8 * dp).toInt(), (11 * dp).toInt(), (8 * dp).toInt())
                setBackgroundResource(
                    when (item.sender) {
                        "USER" -> R.drawable.hud_bubble_user
                        "JARVIS" -> R.drawable.hud_bubble_jarvis
                        else -> R.drawable.hud_chip_bg
                    }
                )
                minimumWidth = (80 * dp).toInt()

                addView(TextView(this@MainActivity).apply {
                    text = "${item.sender}  ${item.timeIst}"
                    textSize = 9.5f
                    typeface = Typeface.MONOSPACE
                    setTextColor(
                        getColor(
                            when (item.sender) {
                                "USER" -> R.color.edex_cyan
                                "JARVIS" -> R.color.edex_green
                                else -> R.color.edex_amber
                            }
                        )
                    )
                })
                if (item.text.isNotEmpty()) {
                    addView(TextView(this@MainActivity).apply {
                        text = item.text
                        textSize = 12.5f
                        maxWidth = maxW
                        typeface = Typeface.MONOSPACE
                        setTextColor(getColor(R.color.edex_white))
                    })
                }
                if (item.explainTitle.isNotEmpty()) {
                    val cardBox = LinearLayout(this@MainActivity).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding((9 * dp).toInt(), (7 * dp).toInt(), (9 * dp).toInt(), (7 * dp).toInt())
                        setBackgroundResource(R.drawable.hud_card_bg)
                        layoutParams = LinearLayout.LayoutParams(maxW, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = (6 * dp).toInt()
                        }
                        addView(TextView(this@MainActivity).apply {
                            text = item.explainTitle.uppercase(Locale.US)
                            textSize = 11f
                            typeface = Typeface.MONOSPACE
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(getColor(R.color.edex_cyan))
                        })
                        for (b in item.explainBullets) {
                            addView(TextView(this@MainActivity).apply {
                                text = "• $b"
                                textSize = 11.5f
                                typeface = Typeface.MONOSPACE
                                setTextColor(getColor(R.color.edex_white))
                            })
                        }
                        if (item.explainHighlight.isNotEmpty()) {
                            addView(TextView(this@MainActivity).apply {
                                text = item.explainHighlight
                                textSize = 11f
                                typeface = Typeface.MONOSPACE
                                setTextColor(getColor(R.color.edex_green))
                                setPadding(0, (4 * dp).toInt(), 0, 0)
                            })
                        }
                    }
                    addView(cardBox)
                }
            }

            row.addView(bubble)
            llChatMessages.addView(row)
        }

        if (isWaitingForReply) {
            val thinkingBubble = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((11 * dp).toInt(), (8 * dp).toInt(), (11 * dp).toInt(), (8 * dp).toInt())
                setBackgroundResource(R.drawable.hud_bubble_jarvis)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * dp).toInt() }
                addView(TextView(this@MainActivity).apply {
                    tag = "typing_indicator_text"
                    text = "COMPUTING RESPONSE..."
                    textSize = 11.5f
                    typeface = Typeface.MONOSPACE
                    setTextColor(getColor(R.color.edex_cyan))
                })
            }
            llChatMessages.addView(thinkingBubble)
        }

        scrollChat.post { scrollChat.fullScroll(View.FOCUS_DOWN) }
    }

    private fun renderTasksList() {
        llTasksList.removeAllViews()
        val list = JarvisAppStore.getTasks(this)
        val total = list.size
        val doneCount = list.count { it.done }
        val pct = if (total > 0) (doneCount * 100 / total) else 0
        tvTaskProgress.text = "TASKS // $doneCount / $total COMPLETED ($pct%)"
        pbTaskProgress.progress = pct

        if (list.isEmpty()) {
            llTasksList.addView(TextView(this).apply {
                text = "No tasks queued.\nAdd one above or ask JARVIS: \"Make a task...\""
                setTextColor(getColor(R.color.edex_muted))
                textSize = 12f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(12, 40, 12, 12)
            })
            return
        }

        val dp = resources.displayMetrics.density
        for (task in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (task.done) R.drawable.hud_btn_accept else R.drawable.hud_card_bg)
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (7 * dp).toInt() }
            }

            val label = TextView(this).apply {
                text = "${if (task.done) "☑" else "☐"}  ${task.text}"
                textSize = 13f
                typeface = Typeface.MONOSPACE
                paintFlags = if (task.done) (paintFlags or Paint.STRIKE_THRU_TEXT_FLAG) else (paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv())
                setTextColor(getColor(if (task.done) R.color.edex_green else R.color.edex_white))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    pulseView(row)
                    JarvisAppStore.toggleTaskLocal(this@MainActivity, task.id)
                    renderAllSyncedData()
                }
            }

            val delBtn = Button(this).apply {
                text = "×"
                textSize = 14f
                setBackgroundResource(R.drawable.hud_btn_decline)
                setTextColor(getColor(R.color.edex_red))
                minWidth = 0
                layoutParams = LinearLayout.LayoutParams((36 * dp).toInt(), (32 * dp).toInt())
                setOnClickListener {
                    pulseView(this)
                    JarvisAppStore.deleteTaskLocal(this@MainActivity, task.id)
                    renderAllSyncedData()
                }
            }

            row.addView(label)
            row.addView(delBtn)
            llTasksList.addView(row)
        }
    }

    private fun renderRemindersList() {
        llRemindersList.removeAllViews()
        val list = JarvisAppStore.getReminders(this)
        if (list.isEmpty()) {
            llRemindersList.addView(TextView(this).apply {
                text = "No IST reminders yet."
                setTextColor(getColor(R.color.edex_muted))
                textSize = 12f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                setPadding(12, 36, 12, 12)
            })
            return
        }

        val dp = resources.displayMetrics.density
        for (rem in list.reversed()) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.hud_card_bg)
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }

            val info = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@MainActivity).apply {
                    text = "${rem.timeLabelIst}  [${rem.status.uppercase(Locale.US)}]"
                    textSize = 11f
                    typeface = Typeface.MONOSPACE
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(
                        getColor(
                            when (rem.status) {
                                "ringing" -> R.color.edex_amber
                                "scheduled" -> R.color.edex_green
                                else -> R.color.edex_muted
                            }
                        )
                    )
                })
                addView(TextView(this@MainActivity).apply {
                    text = rem.message
                    textSize = 13f
                    typeface = Typeface.MONOSPACE
                    setTextColor(getColor(R.color.edex_white))
                })
            }

            val actionBtn = Button(this).apply {
                val isRinging = rem.status == "ringing"
                text = if (isRinging) "STOP" else "DEL"
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setBackgroundResource(R.drawable.hud_btn_decline)
                setTextColor(getColor(if (isRinging) R.color.edex_amber else R.color.edex_red))
                layoutParams = LinearLayout.LayoutParams((62 * dp).toInt(), (34 * dp).toInt())
                setOnClickListener {
                    pulseView(this)
                    val cmdName = if (isRinging) "reminder_dismiss" else "reminder_delete"
                    sendPcCommand(JSONObject().put("cmd", cmdName).put("id", rem.id), "Updating reminder...")
                }
            }

            card.addView(info)
            card.addView(actionBtn)
            llRemindersList.addView(card)
        }
    }

    private fun renderPcTelemetry() {
        val s = JarvisAppStore.getPcState(this)
        if (s.lastSyncMs == 0L) {
            tvPcMetrics.text = "PC: TAP RING TO SYNC"
            tvCtrlTelemetry.text = "Tap SYNC NOW to check your home PC, CPU/RAM & JARVIS status."
            return
        }
        val cpuStr = String.format(Locale.US, "%.0f%%", s.cpuPct)
        val ramStr = String.format(Locale.US, "%.0f%%", s.ramPct)
        val jStr = if (s.jarvisRunning) "ONLINE" else "CLOSED"
        tvPcMetrics.text = "CPU $cpuStr · RAM $ramStr"
        tvCtrlTelemetry.text =
            "eDEX-UI   : ONLINE (${s.mode.uppercase(Locale.US)} MODE)\n" +
            "J.A.R.V.I.S: $jStr\n" +
            "CPU / RAM : $cpuStr / $ramStr\n" +
            "PC CLOCK  : ${s.istTime}"

        btnModeGlobe.setTextColor(getColor(if (s.mode == "globe") R.color.edex_green else R.color.edex_cyan))
        btnModeCrypto.setTextColor(getColor(if (s.mode == "crypto") R.color.edex_green else R.color.edex_cyan))
        btnModeChrono.setTextColor(getColor(if (s.mode == "chrono") R.color.edex_green else R.color.edex_cyan))
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(JarvisCallService.ACTION_STATUS_UPDATE)
            addAction(JarvisCallService.ACTION_DATA_UPDATED)
        }
        ContextCompat.registerReceiver(
            this,
            statusReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        handler.post(clockRunnable)
        refreshCurrentServiceUi()
        renderAllSyncedData()
    }

    override fun onStop() {
        handler.removeCallbacks(clockRunnable)
        try {
            unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    private fun updateIstClock() {
        val tz = TimeZone.getTimeZone("Asia/Kolkata")
        val timeFmt = SimpleDateFormat("HH:mm:ss 'IST'", Locale.US).apply { timeZone = tz }
        tvClockIst.text = timeFmt.format(Date())
    }

    private fun requestNeededPermissionsAndStart() {
        val toRequest = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                toRequest.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            toRequest.add(Manifest.permission.RECORD_AUDIO)
        }

        if (toRequest.isNotEmpty()) {
            permissionLauncher.launch(toRequest.toTypedArray())
        } else {
            startArmedServiceIfValid()
        }
    }

    private fun startArmedServiceIfValid() {
        val topic = etTopic.text.toString().trim()
        if (!topicPattern.matches(topic)) {
            Toast.makeText(this, "Topic must be 6-64 chars (letters, numbers, _ or -)", Toast.LENGTH_LONG).show()
            return
        }

        getSharedPreferences(JarvisCallService.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(JarvisCallService.KEY_TOPIC, topic)
            .apply()

        ContextCompat.startForegroundService(
            this,
            Intent(this, JarvisCallService::class.java).apply { action = JarvisCallService.ACTION_START }
        )
        applyStatusUi("CONNECTING")
        Toast.makeText(this, "Listener armed on $topic", Toast.LENGTH_SHORT).show()
    }

    private fun refreshCurrentServiceUi() {
        updatePermissionButtonsUi()
        if (JarvisCallService.isRunning) {
            applyStatusUi(JarvisCallService.currentStatus)
        } else {
            applyStatusUi("STANDBY")
        }
    }

    private fun applyStatusUi(status: String) {
        tvServiceStatus.text = "STATUS: $status"
        if (isWaitingForReply) {
            jarvisRingMain.setMode(JarvisRingView.Mode.THINKING)
            return
        }
        if (JarvisCallService.isRunning || status.startsWith("LINKED") || status == "CONNECTING" || status == "RECONNECTING") {
            btnToggleService.text = "STOP LISTENER"
            jarvisRingMain.setMode(JarvisRingView.Mode.LISTENING)
            tvServiceStatus.setTextColor(
                getColor(if (status.startsWith("LINKED")) R.color.edex_green else R.color.edex_cyan)
            )
        } else {
            btnToggleService.text = "SAVE & ARM LISTENER"
            jarvisRingMain.setMode(JarvisRingView.Mode.IDLE)
            tvServiceStatus.setTextColor(getColor(R.color.edex_muted))
        }
    }

    private fun updatePermissionButtonsUi() {
        val overlayOk = Settings.canDrawOverlays(this)
        btnOverlayPerm.text = if (overlayOk) "APPEAR ON TOP: ENABLED (OK)" else "ENABLE APPEAR ON TOP (LOCK SCREEN)"
        btnOverlayPerm.setTextColor(getColor(if (overlayOk) R.color.edex_green else R.color.edex_amber))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        btnBatteryOpt.text = if (batteryOk) "BACKGROUND BATTERY: UNRESTRICTED (OK)" else "ALLOW BACKGROUND (BATTERY)"
        btnBatteryOpt.setTextColor(getColor(if (batteryOk) R.color.edex_green else R.color.edex_cyan))
    }

    private fun openOverlayPermissionPrompt() {
        try {
            if (Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Appear on top already enabled", Toast.LENGTH_SHORT).show()
                return
            }
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
        }
    }

    private fun openBatteryOptimizationPrompt() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                Toast.makeText(this, "Background mode already unrestricted", Toast.LENGTH_SHORT).show()
                return
            }
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
            }
        }
    }
}
