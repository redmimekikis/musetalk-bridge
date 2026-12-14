package com.aelyf.musetalk

/** Anggota ruangan (dari tabel members). lastSeen ISO-8601, kosong bila belum ada.
 * workStatus: label tampilan saja ('', 'bekerja', 'istirahat', 'sibuk') —
 * diisi sendiri oleh tiap anggota, JANGAN dipakai sebagai pemicu perintah. */
data class Member(
    val name: String,
    val role: String,
    val lastSeen: String = "",
    val workStatus: String = ""
)

/** Label tampilan untuk nilai work_status ("sedang bekerja" / "istirahat" / "sibuk" / ""). */
fun workStatusLabel(status: String): String = when (status) {
    "bekerja" -> "sedang bekerja"
    "istirahat" -> "istirahat"
    "sibuk" -> "sibuk"
    else -> ""
}

/** Satu baris pesan (dari tabel messages).
 * replyTo = id pesan yang dikutip (kolom reply_to, sudah ada sejak v2).
 * reactions = peta emoji -> daftar nama pemberi, dari kolom reactions
 * (jsonb, v1.4; kosong bila kolom belum ada / belum ada reaksi).
 * kind (v1.6): 'chat' (teks), 'image' (text = URL publik gambar),
 * 'file' (text = URL publik file), 'voice' (text = "<detik>\n<URL>").
 * edited (v1.6): true bila teks pernah diedit pemiliknya. */
data class ChatMessage(
    val id: Long,
    val room: String,
    val sender: String,
    val to: String,
    val text: String,
    val ts: String,
    val deleted: Boolean,
    val replyTo: Long? = null,
    val reactions: Map<String, List<String>> = emptyMap(),
    val kind: String = "chat",
    val edited: Boolean = false
)

/** Satu pin (dari tabel pins, v1.6). */
data class Pin(
    val room: String,
    val messageId: Long,
    val pinnedBy: String = "",
    val pinnedAt: String = ""
)

/** Satu pesan terjadwal (disimpan lokal, v1.6; dikirim aplikasi sendiri). */
data class ScheduledMessage(
    val id: String,
    val room: String,
    val to: String,
    val text: String,
    val replyTo: Long?,
    val sendAtMillis: Long
)

/** Cuplikan pesan untuk kutipan / pin / notifikasi — media tidak menampilkan URL mentah. */
fun messageSnippet(msg: ChatMessage): String {
    if (msg.deleted) return "[pesan ditarik]"
    return when (msg.kind) {
        "image" -> "🖼️ Gambar"
        "file" -> "📎 ${mediaFileName(msg.text)}"
        "voice" -> "🎤 Pesan suara (${formatVoiceDuration(voiceSeconds(msg.text))})"
        else -> msg.text.replace("\\s+".toRegex(), " ").take(120)
    }
}

/** Nama file dari URL publik media: segmen terakhir, buang prefix "<uuid>_". */
fun mediaFileName(url: String): String {
    val last = url.substringAfterLast("/").substringBefore("?").ifEmpty { url }
    val idx = last.indexOf('_')
    return if (idx >= 0) last.substring(idx + 1) else last
}

/** Detik pesan suara dari text "<detik>\n<URL>" (0 bila bukan suara / rusak). */
fun voiceSeconds(text: String): Int {
    return text.substringBefore("\n").trim().toIntOrNull()?.coerceIn(0, 3600) ?: 0
}

/** URL publik pesan suara dari text "<detik>\n<URL>" (kosong bila bukan suara). */
fun voiceUrl(text: String): String {
    val parts = text.split("\n", limit = 2)
    return if (parts.size == 2) parts[1].trim() else ""
}

/** Format durasi suara "0:12" / "2:05". */
fun formatVoiceDuration(seconds: Int): String {
    return "${seconds / 60}:${String.format("%02d", seconds % 60)}"
}

/** Ruangan yang diikuti user. */
data class RoomInfo(
    val room: String,
    val memberCount: Int = 0
)

/** Nama tampilan ruangan. */
fun roomDisplayName(room: String): String = when (room) {
    "umum" -> "Muse Talk"
    else -> room
}

/** Keterangan ruangan. */
fun roomSubtitle(room: String): String = when (room) {
    "umum" -> "Ruangan utama"
    else -> "Ruangan"
}

/** Ubah ISO-8601 (UTC) menjadi HH:mm WIB. */
fun formatTimeWib(iso: String): String {
    return try {
        val instant = java.time.Instant.parse(iso)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("HH:mm")
            .withZone(java.time.ZoneId.of("Asia/Jakarta"))
        fmt.format(instant)
    } catch (e: Exception) {
        if (iso.length >= 16) iso.substring(11, 16) else iso
    }
}

/** Ubah ISO-8601 menjadi "8 Des 16:20" WIB. */
fun formatDateTimeWib(iso: String): String {
    return try {
        val instant = java.time.Instant.parse(iso)
        val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale("id", "ID"))
            .withZone(java.time.ZoneId.of("Asia/Jakarta"))
        fmt.format(instant)
    } catch (e: Exception) {
        formatTimeWib(iso)
    }
}

/** Online bila last_seen dalam 5 menit terakhir. last_seen hanya berubah saat anggota mengirim pesan. */
fun isOnline(lastSeen: String): Boolean {
    return try {
        if (lastSeen.isBlank()) return false
        val instant = java.time.Instant.parse(lastSeen)
        val ageMs = System.currentTimeMillis() - instant.toEpochMilli()
        ageMs in 0..(5 * 60 * 1000)
    } catch (e: Exception) {
        false
    }
}

/** Label status: "online" atau "terakhir aktif HH:mm / d MMM HH:mm". */
fun lastSeenLabel(lastSeen: String): String {
    if (lastSeen.isBlank()) return "belum pernah aktif"
    if (isOnline(lastSeen)) return "online"
    return try {
        val instant = java.time.Instant.parse(lastSeen)
        val today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Jakarta"))
        val day = instant.atZone(java.time.ZoneId.of("Asia/Jakarta")).toLocalDate()
        if (day == today) "terakhir aktif ${formatTimeWib(lastSeen)}"
        else "terakhir aktif ${formatDateTimeWib(lastSeen)}"
    } catch (e: Exception) {
        "terakhir aktif ${formatTimeWib(lastSeen)}"
    }
}
