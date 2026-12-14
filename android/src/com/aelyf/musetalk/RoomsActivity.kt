package com.aelyf.musetalk

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Layar utama — shell ala WhatsApp dengan navigasi bawah:
 * Chat (daftar ruangan), Status (online/offline tiap Muse),
 * Tema (terang/gelap/sistem), Profil (profil + pengaturan + keluar).
 */
class RoomsActivity : BaseActivity() {

    private lateinit var lvRooms: ListView
    private lateinit var tvEmptyRooms: TextView
    private lateinit var progressRooms: ProgressBar
    private lateinit var lvStatus: ListView
    private lateinit var progressStatus: ProgressBar

    private var allRooms: List<RoomInfo> = emptyList()
    private var statusLoaded = false
    private val avatarCache = mutableMapOf<String, Bitmap>()
    // Penanda: saklar keep-alive sedang diubah dari kode (bukan oleh user) —
    // jangan jalankan listener-nya saat itu.
    private var updatingKeepAliveSwitch = false
    // Status kerja sendiri (kolom members.work_status, v1.5) — label
    // tampilan saja, ditampilkan di kartu Profil.
    private var myWorkStatus: String = ""

    private var currentTab = TAB_CHAT

    companion object {
        private const val TAB_CHAT = 0
        private const val TAB_STATUS = 1
        private const val TAB_THEME = 2
        private const val TAB_PROFILE = 3
        private const val REQ_NOTIF = 100
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.init(this)
        ThemePrefs.init(this)
        setContentView(R.layout.activity_rooms)

        lvRooms = findViewById(R.id.lvRooms)
        tvEmptyRooms = findViewById(R.id.tvEmptyRooms)
        progressRooms = findViewById(R.id.progressRooms)
        lvStatus = findViewById(R.id.lvStatus)
        progressStatus = findViewById(R.id.progressStatus)

        findViewById<Button>(R.id.btnMenuRooms).setOnClickListener { v -> showMenu(v) }

        lvRooms.setOnItemClickListener { _, _, pos, _ ->
            val room = allRooms[pos].room
            val intent = Intent(this, ChatActivity::class.java)
            intent.putExtra(ChatActivity.EXTRA_ROOM, room)
            startActivity(intent)
        }

        // Navigasi bawah.
        findViewById<View>(R.id.navChat).setOnClickListener { selectTab(TAB_CHAT) }
        findViewById<View>(R.id.navStatus).setOnClickListener { selectTab(TAB_STATUS) }
        findViewById<View>(R.id.navTheme).setOnClickListener { selectTab(TAB_THEME) }
        findViewById<View>(R.id.navProfile).setOnClickListener { selectTab(TAB_PROFILE) }

        setupThemeTab()
        setupProfileTab()
        selectTab(TAB_CHAT)
        loadRooms()
        requestNotifPermissionIfNeeded()
        if (ThemePrefs.notifEnabled) PollService.start(this)
    }

    override fun onResume() {
        super.onResume()
        loadRooms()
        if (currentTab == TAB_STATUS) loadStatus()
        refreshProfile()
        // Heartbeat online (v1.6): segarkan last_seen supaya langsung
        // terlihat online saat aplikasi dibuka.
        Thread {
            try {
                Supabase.heartbeat()
            } catch (e: Exception) {
            }
        }.start()
        // Daftarkan token FCM (v1.7) bila berubah; diam-diam bila gagal.
        FcmTokenRegistrar.registerCurrent(this)
    }

    // ---------- Tab ----------

