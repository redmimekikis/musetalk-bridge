package com.aelyf.musetalk

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock

/**
 * Layanan foreground yang memantau pesan baru tiap 10 detik (polling Supabase)
 * dan menampilkan notifikasi lokal saat ada balasan dari anggota lain.
 *
 * BATAS JUJUR: tanpa Firebase/server push, notifikasi hanya jalan selama service
 * ini hidup. Kalau aplikasi dimatikan paksa (force-stop) atau sistem mematikan
 * service karena hemat baterai, notifikasi berhenti sampai aplikasi dibuka lagi.
 */
/** Ringkasan polling terakhir + ID pesan terakhir per ruangan (untuk Diagnostik). */
data class PollSummary(
    val lastPollTimeMs: Long,
    val lastPollOk: Boolean,
    val lastPollLatencyMs: Long,
    val lastPollError: String,
    val lastIds: Map<String, Long>
)

class PollService : Service() {

    companion object {
        private const val PREFS_POLL = "musetalk_poll"
        private const val KEY_LAST_ID_PREFIX = "last_id_"
        private const val KEY_LAST_POLL_TIME = "last_poll_time"
        private const val KEY_LAST_POLL_OK = "last_poll_ok"
        private const val KEY_LAST_POLL_LATENCY = "last_poll_latency_ms"
        private const val KEY_LAST_POLL_ERROR = "last_poll_error"
        private const val ACTION_REFRESH_KEEPALIVE = "com.aelyf.musetalk.REFRESH_KEEPALIVE"
        private const val POLL_MS = 10_000L

        @Volatile
        var isRunning = false
            private set

        fun start(context: Context) {
            if (isRunning) return
            val intent = Intent(context, PollService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, PollService::class.java))
        }

        /**
         * Minta service yang sedang berjalan menyesuaikan WakeLock dengan
         * pengaturan "Jaga tetap hidup". Bila service belum jalan, intent ini
         * sekaligus menjalankannya (onStartCommand tetap memulai worker).
         */
        fun refreshKeepAlive(context: Context) {
            val intent = Intent(context, PollService::class.java)
                .setAction(ACTION_REFRESH_KEEPALIVE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /** Ringkasan polling terakhir + ID pesan terakhir per ruangan (untuk Diagnostik). */
        fun pollSummary(context: Context): PollSummary {
            val prefs = context.getSharedPreferences(PREFS_POLL, Context.MODE_PRIVATE)
            val ids = mutableMapOf<String, Long>()
            for ((key, value) in prefs.all) {
                if (key.startsWith(KEY_LAST_ID_PREFIX) && value is Long) {
                    ids[key.removePrefix(KEY_LAST_ID_PREFIX)] = value
                }
            }
            return PollSummary(
                lastPollTimeMs = prefs.getLong(KEY_LAST_POLL_TIME, 0),
                lastPollOk = prefs.getBoolean(KEY_LAST_POLL_OK, false),
                lastPollLatencyMs = prefs.getLong(KEY_LAST_POLL_LATENCY, 0),
                lastPollError = prefs.getString(KEY_LAST_POLL_ERROR, "") ?: "",
                lastIds = ids
            )
        }
    }

    private lateinit var prefs: SharedPreferences
    @Volatile
    private var stopRequested = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    // Hitung putaran polling: heartbeat online tiap 6 putaran (~60 detik).
    private var pollCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Session.init(this)
        ThemePrefs.init(this)
        Notifications.createChannels(this)
        prefs = getSharedPreferences(PREFS_POLL, Context.MODE_PRIVATE)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Sesuaikan WakeLock dengan pengaturan "Jaga tetap hidup" di tiap perintah
        // (termasuk saat service sudah berjalan).
        updateWakeLock()
        if (isRunning) {
            // Service sudah jalan: perbarui teks notifikasi persisten supaya
            // mencerminkan setelan jaga-tetap-hidup yang baru.
            updateForegroundNotification()
            return START_STICKY
        }
        isRunning = true
        stopRequested = false
        startForeground(
            Notifications.FOREGROUND_ID,
            Notifications.foregroundNotification(this, ThemePrefs.keepAliveEnabled)
        )
        worker = Thread {
            while (!stopRequested) {
                try {
                    pollOnce()
                } catch (e: Exception) {
                    // Jaringan/sesi bermasalah: lewati putaran ini, coba lagi 10 detik.
                }
                try {
                    Thread.sleep(POLL_MS)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }.apply { start() }
        return START_STICKY
    }

    override fun onDestroy() {
        stopRequested = true
        worker?.interrupt()
        releaseWakeLock()
        isRunning = false
        super.onDestroy()
    }

    /**
     * WakeLock parsial hanya bila "Jaga tetap hidup" aktif: CPU tetap terjaga
     * supaya polling 10 detik tidak dijeda sistem saat hemat baterai.
     * Dilepas saat pengaturan dimatikan atau service berhenti.
     */
    private fun updateWakeLock() {
        if (ThemePrefs.keepAliveEnabled) {
            if (wakeLock?.isHeld != true) {
                try {
                    val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                    wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "MuseTalk:KeepAlive"
                    ).apply { acquire() }
                } catch (e: Exception) {
                    wakeLock = null
                }
            }
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (e: Exception) {
        }
        wakeLock = null
    }

    /** Terbitkan ulang notifikasi foreground dengan teks setelan terbaru. */
    private fun updateForegroundNotification() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.notify(
                Notifications.FOREGROUND_ID,
                Notifications.foregroundNotification(this, ThemePrefs.keepAliveEnabled)
            )
        } catch (e: Exception) {
            // Notifikasi gagal diperbarui: service tetap jalan, abaikan.
        }
    }

