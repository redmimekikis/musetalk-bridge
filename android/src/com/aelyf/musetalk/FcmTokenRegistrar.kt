package com.aelyf.musetalk

import android.content.Context

/**
 * Pendaftaran token FCM ke tabel member_tokens (v1.7).
 *
 * Dipanggil saat login berhasil dan saat aplikasi dibuka (RoomsActivity
 * onResume), serta otomatis oleh FcmService.onNewToken saat token
 * berubah. Hanya meng-upsert bila token berbeda dari yang terakhir
 * terdaftar, supaya tidak menulis berulang tiap buka aplikasi.
 *
 * INISIALISASI MALAS (v1.7.3): FirebaseInitProvider DIMATIKAN di manifest
 * karena init otomatisnya di main thread membuat aplikasi macet di layar
 * putih saat dibuka (teramati 9 Des 2026). Firebase diinisialisasi
 * di sini, di thread latar, SETELAH aplikasi sudah tampil — jadi kalaupun
 * init-nya lambat, UI tidak ikut macet. Bila init gagal, pendaftaran
 * dilewati diam-diam dan dicoba lagi saat aplikasi dibuka berikutnya.
 *
 * Semua kegagalan ditangani diam-diam (tanpa toast): token akan dicoba
 * lagi saat aplikasi dibuka berikutnya / saat onNewToken. Tanpa Play
 * Services di perangkat, init/token gagal dan pendaftaran dilewati
 * begitu saja.
 */
object FcmTokenRegistrar {
    private const val PREFS = "musetalk_fcm"
    private const val KEY_LAST_TOKEN = "last_token"
    private const val KEY_STATUS = "status_log"

