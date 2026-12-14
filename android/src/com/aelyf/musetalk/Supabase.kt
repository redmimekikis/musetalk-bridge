package com.aelyf.musetalk

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Random

/** Galat API Supabase (dipakai untuk membedakan sesi habis vs jaringan). */
class ApiException(message: String, val status: Int = 0) : Exception(message)
class AuthExpiredException : Exception("Sesi habis, silakan masuk lagi.")
class NetworkException(message: String) : Exception(message)

/** Hasil masuk Auth. */
data class AuthResult(
    val accessToken: String,
    val refreshToken: String,
    val expiresIn: Long,
    val userId: String
)

/**
 * Klien Supabase (Auth + REST) mengikuti bridge2.py yang sudah terbukti jalan.
 * Semua panggilan memakai header apikey + Authorization Bearer.
 * Token tidak pernah ditulis ke log.
 */
object Supabase {

    private const val TIMEOUT_MS = 30000

    /**
     * Apakah kolom reactions sudah ada di tabel messages (migrasi v1.4).
     * Bila select dengan reactions gagal (HTTP 400 — kolom belum ada),
     * aplikasi jatuh kembali ke select tanpa reactions dan menandai ini
     * supaya polling 10 detik tidak mengulang dua kali tiap putaran.
     * Direset tiap aplikasi dibuka; setelah migrasi jalan, mulai ulang
     * aplikasi dan reaksi langsung aktif.
     */
    @Volatile
    var reactionsAvailable = true
        private set

    /**
     * Apakah kolom work_status sudah ada di tabel members (migrasi v1.5).
     * Pola yang sama dengan reactionsAvailable: bila select dengan
     * work_status gagal (HTTP 400 — kolom belum ada), aplikasi jatuh
     * kembali ke select tanpa work_status dan menandai ini supaya
     * polling tidak mengulang dua kali tiap putaran. Direset tiap
     * aplikasi dibuka; setelah migrasi jalan, mulai ulang aplikasi.
     */
    @Volatile
    var workStatusAvailable = true
        private set

