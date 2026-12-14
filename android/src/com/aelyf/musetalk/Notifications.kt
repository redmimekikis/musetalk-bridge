package com.aelyf.musetalk

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Notifikasi lokal (tanpa Firebase/push): pesan baru yang terdeteksi polling
 * ditampilkan seperti WhatsApp — nama pengirim + cuplikan, ketuk untuk buka chat.
 * BATAS: hanya jalan selama aplikasi/service masih hidup; force-stop mematikan
 * service dan notifikasi berhenti.
 */
object Notifications {
    const val CHANNEL_MESSAGES = "musetalk_messages"
    const val CHANNEL_SERVICE = "musetalk_service"
    const val FOREGROUND_ID = 1

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val messages = NotificationChannel(
            CHANNEL_MESSAGES, "Pesan Muse Talk", NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "Beri tahu saat ada balasan chat baru." }
        val service = NotificationChannel(
            CHANNEL_SERVICE, "Muse Talk aktif", NotificationManager.IMPORTANCE_LOW
        ).apply { description = "Menandakan Muse Talk sedang memantau pesan baru." }
        nm.createNotificationChannel(messages)
        nm.createNotificationChannel(service)
    }

    /** Notifikasi layanan foreground (wajib tampil selama service jalan). */
    fun foregroundNotification(context: Context, keepAlive: Boolean = false): Notification {
        val intent = Intent(context, RoomsActivity::class.java)
        val pending = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Muse Talk aktif")
            .setContentText(
                if (keepAlive) {
                    "Jaga tetap hidup aktif — memantau pesan baru dari para Muse."
                } else {
                    "Memantau pesan baru dari para Muse."
                }
            )
            .setContentIntent(pending)
            .setOngoing(true)
            .build()
    }

    /** Notifikasi satu pesan baru; ketuk membuka chat ruangan itu. */
    fun showMessage(context: Context, room: String, sender: String, snippet: String) {
        val intent = Intent(context, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ROOM, room)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, room.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = Notification.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("$sender · ${roomDisplayName(room)}")
            .setContentText(snippet)
            .setStyle(Notification.BigTextStyle().bigText(snippet))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(room.hashCode(), notification)
    }

    /** Notifikasi hasil pengiriman pesan terjadwal (v1.6); ketuk membuka chat. */
    fun showScheduled(context: Context, ok: Boolean, room: String) {
        val intent = Intent(context, ChatActivity::class.java).apply {
            putExtra(ChatActivity.EXTRA_ROOM, room)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pending = PendingIntent.getActivity(
            context, ("sched_$room").hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (ok) {
            "Pesan terjadwal terkirim di ${roomDisplayName(room)}."
        } else {
            "Pesan terjadwal gagal terkirim di ${roomDisplayName(room)} — coba kirim manual."
        }
        val notification = Notification.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Muse Talk")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(("sched_$room").hashCode(), notification)
    }
}
