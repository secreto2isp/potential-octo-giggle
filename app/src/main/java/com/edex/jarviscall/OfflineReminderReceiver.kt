package com.edex.jarviscall

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager

/** Fires synced/offline IST reminders via AlarmManager even if Wi-Fi & Mobile Data are turned OFF. */
class OfflineReminderReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val msg = intent.getStringExtra(JarvisCallService.EXTRA_MESSAGE)?.takeIf { it.isNotBlank() }
            ?: "Hey Sir, your scheduled reminder is going off."
        val title = intent.getStringExtra(JarvisCallService.EXTRA_TITLE) ?: "INCOMING CALL // J.A.R.V.I.S."

        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        @Suppress("DEPRECATION")
        val wl = pm.newWakeLock(
            PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                PowerManager.ACQUIRE_CAUSES_WAKEUP or
                PowerManager.ON_AFTER_RELEASE,
            "JarvisCallLink:OfflineAlarm"
        )
        wl.acquire(15_000L)

        CallRingtoneManager.start(context)

        val callIntent = Intent(context, IncomingCallActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(JarvisCallService.EXTRA_TITLE, title)
            putExtra(JarvisCallService.EXTRA_MESSAGE, msg)
        }
        try {
            context.startActivity(callIntent)
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val REQ_BASE = 4100

        fun syncOfflineAlarms(context: Context, reminders: List<ReminderEntry>) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val now = System.currentTimeMillis()

            // Cancel previous slots cleanly before re-arming active future reminders
            for (slot in 0 until 15) {
                val pi = PendingIntent.getBroadcast(
                    context,
                    REQ_BASE + slot,
                    Intent(context, OfflineReminderReceiver::class.java),
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pi != null) am.cancel(pi)
            }

            val upcoming = reminders
                .filter { it.status == "scheduled" && it.targetEpochMs > now + 2000 }
                .take(15)

            upcoming.forEachIndexed { idx, rem ->
                val msg = "Hey Sir, your reminder for ${rem.message} at ${rem.timeLabelIst} is going off."
                val intent = Intent(context, OfflineReminderReceiver::class.java).apply {
                    putExtra(JarvisCallService.EXTRA_TITLE, "INCOMING CALL // J.A.R.V.I.S.")
                    putExtra(JarvisCallService.EXTRA_MESSAGE, msg)
                }
                val pi = PendingIntent.getBroadcast(
                    context,
                    REQ_BASE + idx,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val showIntent = PendingIntent.getActivity(
                    context,
                    REQ_BASE + idx,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )

                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        am.setAlarmClock(AlarmManager.AlarmClockInfo(rem.targetEpochMs, showIntent), pi)
                    } else {
                        am.setExact(AlarmManager.RTC_WAKEUP, rem.targetEpochMs, pi)
                    }
                } catch (_: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, rem.targetEpochMs, pi)
                } catch (_: Exception) {
                }
            }
        }
    }
}