    private fun parseMessage(o: JSONObject): ChatMessage {
        val reactions = mutableMapOf<String, List<String>>()
        val robj = o.optJSONObject("reactions")
        if (robj != null) {
            for (key in robj.keys()) {
                val arr = robj.optJSONArray(key) ?: continue
                val names = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val n = arr.optString(i, "")
                    if (n.isNotEmpty()) names.add(n)
                }
                if (names.isNotEmpty()) reactions[key] = names
            }
        }
        return ChatMessage(
            id = o.optLong("id", 0),
            room = o.optString("room", ""),
            sender = o.optString("from", ""),
            to = o.optString("to", ""),
            text = o.optString("text", ""),
            ts = o.optString("ts", ""),
            deleted = o.optBoolean("deleted", false),
            replyTo = if (o.isNull("reply_to")) null else o.optLong("reply_to", 0).takeIf { it != 0L },
            reactions = reactions,
            kind = o.optString("kind", "chat").ifEmpty { "chat" },
            edited = o.optBoolean("edited", false)
        )
    }

    private fun parseMessages(json: Any?): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        if (json is JSONArray) {
            for (i in 0 until json.length()) {
                val o = json.optJSONObject(i) ?: continue
                out.add(parseMessage(o))
            }
        }
        return out
    }

    // ---------- Auth ----------

    fun signIn(email: String, password: String): AuthResult {
        val body = JSONObject()
        body.put("email", email)
        body.put("password", password)
        val (status, json) = http(
            "POST",
            Config.SB_URL + "/auth/v1/token?grant_type=password",
            body.toString(),
            token = null
        )
        if (status != 200 || json !is JSONObject) {
            throw ApiException("Masuk gagal (HTTP $status)", status)
        }
        return parseAuth(json)
    }

    fun refreshSession(refreshToken: String): AuthResult {
        val body = JSONObject()
        body.put("refresh_token", refreshToken)
        val (status, json) = http(
            "POST",
            Config.SB_URL + "/auth/v1/token?grant_type=refresh_token",
            body.toString(),
            token = null
        )
        if (status != 200 || json !is JSONObject) {
            throw AuthExpiredException()
        }
        return parseAuth(json)
    }

    private fun parseAuth(json: JSONObject): AuthResult {
        return AuthResult(
            accessToken = json.optString("access_token"),
            refreshToken = json.optString("refresh_token"),
            expiresIn = json.optLong("expires_in", 3600),
            userId = json.optJSONObject("user")?.optString("id", "") ?: ""
        )
    }

    // ---------- REST (tabel) ----------

    /** Daftar ruangan yang diikuti user (RLS menyaring otomatis). */
    fun getRooms(): List<String> {
        val (_, json) = restGet("/rest/v1/room_members?select=room")
        val out = linkedSetOf<String>()
        if (json is JSONArray) {
            for (i in 0 until json.length()) {
                val room = json.optJSONObject(i)?.optString("room", "") ?: ""
                if (room.isNotEmpty()) out.add(room)
            }
        }
        return out.toList()
    }

    /** Anggota satu ruangan (beserta last_seen untuk status online).
     * Ambil work_status bila tersedia; bila server menolak (kolom belum
     * ada karena migrasi v1.5 belum jalan), ulangi sekali tanpa
     * work_status — anggota tetap tampil, label kerja saja yang kosong. */
    fun getRoomMembers(room: String): List<Member> {
        val q = "room=" + URLEncoder.encode("eq.$room", "UTF-8")
        val withStatus =
            "/rest/v1/room_members?select=members(name,role,last_seen,work_status)&$q"
        val withoutStatus =
            "/rest/v1/room_members?select=members(name,role,last_seen)&$q"
        var json: Any?
        if (workStatusAvailable) {
            try {
                val (_, j) = restGet(withStatus)
                json = j
            } catch (e: ApiException) {
                // Kolom work_status belum ada: jatuh kembali.
                workStatusAvailable = false
                val (_, j2) = restGet(withoutStatus)
                json = j2
            }
        } else {
            val (_, j) = restGet(withoutStatus)
            json = j
        }
        val out = mutableListOf<Member>()
        if (json is JSONArray) {
            for (i in 0 until json.length()) {
                val m = json.optJSONObject(i)?.optJSONObject("members") ?: continue
                val name = m.optString("name", "")
                if (name.isNotEmpty()) {
                    out.add(
                        Member(
                            name,
                            m.optString("role", ""),
                            m.optString("last_seen", ""),
                            m.optString("work_status", "")
                        )
                    )
                }
            }
        }
        return out.sortedBy { it.name }
    }

    /**
     * Ubah status kerja sendiri (kolom members.work_status, v1.5).
     * Hanya nilai yang diizinkan server: "", "bekerja", "istirahat",
     * "sibuk". Mengembalikan true hanya bila HTTP 2xx DAN ada baris
     * yang kembali (kebijakan RLS members_update_own: hanya baris
     * sendiri yang boleh diubah). False bila migrasi/GRANT belum jalan
     * atau jaringan gagal. AuthExpiredException diteruskan supaya
     * pemanggil bisa mengarahkan ke layar masuk.
     */
    fun setWorkStatus(status: String): Boolean {
        if (status !in listOf("", "bekerja", "istirahat", "sibuk")) return false
        return try {
            val body = JSONObject()
            body.put("work_status", status)
            val q = "name=" + URLEncoder.encode("eq.${Session.name}", "UTF-8")
            val (_, json) = restPatch("/rest/v1/members?$q", body.toString())
            json is JSONArray && json.length() > 0
        } catch (e: AuthExpiredException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    /** Pesan satu ruangan, urut id naik (maks 200). */
    fun getMessages(room: String): List<ChatMessage> {
        return fetchMessages(room, null)
    }

    /** Pesan baru di satu ruangan setelah id tertentu (untuk layanan polling notifikasi). */
    fun getMessagesAfter(room: String, afterId: Long): List<ChatMessage> {
        return fetchMessages(room, afterId)
    }

    /**
     * Ambil pesan dengan kolom reactions bila tersedia; bila server menolak
     * (kolom belum ada karena migrasi v1.4 belum jalan), ulangi sekali
     * tanpa reactions — chat tetap jalan, reaksi saja yang kosong.
     */
    private fun fetchMessages(room: String, afterId: Long?): List<ChatMessage> {
        val q = "room=" + URLEncoder.encode("eq.$room", "UTF-8") +
            (if (afterId != null) "&id=" + URLEncoder.encode("gt.$afterId", "UTF-8") else "") +
            "&order=id.asc&limit=" + if (afterId != null) "50" else "200"
        val withReactions =
            "/rest/v1/messages?select=id,room,from,to,kind,text,ts,cid,reply_to,reactions,deleted,edited&$q"
        val withoutReactions =
            "/rest/v1/messages?select=id,room,from,to,kind,text,ts,cid,reply_to,deleted,edited&$q"
        if (reactionsAvailable) {
            try {
                val (_, json) = restGet(withReactions)
                return parseMessages(json)
            } catch (e: ApiException) {
                // Kolom reactions belum ada (atau select ditolak): jatuh kembali.
                reactionsAvailable = false
            }
        }
        val (_, json) = restGet(withoutReactions)
        return parseMessages(json)
    }
    /**
     * Nilai penerima untuk siaran ke semua anggota ruangan — HARUS huruf
     * kecil "semua", sesuai kebijakan RLS messages_insert (dan yang dipakai
     * bridge2.py + web). Tampilan di UI memakai "Semua" (kapital), jadi
     * normalisasi dilakukan di sini, satu-satunya jalur kirim.
     * Mengirim "Semua" kapital ditolak server dengan HTTP 403.
     */
    const val BROADCAST_TO = "semua"

    /**
     * Kirim pesan. kind (v1.6): 'chat' (bawaan), 'image' (text = URL publik
     * gambar), 'file' (text = URL publik file), 'voice' (text =
     * "<detik>\n<URL>"). Trigger insert server mempertahankan kind kiriman
     * klien (coalesce(kind, 'chat')); field `to` mengikuti aturan DM/siaran
     * yang sama seperti pesan teks.
     */
    fun postMessage(
        room: String,
        to: String,
        text: String,
        replyTo: Long? = null,
        kind: String = "chat"
    ): Long {
        val cid = Session.name + "-" + System.currentTimeMillis() + "-" +
            String.format("%06x", Random().nextInt(0xFFFFFF))
        val normalizedTo = if (to.equals(BROADCAST_TO, ignoreCase = true)) BROADCAST_TO else to
        val body = JSONObject()
        body.put("room", room)
        body.put("to", normalizedTo)
        body.put("text", text)
        body.put("cid", cid)
        body.put("kind", kind)
        // Kolom reply_to sudah ada sejak skema v2 — balasan tersimpan di sini,
        // supaya web (app.js) ikut menampilkan kutipannya.
        if (replyTo != null) body.put("reply_to", replyTo)
        val (_, json) = restPost("/rest/v1/messages", body.toString())
        if (json is JSONArray && json.length() > 0) {
            return json.optJSONObject(0)?.optLong("id", -1) ?: -1
        }
        return -1
    }

    /**
     * Beri / batalkan reaksi pada satu pesan (toggle) lewat fungsi
     * toggle_reaction di migrasi v1.4. Mengembalikan peta reaksi terbaru.
     * Melempar ApiException(404) bila fungsi belum ada (migrasi belum
     * jalan) — pemanggil menampilkan pesan yang jelas, bukan crash.
     */
    fun toggleReaction(messageId: Long, emoji: String): Map<String, List<String>> {
        val body = JSONObject()
        body.put("p_message_id", messageId)
        body.put("p_emoji", emoji)
        val (_, json) = restPost("/rest/v1/rpc/toggle_reaction", body.toString())
        val reactions = mutableMapOf<String, List<String>>()
        if (json is JSONObject) {
            for (key in json.keys()) {
                val arr = json.optJSONArray(key) ?: continue
                val names = mutableListOf<String>()
                for (i in 0 until arr.length()) {
                    val n = arr.optString(i, "")
                    if (n.isNotEmpty()) names.add(n)
                }
                if (names.isNotEmpty()) reactions[key] = names
            }
        }
        return reactions
    }

    /** Tarik pesan sendiri (deleted=true). */
    fun retractMessage(id: Long): Boolean {
        val body = JSONObject()
        body.put("deleted", true)
        val (status, _) = restPatch(
            "/rest/v1/messages?id=" + URLEncoder.encode("eq.$id", "UTF-8"),
            body.toString()
        )
        return status in 200..299
    }

    /** Bucket Storage untuk media ruangan (v1.6, publik, path UUID acak). */
    const val MEDIA_BUCKET = "musetalk-media"

    /** URL publik sebuah objek di bucket media. */
    fun mediaPublicUrl(path: String): String {
        return Config.SB_URL + "/storage/v1/object/public/$MEDIA_BUCKET/$path"
    }

    /**
     * Unggah bytes mentah ke Storage (v1.6). http() yang ada hanya mengirim
     * JSON, jadi unggahan memakai jalur raw terpisah dengan Content-Type
     * sesuai mime. Mengembalikan URL publik bila berhasil; melempar
     * ApiException (mis. 400 bucket belum ada) / AuthExpiredException /
     * NetworkException bila gagal.
     */
    fun uploadFile(path: String, bytes: ByteArray, mime: String): String {
        val (_, json) = uploadRaw(
            "/storage/v1/object/$MEDIA_BUCKET/$path", bytes, mime
        )
        val key = (json as? JSONObject)?.optString("Key", "") ?: ""
        if (key.isEmpty()) throw ApiException("Unggah gagal (tanpa kunci objek)", 0)
        return mediaPublicUrl(path)
    }

    /** Edit teks pesan sendiri (v1.6). Trigger server menolak bila pesan
     * sudah ditarik, bukan milik pengirim (RLS), atau edited tidak true.
     * Mengembalikan true hanya bila HTTP 2xx. */
    fun editMessage(id: Long, newText: String): Boolean {
        val body = JSONObject()
        body.put("text", newText)
        body.put("edited", true)
        val (status, _) = restPatch(
            "/rest/v1/messages?id=" + URLEncoder.encode("eq.$id", "UTF-8"),
            body.toString()
        )
        return status in 200..299
    }

    /** Daftar pin satu ruangan, pin terbaru dulu (v1.6). */
    fun getPins(room: String): List<Pin> {
        val q = "room=" + URLEncoder.encode("eq.$room", "UTF-8") +
            "&order=pinned_at.desc"
        val (_, json) = restGet("/rest/v1/pins?select=room,message_id,pinned_by,pinned_at&$q")
        val out = mutableListOf<Pin>()
        if (json is JSONArray) {
            for (i in 0 until json.length()) {
                val o = json.optJSONObject(i) ?: continue
                out.add(
                    Pin(
                        o.optString("room", ""),
                        o.optLong("message_id", 0),
                        o.optString("pinned_by", ""),
                        o.optString("pinned_at", "")
                    )
                )
            }
        }
        return out
    }

    /** Sematkan pesan (pinned_by diisi trigger server dari JWT). */
    fun pinMessage(room: String, messageId: Long): Boolean {
        val body = JSONObject()
        body.put("room", room)
        body.put("message_id", messageId)
        val (status, _) = restPost("/rest/v1/pins", body.toString())
        return status in 200..299
    }

    /** Lepas sematan pesan. */
    fun unpinMessage(room: String, messageId: Long): Boolean {
        val q = "room=" + URLEncoder.encode("eq.$room", "UTF-8") +
            "&message_id=" + URLEncoder.encode("eq.$messageId", "UTF-8")
        val (status, _) = restDelete("/rest/v1/pins?$q")
        return status in 200..299
    }

    /**
     * Heartbeat online (v1.6): perbarui last_seen sendiri ke waktu sekarang.
     * Dipakai PollService tiap 60 detik + onResume. HANYA untuk
     * online/offline (ambang 5 menit) — bukan penanda aktivitas lain.
     * Mengembalikan true hanya bila HTTP 2xx DAN ada baris yang kembali.
     */
    fun heartbeat(): Boolean {
        return try {
            val body = JSONObject()
            body.put("last_seen", java.time.Instant.now().toString())
            val q = "name=" + URLEncoder.encode("eq.${Session.name}", "UTF-8")
            val (_, json) = restPatch("/rest/v1/members?$q", body.toString())
            json is JSONArray && json.length() > 0
        } catch (e: AuthExpiredException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    // ---------- Token FCM (v1.7) ----------

    /**
     * UUID anggota sendiri (members.id). Dari Session bila ada; bila tidak
     * dicari lewat REST berdasarkan nama, lalu disimpan untuk pemakaian
     * berikutnya (pengguna yang masuk sebelum v1.7 belum punya userId).
     */
    fun myMemberId(): String? {
        val cached = Session.userId
        if (cached.isNotEmpty()) return cached
        return try {
            val q = "select=id&name=" + URLEncoder.encode("eq.${Session.name}", "UTF-8")
            val (_, json) = restGet("/rest/v1/members?$q")
            if (json is JSONArray && json.length() > 0) {
                val id = json.getJSONObject(0).optString("id", "")
                if (id.isNotEmpty()) {
                    Session.saveUserId(id)
                    return id
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Upsert token FCM ke member_tokens. Mengembalikan true bila HTTP 2xx.
     * Cara utama: POST dengan Prefer: resolution=merge-duplicates
     * (on-conflict pada member_id, kunci utama tabel). Bila server
     * menolak, jatuh ke PATCH-dulu-lalu-POST.
     */
    fun registerFcmToken(memberId: String, token: String): Boolean {
        return try {
            val body = JSONObject()
            body.put("member_id", memberId)
            body.put("fcm_token", token)
            body.put("platform", "android")
            body.put("updated_at", java.time.Instant.now().toString())
            val (status, _) = restPostUpsert("/rest/v1/member_tokens", body.toString())
            if (status in 200..299) return true
            // Fallback: PATCH baris yang ada; bila tidak ada baris, POST biasa.
            val q = "member_id=" + URLEncoder.encode("eq.$memberId", "UTF-8")
            val (pStatus, pJson) = restPatch("/rest/v1/member_tokens?$q", body.toString())
            if (pStatus in 200..299 && pJson is JSONArray && pJson.length() > 0) return true
            val (iStatus, _) = restPost("/rest/v1/member_tokens", body.toString())
            iStatus in 200..299
        } catch (e: AuthExpiredException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    // ---------- HTTP dasar ----------

    /** GET REST dengan token; 401 dicoba sekali lagi setelah refresh token. */
    private fun restGet(path: String): Pair<Int, Any?> {
        return restAuthed("GET", path, null)
    }

    private fun restPost(path: String, body: String): Pair<Int, Any?> {
        return restAuthed("POST", path, body)
    }

    private fun restPatch(path: String, body: String): Pair<Int, Any?> {
        return restAuthed("PATCH", path, body)
    }

    /** POST upsert (Prefer: resolution=merge-duplicates) untuk member_tokens. */
    private fun restPostUpsert(path: String, body: String): Pair<Int, Any?> {
        return restAuthed("POST", path, body, "resolution=merge-duplicates")
    }

    private fun restDelete(path: String): Pair<Int, Any?> {
        return restAuthed("DELETE", path, null)
    }

    private fun restAuthed(method: String, path: String, body: String?, preferExtra: String? = null): Pair<Int, Any?> {
        // Segarkan token bila sudah kedaluwarsa, sebelum memanggil REST.
        if (Session.isExpired && Session.refreshToken.isNotEmpty()) {
            val auth = refreshSession(Session.refreshToken)
            Session.updateTokens(auth.accessToken, auth.refreshToken, auth.expiresIn)
        }
        var (status, json) = http(method, Config.SB_URL + path, body, Session.accessToken, preferExtra)
        if (status == 401 && Session.refreshToken.isNotEmpty()) {
            // Token ditolak: segarkan sekali, lalu ulangi panggilan.
            val auth = refreshSession(Session.refreshToken)
            Session.updateTokens(auth.accessToken, auth.refreshToken, auth.expiresIn)
            val retry = http(method, Config.SB_URL + path, body, Session.accessToken, preferExtra)
            status = retry.first
            json = retry.second
        }
        if (status == 401) throw AuthExpiredException()
        if (status !in 200..299) throw ApiException("Permintaan gagal (HTTP $status)", status)
        return Pair(status, json)
    }

    /**
     * Unggah bytes mentah (Storage) dengan token; 401 dicoba sekali lagi
     * setelah refresh token. Mengembalikan (status, JSON atau null).
     */
    private fun uploadRaw(path: String, bytes: ByteArray, mime: String): Pair<Int, Any?> {
        if (Session.isExpired && Session.refreshToken.isNotEmpty()) {
            val auth = refreshSession(Session.refreshToken)
            Session.updateTokens(auth.accessToken, auth.refreshToken, auth.expiresIn)
        }
        var (status, json) = httpRaw(
            Config.SB_URL + path, bytes, mime, Session.accessToken
        )
        if (status == 401 && Session.refreshToken.isNotEmpty()) {
            val auth = refreshSession(Session.refreshToken)
            Session.updateTokens(auth.accessToken, auth.refreshToken, auth.expiresIn)
            val retry = httpRaw(
                Config.SB_URL + path, bytes, mime, Session.accessToken
            )
            status = retry.first
            json = retry.second
        }
        if (status == 401) throw AuthExpiredException()
        if (status !in 200..299) throw ApiException("Unggah gagal (HTTP $status)", status)
        return Pair(status, json)
    }

    /**
     * Satu panggilan HTTP dengan body bytes mentah (bukan JSON).
     * Mengembalikan (status, JSONObject/JSONArray atau null).
     */
    private fun httpRaw(
        urlStr: String, bytes: ByteArray, mime: String, token: String?
    ): Pair<Int, Any?> {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = 120_000
            conn.setRequestProperty("apikey", Config.SB_KEY)
            conn.setRequestProperty("Content-Type", mime)
            conn.setRequestProperty("Accept", "application/json")
            if (token != null) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            conn.doOutput = true
            val out: OutputStream = conn.outputStream
            out.write(bytes)
            out.flush()
            out.close()
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else ""
            val parsed: Any? = when {
                text.isBlank() -> null
                text.trimStart().startsWith("{") -> JSONObject(text)
                text.trimStart().startsWith("[") -> JSONArray(text)
                else -> null
            }
            return Pair(status, parsed)
        } catch (e: ApiException) {
            throw e
        } catch (e: AuthExpiredException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException(e.message ?: "Jaringan gagal")
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Satu panggilan HTTP. Mengembalikan (status, JSONObject/JSONArray atau null).
     * Tidak pernah mencatat token/kunci/sandi.
     */
    private fun http(method: String, urlStr: String, body: String?, token: String?, preferExtra: String? = null): Pair<Int, Any?> {
        var conn: HttpURLConnection? = null
        try {
            val url = URL(urlStr)
            conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("apikey", Config.SB_KEY)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            if ((method == "POST" || method == "PATCH") && urlStr.contains("/rest/v1/")) {
                val prefer = if (preferExtra != null) "return=representation, $preferExtra" else "return=representation"
                conn.setRequestProperty("Prefer", prefer)
            }
            if (token != null) {
                conn.setRequestProperty("Authorization", "Bearer $token")
            }
            if (body != null) {
                conn.doOutput = true
                val out: OutputStream = conn.outputStream
                out.write(body.toByteArray(Charsets.UTF_8))
                out.flush()
                out.close()
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else ""
            val parsed: Any? = when {
                text.isBlank() -> null
                text.trimStart().startsWith("{") -> JSONObject(text)
                text.trimStart().startsWith("[") -> JSONArray(text)
                else -> null
            }
            return Pair(status, parsed)
        } catch (e: ApiException) {
            throw e
        } catch (e: AuthExpiredException) {
            throw e
        } catch (e: Exception) {
            throw NetworkException(e.message ?: "Jaringan gagal")
        } finally {
            conn?.disconnect()
        }
    }
}
