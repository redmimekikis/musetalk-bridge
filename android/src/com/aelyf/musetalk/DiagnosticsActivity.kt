package com.aelyf.musetalk

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Layar Diagnostik (v1.4, P0 dari teardown Musenatix §6): satu layar yang
 * menjawab "kok sepi?" tanpa menebak — status koneksi Supabase + latensi,
 * ID pesan terakhir di-poll per ruangan, jumlah pesan, status layanan
 * pemantau, dan versi aplikasi, plus tombol "Salin log".
 */
class DiagnosticsActivity : BaseActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvLatency: TextView
    private lateinit var btnProbe: Button
    private lateinit var tvService: TextView
    private lateinit var tvKeepAlive: TextView
    private lateinit var tvFcm: TextView
    private lateinit var tvLastPoll: TextView
    private lateinit var tvLastPollLatency: TextView
    private lateinit var llRooms: LinearLayout
    private lateinit var tvRoomsNote: TextView
    private lateinit var tvVersion: TextView
    private lateinit var tvPackage: TextView
    private lateinit var tvEmail: TextView
    private lateinit var tvHost: TextView
    private lateinit var tvAndroid: TextView
    private lateinit var btnCopyLog: Button

    private var probing = false
    private var logText = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.init(this)
        ThemePrefs.init(this)
        setContentView(R.layout.activity_diagnostics)

        tvStatus = findViewById(R.id.tvDiagStatus)
        tvLatency = findViewById(R.id.tvDiagLatency)
        btnProbe = findViewById(R.id.btnDiagProbe)
        tvService = findViewById(R.id.tvDiagService)
        tvKeepAlive = findViewById(R.id.tvDiagKeepAlive)
        tvFcm = findViewById(R.id.tvDiagFcm)
        tvLastPoll = findViewById(R.id.tvDiagLastPoll)
        tvLastPollLatency = findViewById(R.id.tvDiagLastPollLatency)
        llRooms = findViewById(R.id.llDiagRooms)
        tvRoomsNote = findViewById(R.id.tvDiagRoomsNote)
        tvVersion = findViewById(R.id.tvDiagVersion)
        tvPackage = findViewById(R.id.tvDiagPackage)
        tvEmail = findViewById(R.id.tvDiagEmail)
        tvHost = findViewById(R.id.tvDiagHost)
        tvAndroid = findViewById(R.id.tvDiagAndroid)
        btnCopyLog = findViewById(R.id.btnDiagCopyLog)

        findViewById<View>(R.id.btnDiagBack).setOnClickListener { finish() }
        btnProbe.setOnClickListener { runProbe() }
        btnCopyLog.setOnClickListener { copyLog() }

        refreshStatic()
        runProbe()
    }

    /** Bagian yang tidak butuh jaringan: layanan, polling terakhir, versi. */
    private fun refreshStatic() {
        val summary = PollService.pollSummary(this)
        tvEmail.text = if (Session.email.isNotEmpty()) Session.email else "—"
        tvHost.text = try {
            java.net.URL(Config.SB_URL).host
        } catch (e: Exception) {
            Config.SB_URL
        }
        tvAndroid.text = "Android ${android.os.Build.VERSION.RELEASE} " +
            "(API ${android.os.Build.VERSION.SDK_INT})"
        tvService.text = if (PollService.isRunning) {
            getString(R.string.diag_service_running)
        } else {
            getString(R.string.diag_service_stopped)
        }
        tvKeepAlive.text = if (ThemePrefs.keepAliveEnabled) {
            getString(R.string.diag_yes)
        } else {
            getString(R.string.diag_no)
        }
        // Status pendaftaran token FCM (v1.7.6): dari log FcmTokenRegistrar.
        tvFcm.text = FcmTokenRegistrar.statusLog(this).ifEmpty { "belum pernah dicoba" }
        tvLastPoll.text = if (summary.lastPollTimeMs == 0L) {
            getString(R.string.diag_never)
        } else {
            val whenText = formatEpochWib(summary.lastPollTimeMs)
            if (summary.lastPollOk) {
                "$whenText · ${getString(R.string.diag_last_poll_ok)}"
            } else {
                val err = summary.lastPollError.ifEmpty { "?" }
                "$whenText · ${getString(R.string.diag_failed)}: $err"
            }
        }
        tvLastPollLatency.text = if (summary.lastPollTimeMs == 0L) {
            "—"
        } else {
            getString(R.string.diag_latency_ms, summary.lastPollLatencyMs)
        }
        try {
            val pi = packageManager.getPackageInfo(packageName, 0)
            tvVersion.text = "${pi.versionName} (${pi.versionCode})"
        } catch (e: Exception) {
            tvVersion.text = "—"
        }
        tvPackage.text = packageName
    }

    /** Probe live: daftar ruangan + latensi, lalu hitung pesan per ruangan. */
    private fun runProbe() {
        if (probing) return
        probing = true
        tvStatus.text = getString(R.string.diag_probing)
        tvLatency.text = "—"
        btnProbe.isEnabled = false
        Thread {
            val t0 = SystemClock.elapsedRealtime()
            var statusText: String
            var latencyMs: Long
            var rooms: List<String> = emptyList()
            try {
                rooms = Supabase.getRooms()
                latencyMs = SystemClock.elapsedRealtime() - t0
                statusText = getString(R.string.diag_connected)
            } catch (e: Exception) {
                latencyMs = SystemClock.elapsedRealtime() - t0
                statusText = "${getString(R.string.diag_failed)}: " +
                    (e.message ?: e.javaClass.simpleName)
            }
            val summary = PollService.pollSummary(this)
            val roomRows = mutableListOf<Triple<String, Long, Int>>()
            for (room in rooms) {
                val lastId = summary.lastIds[room] ?: -1L
                val count = try {
                    Supabase.getMessages(room).size
                } catch (e: Exception) {
                    -1
                }
                roomRows.add(Triple(room, lastId, count))
            }
            val log = buildLog(statusText, latencyMs, summary, roomRows)
            runOnUiThread {
                probing = false
                btnProbe.isEnabled = true
                tvStatus.text = statusText
                tvLatency.text = getString(R.string.diag_latency_ms, latencyMs)
                refreshStatic()
                renderRooms(roomRows)
                logText = log
            }
        }.start()
    }

    private fun renderRooms(rows: List<Triple<String, Long, Int>>) {
        llRooms.removeAllViews()
        if (rows.isEmpty()) {
            val tv = TextView(this).apply {
                text = getString(R.string.diag_no_rooms)
                setTextColor(getColor(R.color.text_secondary))
                textSize = 14f
            }
            llRooms.addView(tv)
            tvRoomsNote.visibility = View.GONE
            return
        }
        tvRoomsNote.visibility = View.VISIBLE
        for ((room, lastId, count) in rows) {
            val name = TextView(this).apply {
                text = roomDisplayName(room)
                setTextColor(getColor(R.color.text_primary))
                textSize = 15f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val detail = TextView(this).apply {
                val idText = if (lastId < 0) "—" else lastId.toString()
                val countText = if (count < 0) "?" else count.toString()
                text = "${getString(R.string.diag_last_id)}: $idText · " +
                    "${getString(R.string.diag_msg_count)}: $countText"
                setTextColor(getColor(R.color.text_secondary))
                textSize = 13f
            }
            llRooms.addView(name)
            llRooms.addView(detail)
            val spacer = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 12
                )
            }
            llRooms.addView(spacer)
        }
    }

    private fun buildLog(
        status: String,
        latencyMs: Long,
        summary: PollSummary,
        rows: List<Triple<String, Long, Int>>
    ): String {
        val sb = StringBuilder()
        sb.appendLine("Muse Talk — log diagnostik")
        sb.appendLine("Waktu: ${formatEpochWib(System.currentTimeMillis())} WIB")
        try {
            val pi = packageManager.getPackageInfo(packageName, 0)
            sb.appendLine("Versi: ${pi.versionName} (${pi.versionCode})")
        } catch (e: Exception) {
        }
        sb.appendLine("Paket: $packageName")
        sb.appendLine("Akun yang masuk: ${if (Session.email.isNotEmpty()) Session.email else "—"}")
        try {
            sb.appendLine("Host Supabase: ${java.net.URL(Config.SB_URL).host}")
        } catch (e: Exception) {
        }
        sb.appendLine(
            "Android: ${android.os.Build.VERSION.RELEASE} " +
                "(API ${android.os.Build.VERSION.SDK_INT})"
        )
        sb.appendLine("Koneksi Supabase: $status")
        sb.appendLine("Latensi probe: ${latencyMs} ms")
        sb.appendLine(
            "Layanan pemantau: " +
                if (PollService.isRunning) "berjalan" else "berhenti"
        )
        sb.appendLine(
            "Jaga tetap hidup: " +
                if (ThemePrefs.keepAliveEnabled) "aktif" else "mati"
        )
        if (summary.lastPollTimeMs == 0L) {
            sb.appendLine("Polling terakhir: belum pernah")
        } else {
            sb.append("Polling terakhir: ${formatEpochWib(summary.lastPollTimeMs)} WIB · ")
            if (summary.lastPollOk) {
                sb.appendLine("OK · ${summary.lastPollLatencyMs} ms")
            } else {
                sb.appendLine("Gagal: ${summary.lastPollError}")
            }
        }
        for ((room, lastId, count) in rows) {
            val idText = if (lastId < 0) "—" else lastId.toString()
            val countText = if (count < 0) "?" else count.toString()
            sb.appendLine("Ruangan $room: ID terakhir $idText, $countText pesan")
        }
        return sb.toString()
    }

    private fun copyLog() {
        if (logText.isEmpty()) {
            Toast.makeText(this, getString(R.string.diag_probing), Toast.LENGTH_SHORT).show()
            return
        }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Muse Talk diagnostik", logText))
        Toast.makeText(this, getString(R.string.diag_log_copied), Toast.LENGTH_SHORT).show()
    }

    private fun formatEpochWib(epochMs: Long): String {
        return try {
            val fmt = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale("id", "ID"))
                .withZone(ZoneId.of("Asia/Jakarta"))
            fmt.format(Instant.ofEpochMilli(epochMs))
        } catch (e: Exception) {
            ""
        }
    }
}