    /** Catat hasil satu putaran polling untuk layar Diagnostik. */
    private fun recordPoll(latencyMs: Long, ok: Boolean, error: String?) {
        prefs.edit()
            .putLong(KEY_LAST_POLL_TIME, System.currentTimeMillis())
            .putBoolean(KEY_LAST_POLL_OK, ok)
            .putLong(KEY_LAST_POLL_LATENCY, latencyMs)
            .putString(KEY_LAST_POLL_ERROR, error ?: "")
            .apply()
    }

    private fun lastId(room: String): Long =
        prefs.getLong(KEY_LAST_ID_PREFIX + room, -1)

    private fun saveLastId(room: String, id: Long) {
        prefs.edit().putLong(KEY_LAST_ID_PREFIX + room, id).apply()
    }

    private fun pollOnce() {
        if (!Session.isLoggedIn) return
        val t0 = SystemClock.elapsedRealtime()
        val rooms = try {
            Supabase.getRooms()
        } catch (e: Exception) {
            recordPoll(
                SystemClock.elapsedRealtime() - t0, false,
                e.message ?: e.javaClass.simpleName
            )
            return
        }
        for (room in rooms) {
            if (stopRequested) return
            val known = lastId(room)
            val fresh = try {
                if (known < 0) {
                    // Pertama kali: catat posisi terakhir tanpa notifikasi.
                    val all = Supabase.getMessages(room)
                    all.maxOfOrNull { it.id } ?: 0L
                } else {
                    val baru = Supabase.getMessagesAfter(room, known)
                    var maxId = known
                    for (msg in baru) {
                        if (msg.id > maxId) maxId = msg.id
                        if (!msg.deleted && msg.sender != Session.name &&
                            msg.sender.isNotEmpty()
                        ) {
                            // Jangan beri notifikasi bila user sedang melihat chat ini.
                            if (ChatActivity.openRoom != room) {
                                // Bila pesan menyebut nama user yang login,
                                // notifikasi menyebutkannya secara eksplisit.
                                val mentionsMe = msg.kind == "chat" &&
                                    Session.name.isNotEmpty() &&
                                    msg.text.contains("@${Session.name}", ignoreCase = true)
                                val snippet = when {
                                    mentionsMe -> getString(R.string.mention_you, msg.text)
                                    msg.to.isNotEmpty() &&
                                        msg.to != Supabase.BROADCAST_TO -> {
                                        "DM untuk ${msg.to}: ${messageSnippet(msg)}"
                                    }
                                    else -> messageSnippet(msg)
                                }
                                // Ruangan yang dibisukan (v1.6): lewati notifikasi
                                // ini; pesan tetap tampil normal saat aplikasi dibuka.
                                if (!MutePrefs.isMuted(this, room)) {
                                    Notifications.showMessage(
                                        this, room, msg.sender, snippet
                                    )
                                }
                            }
                        }
                    }
                    maxId
                }
            } catch (e: AuthExpiredException) {
                return
            } catch (e: Exception) {
                continue
            }
            saveLastId(room, fresh)
        }
        // Heartbeat online (v1.6): tiap 6 putaran polling (~60 detik).
        // Best-effort — gagal tidak menghentikan polling.
        pollCount++
        if (pollCount % 6 == 0) {
            try {
                Supabase.heartbeat()
            } catch (e: Exception) {
            }
        }
        recordPoll(SystemClock.elapsedRealtime() - t0, true, null)
    }
}
