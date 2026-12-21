package com.edex.jarviscall

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class IncomingCallActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    private lateinit var jarvisRingCall: JarvisRingView
    private lateinit var tvCallTime: TextView
    private lateinit var tvCallState: TextView
    private lateinit var tvReminderMessage: TextView
    private lateinit var layoutCallButtons: LinearLayout
    private lateinit var btnAccept: Button
    private lateinit var btnDecline: Button
    private lateinit var btnEndCall: Button

    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeak = false
    private var callAccepted = false
    private var spokenMessage: String = "Hey Sir, your scheduled reminder is going off."

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableLockScreenWake()
        setContentView(R.layout.activity_incoming_call)

        jarvisRingCall = findViewById(R.id.jarvisRingCall)
        tvCallTime = findViewById(R.id.tvCallTime)
        tvCallState = findViewById(R.id.tvCallState)
        tvReminderMessage = findViewById(R.id.tvReminderMessage)
        layoutCallButtons = findViewById(R.id.layoutCallButtons)
        btnAccept = findViewById(R.id.btnAccept)
        btnDecline = findViewById(R.id.btnDecline)
        btnEndCall = findViewById(R.id.btnEndCall)

        tts = TextToSpeech(this, this)
        applyCallIntent(intent)

        btnAccept.setOnClickListener { acceptCall() }
        btnDecline.setOnClickListener { hangUp() }
        btnEndCall.setOnClickListener { hangUp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyCallIntent(intent)
    }

    override fun onDestroy() {
        CallRingtoneManager.stop()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun applyCallIntent(callIntent: Intent?) {
        spokenMessage = callIntent?.getStringExtra(JarvisCallService.EXTRA_MESSAGE)
            ?.takeIf { it.isNotBlank() }
            ?: "Hey Sir, your scheduled reminder is going off."

        tvReminderMessage.text = spokenMessage
        updateIstTimestamp()
        CallRingtoneManager.dismissCallNotification(this)

        val autoAccept = callIntent?.getBooleanExtra(JarvisCallService.EXTRA_AUTO_ACCEPT, false) == true
        if (autoAccept) {
            acceptCall()
        } else {
            jarvisRingCall.setMode(JarvisRingView.Mode.RINGING)
            CallRingtoneManager.start(this)
        }
    }

    @Suppress("DEPRECATION")
    private fun enableLockScreenWake() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
    }

    private fun updateIstTimestamp() {
        val fmt = SimpleDateFormat("hh:mm:ss a 'IST'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Kolkata")
        }
        tvCallTime.text = "${fmt.format(Date())} // PRIORITY 5"
    }

    private fun acceptCall() {
        if (callAccepted) return
        callAccepted = true
        CallRingtoneManager.stop()
        CallRingtoneManager.dismissCallNotification(this)

        jarvisRingCall.setMode(JarvisRingView.Mode.SPEAKING)
        tvCallState.text = "ACTIVE // SPEAKING REMINDER"
        tvCallState.setTextColor(getColor(R.color.edex_green))
        layoutCallButtons.visibility = View.GONE
        btnEndCall.visibility = View.VISIBLE

        handler.postDelayed({
            if (ttsReady) {
                speakReminder()
            } else {
                pendingSpeak = true
            }
        }, 180L)
    }

    private fun speakReminder() {
        val engine = tts ?: return
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                runOnUiThread {
                    tvCallState.text = "DELIVERED // STANDING BY"
                    jarvisRingCall.setMode(JarvisRingView.Mode.LISTENING)
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {}
        })
        engine.speak(spokenMessage, TextToSpeech.QUEUE_FLUSH, null, "jarvis_reminder_utterance")
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            val inLocale = Locale("en", "IN")
            val res = tts?.setLanguage(inLocale)
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.setLanguage(Locale.UK)
            }
            tts?.setSpeechRate(0.96f)
            ttsReady = true
            if (pendingSpeak) {
                pendingSpeak = false
                speakReminder()
            }
        }
    }

    private fun hangUp() {
        CallRingtoneManager.stop()
        CallRingtoneManager.dismissCallNotification(this)
        finish()
    }
}
