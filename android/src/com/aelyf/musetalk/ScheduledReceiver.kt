package com.aelyf.musetalk

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Penerima alarm pesan terjadwal (v1.6) + BOOT_COMPLETED (jadwalkan ulang).
 * Mengirim sebagai user aplikasi sendiri lewat Supabase.postMessage
 * (refresh token sudah ditangani restAuthed). Pesan yang gagal terkirim
 * tetap tersimpan di ScheduledStore untuk dikirim manual.
 */
class ScheduledReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SEND_SCHEDULED = "com.aelyf.musetalk.SEND_SCHEDULED"
        const val EXTRA_ID = "scheduled_id"

        private fun pendingIntent(context: Context, id: String): PendingIntent {
            val intent = Intent(context, ScheduledReceiver::class.java).apply {
                action = ACTION_SEND_SCHEDULED
                putExtra(EXTRA_ID, id)
            }
            return PendingIntent.getBroadcast(
                context, id.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /**
         * Pasang alarm untuk satu pesan terjadwal. Mengembalikan true bila
         * alarm exact berhasil dipasang; false bila exact tidak diizinkan
         * (fallback setAndAllowWhileIdle — bisa telat beberapa menit).
         */
        fun schedule(context: Context, msg: ScheduledMessage): Boolean {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pending = pendingIntent(context, msg.id)
            val exactOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                am.canScheduleExactAlarms()
            } else {
                true
            }
            if (exactOk) {
                am.setExactAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, msg.sendAtMillis, pending
                )
            } else {
                am.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP, msg.sendAtMillis, pending
                )
            }
            return exactOk
        }

        /** Batalkan alarm satu pesan terjadwal. */
        fun cancel(context: Context, id: String) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pendingIntent(context, id))
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            // Perangkat baru menyala: jadwalkan ulang semua yang masih menunggu.
            for (msg in ScheduledStore.list(context)) {
                schedule(context, msg)
            }
            return
        }
        if (intent.action != ACTION_SEND_SCHEDULED) return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val msg = ScheduledStore.get(context, id) ?: return
        Session.init(context)
        try {
            Supabase.postMessage(msg.room, msg.to, msg.text, msg.replyTo)
            ScheduledStore.remove(context, id)
            Notifications.showScheduled(context, true, msg.room)
        } catch (e: Exception) {
            // Gagal (mis. jaringan/sesi): pesan tetap tersimpan, beri tahu user.
            Notifications.showScheduled(context, false, msg.room)
        }
    }
}