    /**
     * Catat status pendaftaran token (untuk layar Diagnostik). Disimpan
     * sebagai beberapa baris terakhir "jam: pesan" supaya pengguna bisa
     * screenshot dan pengembang tahu di langkah mana pendaftaran berhenti.
     * TIDAK menyimpan token lengkap — hanya 8 karakter awalnya.
     */
    fun saveStatus(context: Context, msg: String) {
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                .format(java.util.Date())
            val prev = prefs.getString(KEY_STATUS, "") ?: ""
            val lines = (prev.split("\n").filter { it.isNotBlank() } + "$stamp: $msg")
                .takeLast(6)
            prefs.edit().putString(KEY_STATUS, lines.joinToString("\n")).apply()
        } catch (ignored: Exception) {
        }
    }

    /** Status terakhir untuk layar Diagnostik ("" bila belum pernah dicoba). */
    fun statusLog(context: Context): String {
        return try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_STATUS, "") ?: ""
        } catch (ignored: Exception) {
            ""
        }
    }

    /** Ambil token saat ini lalu daftarkan bila berubah. Dipanggil di thread UI. */
    fun registerCurrent(context: Context) {
        if (!Session.isLoggedIn) return
        val appCtx = context.applicationContext
        // Seluruh init + ambil token jalan di thread latar — jangan pernah
        // blokir thread UI (pelajaran layar putih v1.7).
        // Tangkap Throwable (bukan cuma Exception): FirebaseApp.initializeApp
        // di perangkat ini melempar Error (bukan Exception) sehingga
        // catch Exception saja tidak menahan force close (v1.7.3).
        Thread {
            try {
                saveStatus(appCtx, "mulai: init Firebase…")
                if (!ensureFirebaseInit(appCtx)) {
                    saveStatus(appCtx, "init Firebase GAGAL")
                    return@Thread
                }
                saveStatus(appCtx, "init Firebase OK, minta token…")
                com.google.firebase.messaging.FirebaseMessaging.getInstance().token
                    .addOnCompleteListener { task ->
                        if (!task.isSuccessful) {
                            saveStatus(appCtx, "minta token GAGAL: ${task.exception?.javaClass?.simpleName ?: "?"}")
                            return@addOnCompleteListener
                        }
                        val token = task.result ?: return@addOnCompleteListener
                        if (token.isEmpty()) {
                            saveStatus(appCtx, "token kosong")
                            return@addOnCompleteListener
                        }
                        saveStatus(appCtx, "token didapat (${token.take(8)}…), daftarkan…")
                        Thread { register(token, appCtx) }.start()
                    }
            } catch (t: Throwable) {
                // Firebase / Play Services tidak tersedia atau init gagal:
                // lewati diam-diam, jangan jatuhkan aplikasi.
                saveStatus(appCtx, "pengecualian: ${t.javaClass.simpleName}: ${(t.message ?: "").take(80)}")
            }
        }.start()
    }

    /**
     * Inisialisasi Firebase bila belum ada (idempotent — aman dipanggil
     * berulang; bila sudah terinisialisasi, tidak melakukan apa-apa).
     * Mengembalikan false bila init gagal / tidak ada konfigurasi.
     * Tangkap Throwable: init di perangkat ini melempar Error.
     *
     * DUA JALUR (v1.7.7): jalur pertama `initializeApp(context)` membaca
     * konfigurasi lewat StringResourceValueReader (bergantung pada kelas
     * R pustaka GMS — rapuh di build manual ini, terbukti gagal di
     * perangkat pengguna meski R$string sudah ada di dex). Bila jalur itu
     * gagal, jalur kedua membangun FirebaseOptions secara eksplisit dari
     * string resource aplikasi sendiri (R.string.google_app_id dll. —
     * kelas R aplikasi ada di dex dan terbukti terbaca), lalu
     * `initializeApp(context, options)`. Penyebab kegagalan jalur pertama
     * dicatat ke log status supaya terlihat di layar Diagnostik.
     */
    fun ensureFirebaseInit(context: Context): Boolean {
        return try {
            val apps = com.google.firebase.FirebaseApp.getApps(context)
            if (apps.isNotEmpty()) return true
            try {
                return com.google.firebase.FirebaseApp.initializeApp(context) != null
            } catch (t: Throwable) {
                // Jalur fromResource gagal — catat penyebabnya, lalu coba
                // jalur eksplisit (tidak bergantung pada R pustaka GMS).
                saveStatus(context, "init via fromResource GAGAL: ${t.javaClass.simpleName}: ${(t.message ?: "").take(100)}")
            }
            val options = com.google.firebase.FirebaseOptions.Builder()
                .setApplicationId(context.getString(R.string.google_app_id))
                .setApiKey(context.getString(R.string.google_api_key))
                .setProjectId(context.getString(R.string.project_id))
                .setStorageBucket(context.getString(R.string.google_storage_bucket))
                .setGcmSenderId(context.getString(R.string.gcm_defaultSenderId))
                .build()
            val app = com.google.firebase.FirebaseApp.initializeApp(context, options)
            if (app != null) {
                saveStatus(context, "init via opsi eksplisit OK")
                true
            } else {
                saveStatus(context, "init via opsi eksplisit GAGAL (null)")
                false
            }
        } catch (t: Throwable) {
            saveStatus(context, "init GAGAL total: ${t.javaClass.simpleName}: ${(t.message ?: "").take(100)}")
            false
        }
    }

    /** Daftarkan satu token ke member_tokens. Dipanggil di thread latar. */
    fun register(token: String, context: Context) {
        try {
            Session.init(context)
            if (token.isEmpty() || !Session.isLoggedIn) return
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val last = prefs.getString(KEY_LAST_TOKEN, "") ?: ""
            if (token == last) {
                saveStatus(context, "token sama seperti sebelumnya, lewati")
                return
            }
            val memberId = Supabase.myMemberId()
            if (memberId == null) {
                saveStatus(context, "daftar GAGAL: memberId tidak ketemu")
                return
            }
            if (!Supabase.registerFcmToken(memberId, token)) {
                saveStatus(context, "daftar GAGAL: server menolak upsert")
                return
            }
            prefs.edit().putString(KEY_LAST_TOKEN, token).apply()
            saveStatus(context, "token TERDAFTAR ✓")
        } catch (e: Exception) {
            // Gagal (jaringan / sesi / tabel belum ada): diam saja,
            // dicoba lagi saat aplikasi dibuka berikutnya.
            saveStatus(context, "daftar GAGAL: ${e.javaClass.simpleName}")
        }
    }
}