    private fun selectTab(tab: Int) {
        currentTab = tab
        findViewById<View>(R.id.panelChat).visibility =
            if (tab == TAB_CHAT) View.VISIBLE else View.GONE
        findViewById<View>(R.id.panelStatus).visibility =
            if (tab == TAB_STATUS) View.VISIBLE else View.GONE
        findViewById<View>(R.id.panelTheme).visibility =
            if (tab == TAB_THEME) View.VISIBLE else View.GONE
        findViewById<View>(R.id.panelProfile).visibility =
            if (tab == TAB_PROFILE) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.tvHeaderTitle).text = when (tab) {
            TAB_STATUS -> getString(R.string.status_title)
            TAB_THEME -> getString(R.string.theme_title)
            TAB_PROFILE -> getString(R.string.profile_title)
            else -> getString(R.string.rooms_title)
        }
        paintNav(tab)
        if (tab == TAB_STATUS && !statusLoaded) loadStatus()
        if (tab == TAB_PROFILE) refreshProfile()
    }

    private fun paintNav(tab: Int) {
        val selected = getColor(R.color.nav_selected)
        val unselected = getColor(R.color.nav_unselected)
        val pairs = listOf(
            Triple(R.id.ivNavChat, R.id.tvNavChat, TAB_CHAT),
            Triple(R.id.ivNavStatus, R.id.tvNavStatus, TAB_STATUS),
            Triple(R.id.ivNavTheme, R.id.tvNavTheme, TAB_THEME),
            Triple(R.id.ivNavProfile, R.id.tvNavProfile, TAB_PROFILE)
        )
        for ((ivId, tvId, t) in pairs) {
            val active = t == tab
            findViewById<ImageView>(ivId).setColorFilter(if (active) selected else unselected)
            findViewById<TextView>(tvId).setTextColor(if (active) selected else unselected)
        }
    }

    // ---------- Chat: daftar ruangan ----------

    private fun refreshRoomList() {
        lvRooms.adapter = RoomAdapter(allRooms)
        tvEmptyRooms.visibility = if (allRooms.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun loadRooms() {
        progressRooms.visibility = View.VISIBLE
        Thread {
            try {
                val names = Supabase.getRooms()
                val infos = mutableListOf<RoomInfo>()
                for (name in names) {
                    val count = try {
                        Supabase.getRoomMembers(name).size
                    } catch (e: Exception) {
                        0
                    }
                    infos.add(RoomInfo(name, count))
                }
                // Simpan peran + status kerja user dari daftar anggota.
                try {
                    for (name in names) {
                        val me = Supabase.getRoomMembers(name)
                            .firstOrNull { it.name == Session.name }
                        if (me != null) {
                            myWorkStatus = me.workStatus
                            if (me.role.isNotEmpty()) {
                                Session.saveRole(me.role)
                                break
                            }
                        }
                    }
                } catch (e: Exception) {
                }
                runOnUiThread {
                    progressRooms.visibility = View.GONE
                    allRooms = infos
                    refreshRoomList()
                    updateWorkStatusCard()
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    progressRooms.visibility = View.GONE
                    goLogin()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progressRooms.visibility = View.GONE
                    Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                    tvEmptyRooms.visibility = View.VISIBLE
                }
            }
        }.start()
    }

    // ---------- Status: online/offline tiap Muse ----------

    private fun loadStatus() {
        progressStatus.visibility = View.VISIBLE
        Thread {
            try {
                val rooms = Supabase.getRooms()
                val byName = linkedMapOf<String, Member>()
                for (room in rooms) {
                    for (m in Supabase.getRoomMembers(room)) {
                        val prev = byName[m.name]
                        if (prev == null || m.lastSeen > prev.lastSeen) {
                            byName[m.name] = m
                        }
                    }
                }
                val list = byName.values.sortedBy { it.name }
                runOnUiThread {
                    progressStatus.visibility = View.GONE
                    statusLoaded = true
                    lvStatus.adapter = StatusAdapter(list)
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    progressStatus.visibility = View.GONE
                    goLogin()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progressStatus.visibility = View.GONE
                    Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    // ---------- Tema ----------

    private fun setupThemeTab() {
        val rg = findViewById<RadioGroup>(R.id.rgTheme)
        when (ThemePrefs.themeMode) {
            ThemePrefs.MODE_LIGHT -> rg.check(R.id.rbThemeLight)
            ThemePrefs.MODE_DARK -> rg.check(R.id.rbThemeDark)
            else -> rg.check(R.id.rbThemeSystem)
        }
        rg.setOnCheckedChangeListener { _, checkedId ->
            val mode = when (checkedId) {
                R.id.rbThemeLight -> ThemePrefs.MODE_LIGHT
                R.id.rbThemeDark -> ThemePrefs.MODE_DARK
                else -> ThemePrefs.MODE_SYSTEM
            }
            if (mode != ThemePrefs.themeMode) {
                ThemePrefs.themeMode = mode
                recreate()
            }
        }
    }

    // ---------- Profil + Pengaturan ----------

    private fun setupProfileTab() {
        findViewById<Switch>(R.id.swNotif).apply {
            isChecked = ThemePrefs.notifEnabled
            setOnCheckedChangeListener { _, checked ->
                ThemePrefs.notifEnabled = checked
                if (checked) {
                    requestNotifPermissionIfNeeded()
                    PollService.start(this@RoomsActivity)
                    findViewById<Switch>(R.id.swKeepAlive).isEnabled = true
                } else {
                    // Tanpa layanan pemantau, "Jaga tetap hidup" tidak bermakna:
                    // matikan juga supaya tidak menyala sendiri saat notifikasi aktif lagi.
                    ThemePrefs.keepAliveEnabled = false
                    updatingKeepAliveSwitch = true
                    findViewById<Switch>(R.id.swKeepAlive).apply {
                        isChecked = false
                        isEnabled = false
                    }
                    updatingKeepAliveSwitch = false
                    PollService.stop(this@RoomsActivity)
                }
            }
        }
        findViewById<Switch>(R.id.swKeepAlive).apply {
            isChecked = ThemePrefs.keepAliveEnabled
            isEnabled = ThemePrefs.notifEnabled
            setOnCheckedChangeListener { _, checked ->
                if (updatingKeepAliveSwitch) return@setOnCheckedChangeListener
                ThemePrefs.keepAliveEnabled = checked
                if (checked) {
                    if (PollService.isRunning) {
                        PollService.refreshKeepAlive(this@RoomsActivity)
                    } else {
                        PollService.start(this@RoomsActivity)
                    }
                } else {
                    PollService.refreshKeepAlive(this@RoomsActivity)
                }
            }
        }
        findViewById<View>(R.id.cardDiagnostics).setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        findViewById<View>(R.id.cardWorkStatus).setOnClickListener {
            showWorkStatusDialog()
        }
        findViewById<Button>(R.id.btnLogout).setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(getString(R.string.logout_confirm))
                .setPositiveButton(getString(R.string.yes)) { _, _ ->
                    PollService.stop(this)
                    Session.clear()
                    goLogin()
                }
                .setNegativeButton(getString(R.string.cancel), null)
                .show()
        }
    }

    private fun refreshProfile() {
        findViewById<TextView>(R.id.tvProfileName).text = Session.name
        findViewById<TextView>(R.id.tvProfileRole).text =
            if (Session.role.isNotEmpty()) Session.role else "Muse"
        findViewById<TextView>(R.id.tvProfileEmail).text = Session.email
        findViewById<ImageView>(R.id.ivProfileAvatar).setImageBitmap(avatarBitmap(Session.name, 72))
        updatingKeepAliveSwitch = true
        findViewById<Switch>(R.id.swKeepAlive).apply {
            isChecked = ThemePrefs.keepAliveEnabled
            isEnabled = ThemePrefs.notifEnabled
        }
        updatingKeepAliveSwitch = false
        updateWorkStatusCard()
    }

    /** Tampilkan nilai status kerja sendiri di kartu Profil. */
    private fun updateWorkStatusCard() {
        val label = workStatusLabel(myWorkStatus)
        findViewById<TextView>(R.id.tvWorkStatusValue).text =
            if (label.isNotEmpty()) label else getString(R.string.work_status_none)
    }

    /** Pemilih status kerja sendiri (v1.5): 4 pilihan -> PATCH members. */
    private fun showWorkStatusDialog() {
        val items = arrayOf(
            getString(R.string.work_status_none),
            getString(R.string.work_status_working),
            getString(R.string.work_status_rest),
            getString(R.string.work_status_busy)
        )
        val values = arrayOf("", "bekerja", "istirahat", "sibuk")
        val checked = values.indexOf(myWorkStatus).takeIf { it >= 0 } ?: 0
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.work_status_title))
            .setMessage(getString(R.string.work_status_desc))
            .setSingleChoiceItems(items, checked) { dialog, which ->
                dialog.dismiss()
                val value = values[which]
                Thread {
                    try {
                        val ok = Supabase.setWorkStatus(value)
                        runOnUiThread {
                            if (ok) {
                                myWorkStatus = value
                                updateWorkStatusCard()
                                Toast.makeText(this, getString(R.string.work_status_saved), Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(this, getString(R.string.work_status_failed), Toast.LENGTH_LONG).show()
                            }
                        }
                    } catch (e: AuthExpiredException) {
                        runOnUiThread { goLogin() }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, getString(R.string.work_status_failed), Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // ---------- Menu titik 3 (paling kanan atas) ----------

    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(getString(R.string.diag_title))
        for (item in listOf("Moderasi Komentar", "Jadwal Mingguan", "Ringkasan Pagi")) {
            popup.menu.add(item)
        }
        popup.setOnMenuItemClickListener {
            if (it.title == getString(R.string.diag_title)) {
                startActivity(Intent(this, DiagnosticsActivity::class.java))
            } else {
                Toast.makeText(this, getString(R.string.under_construction), Toast.LENGTH_SHORT).show()
            }
            true
        }
        popup.show()
    }

    // ---------- Izin notifikasi (Android 13+) ----------

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
            }
        }
    }

    private fun goLogin() {
        Session.clear()
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun avatarBitmap(name: String, dp: Int): Bitmap {
        val cached = avatarCache[name]
        if (cached != null) return cached
        val sizePx = (dp * resources.displayMetrics.density).toInt()
        val bmp = Avatars.circular(resources, Avatars.resIdFor(name), sizePx)
        avatarCache[name] = bmp
        return bmp
    }

    private inner class RoomAdapter(private val items: List<RoomInfo>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@RoomsActivity)
                .inflate(R.layout.item_room, parent, false)
            val info = items[position]
            view.findViewById<TextView>(R.id.tvRoomName).text = roomDisplayName(info.room)
            var sub = roomSubtitle(info.room) +
                if (info.memberCount > 0) " · ${info.memberCount} anggota" else ""
            if (MutePrefs.isMuted(this@RoomsActivity, info.room)) {
                sub += " · dibisukan"
            }
            view.findViewById<TextView>(R.id.tvRoomSub).text = sub
            view.findViewById<ImageView>(R.id.ivRoomIcon).setImageResource(R.drawable.ic_logo)
            return view
        }
    }

    private inner class StatusAdapter(private val items: List<Member>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@RoomsActivity)
                .inflate(R.layout.item_status, parent, false)
            val member = items[position]
            view.findViewById<ImageView>(R.id.ivStatusAvatar)
                .setImageBitmap(avatarBitmap(member.name, 48))
            view.findViewById<TextView>(R.id.tvStatusName).text = member.name
            // v1.5: label kerja yang diatur sendiri menang atas last_seen —
            // label tampilan saja, bukan "baru mengirim pesan".
            val workLabel = workStatusLabel(member.workStatus)
            if (workLabel.isNotEmpty()) {
                view.findViewById<TextView>(R.id.tvStatusLabel).text = workLabel
                view.findViewById<View>(R.id.vStatusDot).setBackgroundResource(
                    when (member.workStatus) {
                        "bekerja" -> R.drawable.dot_working
                        "istirahat" -> R.drawable.dot_offline
                        "sibuk" -> R.drawable.dot_busy
                        else -> R.drawable.dot_offline
                    }
                )
            } else {
                val online = isOnline(member.lastSeen)
                val label = if (online) {
                    getString(R.string.status_online)
                } else {
                    lastSeenLabel(member.lastSeen)
                }
                view.findViewById<TextView>(R.id.tvStatusLabel).text = label
                view.findViewById<View>(R.id.vStatusDot).setBackgroundResource(
                    if (online) R.drawable.dot_online else R.drawable.dot_offline
                )
            }
            return view
        }
    }
}
