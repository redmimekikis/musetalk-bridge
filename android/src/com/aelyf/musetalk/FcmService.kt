package com.aelyf.musetalk

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * Penerima push Firebase (FCM) — v1.7.
 *
 * Pengirim server mengirim pesan DATA saja (bukan payload "notification"),
 * jadi SDK tidak menampilkan apa pun sendiri; semua notifikasi ditampilkan
 * di sini lewat Notifications.showMessage (channel yang sama dengan
 * PollService), supaya tampilan + perilaku ketuk-untuk-buka konsisten.
 *
 * Aturan yang sama dengan PollService:
 * - ruangan yang dibisukan (MutePrefs, v1.6) -> JANGAN tampilkan.
 * - ruangan yang sedang terbuka di foreground (ChatActivity.openRoom)
 *   -> lewati, pesannya sudah terlihat di layar.
 * - pesan sendiri / pesan yang ditarik -> lewati.
 *
 * onNewToken: token baru didaftarkan ke tabel member_tokens supaya
 * pengirim tahu ke perangkat mana push harus dikirim. Diam-diam bila
 * gagal (dicoba lagi saat aplikasi dibuka).
 */
class FcmService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        try {
            Session.init(this)
            Notifications.createChannels(this)
        } catch (e: Exception) {
        }
        val data = message.data
        val room = data["room"] ?: return
        val sender = data["from"] ?: ""
        val to = data["to"] ?: ""
        val text = data["text"] ?: ""
        val kind = data["kind"] ?: "chat"
        val messageId = data["message_id"]?.toLongOrNull() ?: 0L
        if (data["deleted"] == "true") return
        if (sender.isEmpty() || sender == Session.name) return
        // Jangan beri notifikasi bila user sedang melihat chat ini.
        if (ChatActivity.openRoom == room) return
        // Ruangan yang dibisukan (v1.6): lewati notifikasi ini.
        if (MutePrefs.isMuted(this, room)) return
        val msg = ChatMessage(
            id = messageId, room = room, sender = sender, to = to,
            text = text, ts = "", deleted = false, kind = kind
        )
        val mentionsMe = kind == "chat" &&
            Session.name.isNotEmpty() &&
            text.contains("@${Session.name}", ignoreCase = true)
        val snippet = when {
            mentionsMe -> getString(R.string.mention_you, text)
            to.isNotEmpty() && to != Supabase.BROADCAST_TO -> {
                "DM untuk $to: ${messageSnippet(msg)}"
            }
            else -> messageSnippet(msg)
        }
        Notifications.showMessage(this, room, sender, snippet)
    }

    override fun onNewToken(token: String) {
        // Token baru (instal ulang / rotasi): daftarkan diam-diam.
        try {
            Session.init(this)
            FcmTokenRegistrar.register(token, this)
        } catch (e: Exception) {
        }
    }
}
