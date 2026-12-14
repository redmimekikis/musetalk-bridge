package com.aelyf.musetalk

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.DownloadManager
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import java.io.File
import java.util.Calendar
import java.util.UUID
import android.text.Editable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast

/** Layar 3 — Chat satu ruangan + pencarian pesan (lewat menu titik 3). */
class ChatActivity : BaseActivity() {

    companion object {
        const val EXTRA_ROOM = "room"
        private const val POLL_MS = 10_000L
        private const val REQ_WALLPAPER_IMAGE = 200
        private const val REQ_PICK_IMAGE = 201
        private const val REQ_PICK_FILE = 202
        private const val REQ_RECORD_AUDIO = 300
        // Pesan suara: rekaman maksimal 120 detik (v1.6).
        private const val VOICE_MAX_SECONDS = 120

        /** Ruangan yang sedang dibuka user (untuk menahan notifikasi duplikat). */
        @Volatile
        var openRoom: String? = null
    }

    private lateinit var room: String
    private lateinit var lvMessages: ListView
    private lateinit var tvEmpty: TextView
    private lateinit var tvNoSearch: TextView
    private lateinit var etMessage: EditText
    private lateinit var tvRecipientChip: TextView
    private lateinit var btnSend: ImageButton
    private lateinit var searchBar: LinearLayout
    private lateinit var etSearch: EditText
    // v1.5: indikator "sedang bekerja" di bawah bar atas header.
    private lateinit var tvWorking: TextView
    // v1.6: strip pin terbaru di bawah indikator bekerja.
    private lateinit var tvPinStrip: TextView
    private var pins: List<Pin> = emptyList()
    private var pinnedIds: Set<Long> = emptySet()
    // v1.6: satu pemutar suara bersama (bukan per-item).
    private var mediaPlayer: MediaPlayer? = null
    private var voicePlayingId: Long? = null
    private var voicePlaying: Boolean = false
    // v1.6: cache gambar di memori (maks 24, LRU sederhana).
    private val imageCache = object : LinkedHashMap<String, Bitmap>(16, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, Bitmap>
        ): Boolean {
            return size > 24
        }
    }
    // v1.6: perekam suara (satu sesi aktif dalam satu waktu).
    private var recorder: MediaRecorder? = null
    private var recordFile: File? = null
    private var recordStartMs: Long = 0
    private var recordDialog: AlertDialog? = null
    private var recordTimerView: TextView? = null
    private var recordStopButton: Button? = null

    private var messages: List<ChatMessage> = emptyList()
    private var members: List<Member> = emptyList()
    private var recipientNames: List<String> = listOf()
    private var currentRecipient: String = ""
    private var searchQuery = ""
    private var loading = false
    private val handler = Handler(Looper.getMainLooper())
    private val avatarCache = mutableMapOf<String, Bitmap>()

    // v1.4: pesan yang sedang dibalas (kutipan di atas composer).
    private var replyToMessage: ChatMessage? = null
    private lateinit var replyBar: LinearLayout
    private lateinit var tvReplyText: TextView
    // Penanda: teks composer sedang diubah dari kode (sisip mention) —
    // jangan picu lagi popover mention saat itu.
    private var updatingComposerText = false
    // Popover mention yang sedang tampil (ditutup sebelum dibuka yang baru).
    private var mentionPopup: PopupMenu? = null

    private val pollRunnable = object : Runnable {
        override fun run() {
            loadMessages(silent = true)
            loadMembers()
            loadPins()
            handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.init(this)
        room = intent.getStringExtra(EXTRA_ROOM) ?: "umum"
        currentRecipient = getString(R.string.recipient_all)
        setContentView(R.layout.activity_chat)

        lvMessages = findViewById(R.id.lvMessages)
        tvEmpty = findViewById(R.id.tvEmptyChat)
        tvNoSearch = findViewById(R.id.tvNoSearch)
        etMessage = findViewById(R.id.etMessage)
        tvRecipientChip = findViewById(R.id.tvRecipientChip)
        btnSend = findViewById(R.id.btnSend)
        searchBar = findViewById(R.id.searchBar)
        etSearch = findViewById(R.id.etSearchChat)
        tvWorking = findViewById(R.id.tvWorking)
        tvPinStrip = findViewById(R.id.tvPinStrip)
        tvPinStrip.setOnClickListener { scrollToPinned() }
        replyBar = findViewById(R.id.replyBar)
        tvReplyText = findViewById(R.id.tvReplyText)
        findViewById<View>(R.id.btnCancelReply).setOnClickListener { clearReply() }

        findViewById<TextView>(R.id.tvRoomName).text = roomDisplayName(room)
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnMenuChat).setOnClickListener { v -> showMenu(v) }
        findViewById<View>(R.id.btnCloseSearch).setOnClickListener { hideSearch() }
        btnSend.setOnClickListener { sendMessage() }
        tvRecipientChip.setOnClickListener { v -> showRecipientMenu(v) }

        // Tombol kirim di keyboard ikut mengirim pesan.
        etMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendMessage()
                true
            } else {
                false
            }
        }

        // Pencarian: filter pesan berisi kata kunci (teks atau nama pengirim).
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim() ?: ""
                applySearch()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // @mention: ketik @ di composer, daftar anggota muncul (pola web app.js).
        etMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (!updatingComposerText) onComposerTextChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Tekan lama: menu Balas / Reaksi / Tarik (tarik hanya pesan sendiri).
        lvMessages.setOnItemLongClickListener { _, view, pos, _ ->
            val msg = displayedMessages().getOrNull(pos) ?: return@setOnItemLongClickListener false
            if (msg.deleted) return@setOnItemLongClickListener false
            showMessageMenu(view, msg)
            true
        }

        loadMembers()
        loadMessages(silent = false)
        loadPins()
        applyWallpaper()
    }

    /** Terapkan wallpaper ruang obrolan yang tersimpan di perangkat. */
    private fun applyWallpaper() {
        WallpaperPrefs.applyTo(findViewById(R.id.chatRoot), this)
    }

    override fun onResume() {
        super.onResume()
        openRoom = room
        applyWallpaper()
        handler.postDelayed(pollRunnable, POLL_MS)
        // Heartbeat online (v1.6): segarkan last_seen saat ruangan dibuka.
        Thread {
            try {
                Supabase.heartbeat()
            } catch (e: Exception) {
            }
        }.start()
    }

    override fun onPause() {
        super.onPause()
        if (openRoom == room) openRoom = null
        handler.removeCallbacks(pollRunnable)
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(pollRunnable)
        releaseVoicePlayer()
        stopRecorderSilently()
        recordDialog?.dismiss()
        recordDialog = null
    }

    /** Hentikan pemutar suara bersama (v1.6). */
    private fun releaseVoicePlayer() {
        try {
            mediaPlayer?.stop()
        } catch (e: Exception) {
        }
        try {
            mediaPlayer?.release()
        } catch (e: Exception) {
        }
        mediaPlayer = null
        voicePlayingId = null
        voicePlaying = false
    }

    /** Hentikan perekam bila masih jalan (tanpa mengirim). */
    private fun stopRecorderSilently() {
        try {
            recorder?.stop()
        } catch (e: Exception) {
        }
        try {
            recorder?.release()
        } catch (e: Exception) {
        }
        recorder = null
    }

    private fun displayedMessages(): List<ChatMessage> {
        if (searchQuery.isEmpty()) return messages
        val q = searchQuery.lowercase()
        return messages.filter {
            it.text.lowercase().contains(q) || it.sender.lowercase().contains(q)
        }
    }

    /** Segarkan baris yang terlihat tanpa membuat adapter baru / tanpa scroll. */
    private fun refreshList() {
        (lvMessages.adapter as? BaseAdapter)?.notifyDataSetChanged()
    }

    private fun applySearch() {
        val list = displayedMessages()
        lvMessages.adapter = MessageAdapter(list)
        val searching = searchQuery.isNotEmpty()
        tvNoSearch.visibility = if (searching && list.isEmpty()) View.VISIBLE else View.GONE
        tvEmpty.visibility =
            if (!searching && messages.isEmpty()) View.VISIBLE else View.GONE
        if (list.isNotEmpty()) lvMessages.setSelection(list.size - 1)
    }

    /** Tampilkan kolom pencarian (dari menu titik 3 > Cari). */
    private fun showSearch() {
        searchBar.visibility = View.VISIBLE
        etSearch.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(etSearch, InputMethodManager.SHOW_IMPLICIT)
    }

    /** Sembunyikan kolom pencarian + bersihkan kata kunci. */
    private fun hideSearch() {
        etSearch.setText("")
        searchQuery = ""
        applySearch()
        searchBar.visibility = View.GONE
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
    }

    /** Pemilih penerima: Semua / nama anggota ruangan. */
    private fun showRecipientMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val names = recipientNames.ifEmpty {
            listOf(getString(R.string.recipient_all))
        }
        for (name in names) popup.menu.add(name)
        popup.setOnMenuItemClickListener { item ->
            currentRecipient = item.title.toString()
            updateRecipientChip()
            true
        }
        popup.show()
    }

    private fun updateRecipientChip() {
        tvRecipientChip.text = if (currentRecipient == getString(R.string.recipient_all)) {
            getString(R.string.recipient_to_all)
        } else {
            getString(R.string.recipient_to, currentRecipient)
        }
    }

    private fun loadMembers() {
        Thread {
            try {
                val list = Supabase.getRoomMembers(room)
                runOnUiThread {
                    members = list
                    val names = mutableListOf<String>()
                    names.add(getString(R.string.recipient_all))
                    for (m in list) {
                        if (m.name != Session.name) names.add(m.name)
                    }
                    recipientNames = names
                    // Kalau penerima lama sudah tidak ada di ruangan, kembali ke Semua.
                    if (currentRecipient != getString(R.string.recipient_all) &&
                        !names.contains(currentRecipient)
                    ) {
                        currentRecipient = getString(R.string.recipient_all)
                    }
                    updateRecipientChip()
                    updateWorkingIndicator(list)
                }
            } catch (e: Exception) {
                // Anggota gagal dimuat: penerima tetap "Semua".
            }
        }.start()
    }

    /** Indikator "sedang bekerja" (v1.5): nama anggota lain yang
     * workStatus-nya "bekerja", digabung koma + "dan" sebelum nama
     * terakhir. Label tampilan saja — bukan pemicu perintah. */
    private fun updateWorkingIndicator(list: List<Member>) {
        val working = list.filter { it.name != Session.name && it.workStatus == "bekerja" }
            .map { it.name }
        if (working.isEmpty()) {
            tvWorking.visibility = View.GONE
            return
        }
        val joined = when (working.size) {
            1 -> working[0]
            2 -> "${working[0]} dan ${working[1]}"
            else -> working.dropLast(1).joinToString(", ") + ", dan " + working.last()
        }
        tvWorking.text = "$joined ${getString(R.string.work_status_working_label)}"
        tvWorking.visibility = View.VISIBLE
    }

    // ---------- v1.6: Pesan yang dipin ----------

    /** Muat pin ruangan; strip menampilkan pin terbaru, adapter menandai pesannya. */
    private fun loadPins() {
        Thread {
            try {
                val list = Supabase.getPins(room)
                runOnUiThread {
                    pins = list
                    pinnedIds = list.map { it.messageId }.toSet()
                    updatePinStrip()
                    refreshList()
                }
            } catch (e: Exception) {
                // Pin gagal dimuat: strip tetap seperti sebelumnya.
            }
        }.start()
    }

    /** Strip pin terbaru (hanya bila pesannya ada di daftar yang dimuat). */
    private fun updatePinStrip() {
        val pin = pins.firstOrNull() ?: run {
            tvPinStrip.visibility = View.GONE
            return
        }
        val msg = messages.firstOrNull { it.id == pin.messageId }
        if (msg == null || msg.deleted) {
            tvPinStrip.visibility = View.GONE
            return
        }
        tvPinStrip.text = "📌 ${msg.sender}: ${messageSnippet(msg)}"
        tvPinStrip.visibility = View.VISIBLE
    }

    /** Ketuk strip pin: lompat ke pesan yang dipin. */
    private fun scrollToPinned() {
        val pin = pins.firstOrNull() ?: return
        val pos = displayedMessages().indexOfFirst { it.id == pin.messageId }
        if (pos >= 0) {
            lvMessages.setSelection(pos)
        } else {
            Toast.makeText(this, getString(R.string.pin_not_found), Toast.LENGTH_SHORT).show()
        }
    }

    /** Sematkan / lepas sematan pesan (semua anggota boleh, bukan hanya pemilik). */
    private fun togglePin(msg: ChatMessage) {
        val isPinned = pinnedIds.contains(msg.id)
        Thread {
            try {
                val ok = if (isPinned) {
                    Supabase.unpinMessage(room, msg.id)
                } else {
                    Supabase.pinMessage(room, msg.id)
                }
                runOnUiThread {
                    if (ok) {
                        loadPins()
                    } else {
                        Toast.makeText(this, getString(R.string.pin_failed), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    Session.clear()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.pin_failed), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Edit pesan teks sendiri (v1.6): hanya kind='chat', belum ditarik. */
    private fun showEditDialog(msg: ChatMessage) {
        val input = EditText(this).apply {
            setText(msg.text)
            setSelection(msg.text.length)
            minLines = 3
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.edit_title))
            .setView(container)
            .setPositiveButton(getString(R.string.save)) { _, _ ->
                val newText = input.text.toString().trim()
                if (newText.isEmpty() || newText == msg.text) return@setPositiveButton
                Thread {
                    try {
                        val ok = Supabase.editMessage(msg.id, newText)
                        runOnUiThread {
                            if (ok) {
                                loadMessages(silent = true)
                            } else {
                                Toast.makeText(this, getString(R.string.edit_failed), Toast.LENGTH_LONG).show()
                            }
                        }
                    } catch (e: AuthExpiredException) {
                        runOnUiThread {
                            Session.clear()
                            startActivity(Intent(this, LoginActivity::class.java))
                            finish()
                        }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, getString(R.string.edit_failed), Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
        input.requestFocus()
    }

    private fun loadMessages(silent: Boolean) {
        if (loading) return
        loading = true
        Thread {
            try {
                val list = Supabase.getMessages(room)
                runOnUiThread {
                    loading = false
                    messages = list
                    applySearch()
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    loading = false
                    Session.clear()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            } catch (e: ApiException) {
                runOnUiThread {
                    loading = false
                    if (!silent) {
                        Toast.makeText(this, getString(R.string.load_failed, e.status), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    loading = false
                    if (!silent) {
                        Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }.start()
    }

    private fun sendMessage() {
        val text = etMessage.text.toString().trim()
        if (text.isEmpty()) return
        val to = currentRecipient
        val replyTo = replyToMessage
        btnSend.isEnabled = false
        btnSend.alpha = 0.5f
        Thread {
            try {
                Supabase.postMessage(room, to, text, replyTo?.id)
                runOnUiThread {
                    btnSend.isEnabled = true
                    btnSend.alpha = 1f
                    etMessage.setText("")
                    clearReply()
                    loadMessages(silent = true)
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    btnSend.isEnabled = true
                    btnSend.alpha = 1f
                    Session.clear()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            } catch (e: ApiException) {
                // Galat server (mis. HTTP 403): laporkan jujur, jangan
                // diklaim "tidak ada koneksi". Teks tetap di kolom supaya
                // bisa dikirim ulang tanpa mengetik lagi.
                runOnUiThread {
                    btnSend.isEnabled = true
                    btnSend.alpha = 1f
                    Toast.makeText(this, getString(R.string.send_failed, e.status), Toast.LENGTH_LONG).show()
                }
            } catch (e: NetworkException) {
                runOnUiThread {
                    btnSend.isEnabled = true
                    btnSend.alpha = 1f
                    Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    btnSend.isEnabled = true
                    btnSend.alpha = 1f
                    Toast.makeText(this, getString(R.string.send_failed_generic), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun confirmRetract(msg: ChatMessage) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.retract_confirm))
            .setPositiveButton(getString(R.string.yes)) { _, _ ->
                Thread {
                    try {
                        Supabase.retractMessage(msg.id)
                        runOnUiThread { loadMessages(silent = true) }
                    } catch (e: Exception) {
                        runOnUiThread {
                            Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                        }
                    }
                }.start()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    // ---------- v1.4: Balas / Reaksi (tekan lama) ----------

    /** Menu tekan lama: Balas, Reaksi, Sematkan, Edit (teks sendiri), Tarik. */
    private fun showMessageMenu(anchor: View, msg: ChatMessage) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(getString(R.string.menu_reply))
        popup.menu.add(getString(R.string.menu_react))
        val isPinned = pinnedIds.contains(msg.id)
        popup.menu.add(
            if (isPinned) getString(R.string.menu_unpin) else getString(R.string.menu_pin)
        )
        if (msg.sender == Session.name && msg.kind == "chat") {
            popup.menu.add(getString(R.string.menu_edit))
        }
        if (msg.sender == Session.name) {
            popup.menu.add(getString(R.string.retract))
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                getString(R.string.menu_reply) -> {
                    setReply(msg)
                    true
                }
                getString(R.string.menu_react) -> {
                    showEmojiPicker(msg)
                    true
                }
                getString(R.string.menu_pin), getString(R.string.menu_unpin) -> {
                    togglePin(msg)
                    true
                }
                getString(R.string.menu_edit) -> {
                    showEditDialog(msg)
                    true
                }
                getString(R.string.retract) -> {
                    confirmRetract(msg)
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    /** Pemilih emoji kecil (6 emoji, sama seperti web): ketuk lagi = batal. */
    private fun showEmojiPicker(msg: ChatMessage) {
        val emojis = arrayOf("👍", "❤️", "😂", "😮", "😢", "🙏")
        AlertDialog.Builder(this)
            .setItems(emojis) { _, which ->
                toggleReaction(msg, emojis[which])
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    /** Kirim toggle reaksi; bila migrasi belum jalan, beri pesan jelas. */
    private fun toggleReaction(msg: ChatMessage, emoji: String) {
        Thread {
            try {
                Supabase.toggleReaction(msg.id, emoji)
                runOnUiThread { loadMessages(silent = true) }
            } catch (e: ApiException) {
                runOnUiThread {
                    val text = if (e.status == 404) {
                        getString(R.string.reaction_not_ready)
                    } else {
                        getString(R.string.reaction_failed)
                    }
                    Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.network_error), Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    // ---------- v1.4: Balas-kutipan ----------

    private fun setReply(msg: ChatMessage) {
        replyToMessage = msg
        updateReplyBar()
        etMessage.requestFocus()
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(etMessage, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun clearReply() {
        replyToMessage = null
        updateReplyBar()
    }

    private fun updateReplyBar() {
        val reply = replyToMessage
        if (reply == null) {
            replyBar.visibility = View.GONE
            return
        }
        val snippet = messageSnippet(reply)
        tvReplyText.text = getString(R.string.replying_to, reply.sender, snippet)
        replyBar.visibility = View.VISIBLE
    }

    // ---------- v1.4: @mention di composer ----------

    /**
     * Pola web app.js: ketik @ di akhir teks -> daftar anggota muncul.
     * Daftar: anggota ruangan (kecuali diri sendiri) + "Semua".
     */
    private fun onComposerTextChanged() {
        val text = etMessage.text.toString()
        val cursor = etMessage.selectionStart.coerceAtLeast(0)
        val before = text.substring(0, cursor.coerceAtMost(text.length))
        val match = Regex("(^|\\s)@([\\p{L}0-9_ ]{0,30})$").find(before) ?: return
        val typed = match.groupValues[2].trim()
        val names = mutableListOf<String>()
        for (m in members) {
            if (m.name != Session.name &&
                m.name.lowercase().startsWith(typed.lowercase())
            ) {
                names.add(m.name)
            }
        }
        if ("Semua".lowercase().startsWith(typed.lowercase())) names.add("Semua")
        if (names.isEmpty()) {
            mentionPopup?.dismiss()
            mentionPopup = null
            return
        }
        mentionPopup?.dismiss()
        val popup = PopupMenu(this, etMessage)
        for (name in names) popup.menu.add("@$name")
        popup.setOnMenuItemClickListener { item ->
            insertMention(match.range.first, cursor, item.title.toString())
            true
        }
        popup.setOnDismissListener { if (mentionPopup === popup) mentionPopup = null }
        mentionPopup = popup
        popup.show()
    }

    /** Ganti "@sebagian" yang sedang diketik dengan "@Nama " lengkap. */
    private fun insertMention(matchStart: Int, cursor: Int, mention: String) {
        val text = etMessage.text.toString()
        // matchStart menunjuk awal regex (spasi/awal baris); "@" ada setelahnya.
        val atPos = text.indexOf('@', matchStart)
        if (atPos < 0 || atPos >= cursor) return
        updatingComposerText = true
        val next = text.substring(0, atPos) + mention + " " +
            text.substring(cursor.coerceAtMost(text.length))
        etMessage.setText(next)
        etMessage.setSelection((atPos + mention.length + 1).coerceAtMost(next.length))
        updatingComposerText = false
    }

    /** Menu titik 3: Anggota, Cari, Muat ulang, Diagnostik, media, jadwal, bisukan. */
    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(getString(R.string.menu_members))
        popup.menu.add(getString(R.string.menu_search))
        popup.menu.add(getString(R.string.refresh))
        popup.menu.add(getString(R.string.diag_title))
        popup.menu.add(getString(R.string.menu_wallpaper))
        popup.menu.add(getString(R.string.menu_send_image))
        popup.menu.add(getString(R.string.menu_send_file))
        popup.menu.add(getString(R.string.menu_voice))
        popup.menu.add(getString(R.string.menu_schedule))
        popup.menu.add(getString(R.string.menu_scheduled_list))
        popup.menu.add(
            if (MutePrefs.isMuted(this, room)) {
                getString(R.string.menu_unmute)
            } else {
                getString(R.string.menu_mute)
            }
        )
        popup.menu.add("Moderasi Komentar")
        popup.menu.add("Jadwal Mingguan")
        popup.menu.add("Ringkasan Pagi")
        popup.setOnMenuItemClickListener { item ->
            when (item.title.toString()) {
                getString(R.string.menu_members) -> {
                    val intent = Intent(this, MembersActivity::class.java)
                    intent.putExtra(MembersActivity.EXTRA_ROOM, room)
                    startActivity(intent)
                    true
                }
                getString(R.string.menu_search) -> {
                    showSearch()
                    true
                }
                getString(R.string.refresh) -> {
                    loadMessages(silent = false)
                    loadPins()
                    true
                }
                getString(R.string.diag_title) -> {
                    startActivity(Intent(this, DiagnosticsActivity::class.java))
                    true
                }
                getString(R.string.menu_wallpaper) -> {
                    showWallpaperDialog()
                    true
                }
                getString(R.string.menu_send_image) -> {
                    pickImage()
                    true
                }
                getString(R.string.menu_send_file) -> {
                    pickFile()
                    true
                }
                getString(R.string.menu_voice) -> {
                    startVoiceFlow()
                    true
                }
                getString(R.string.menu_schedule) -> {
                    showScheduleDialog()
                    true
                }
                getString(R.string.menu_scheduled_list) -> {
                    showScheduledListDialog()
                    true
                }
                getString(R.string.menu_mute), getString(R.string.menu_unmute) -> {
                    toggleMute()
                    true
                }
                else -> {
                    Toast.makeText(this, getString(R.string.under_construction), Toast.LENGTH_SHORT).show()
                    true
                }
            }
        }
        popup.show()
    }

    /** Bisukan / bunyikan lagi ruangan ini (v1.6): hanya mematikan notifikasi. */
    private fun toggleMute() {
        val now = !MutePrefs.isMuted(this, room)
        MutePrefs.setMuted(this, room, now)
        Toast.makeText(
            this,
            if (now) getString(R.string.muted) else getString(R.string.unmuted),
            Toast.LENGTH_SHORT
        ).show()
    }

    /** Pemilih wallpaper: 3 gradien bawaan + gambar dari galeri, tersimpan per perangkat. */
    private fun showWallpaperDialog() {
        val items = mutableListOf(
            getString(R.string.wallpaper_default),
            getString(R.string.wallpaper_purple),
            getString(R.string.wallpaper_green),
            getString(R.string.wallpaper_dark),
            getString(R.string.wallpaper_pick)
        )
        if (WallpaperPrefs.mode == WallpaperPrefs.MODE_CUSTOM) {
            items.add(getString(R.string.wallpaper_remove))
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.wallpaper_title))
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    getString(R.string.wallpaper_default) -> {
                        WallpaperPrefs.mode = WallpaperPrefs.MODE_DEFAULT
                        applyWallpaper()
                        Toast.makeText(this, getString(R.string.wallpaper_set), Toast.LENGTH_SHORT).show()
                    }
                    getString(R.string.wallpaper_purple) -> {
                        WallpaperPrefs.mode = WallpaperPrefs.MODE_PURPLE
                        applyWallpaper()
                        Toast.makeText(this, getString(R.string.wallpaper_set), Toast.LENGTH_SHORT).show()
                    }
                    getString(R.string.wallpaper_green) -> {
                        WallpaperPrefs.mode = WallpaperPrefs.MODE_GREEN
                        applyWallpaper()
                        Toast.makeText(this, getString(R.string.wallpaper_set), Toast.LENGTH_SHORT).show()
                    }
                    getString(R.string.wallpaper_dark) -> {
                        WallpaperPrefs.mode = WallpaperPrefs.MODE_DARK
                        applyWallpaper()
                        Toast.makeText(this, getString(R.string.wallpaper_set), Toast.LENGTH_SHORT).show()
                    }
                    getString(R.string.wallpaper_remove) -> {
                        WallpaperPrefs.customUri = ""
                        WallpaperPrefs.mode = WallpaperPrefs.MODE_DEFAULT
                        applyWallpaper()
                        Toast.makeText(this, getString(R.string.wallpaper_set), Toast.LENGTH_SHORT).show()
                    }
                    getString(R.string.wallpaper_pick) -> {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("image/*")
                        startActivityForResult(intent, REQ_WALLPAPER_IMAGE)
                    }
                }
            }
            .show()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != Activity.RESULT_OK) return
        when (requestCode) {
            REQ_WALLPAPER_IMAGE -> onWallpaperPicked(data)
            REQ_PICK_IMAGE -> {
                val uri = data?.data ?: return
                uploadAndPostMedia(uri, true)
            }
            REQ_PICK_FILE -> {
                val uri = data?.data ?: return
                uploadAndPostMedia(uri, false)
            }
        }
    }

    private fun onWallpaperPicked(data: Intent?) {
        val uri: Uri = data?.data ?: run {
            Toast.makeText(this, getString(R.string.wallpaper_failed), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            WallpaperPrefs.customUri = uri.toString()
            WallpaperPrefs.mode = WallpaperPrefs.MODE_CUSTOM
            applyWallpaper()
            Toast.makeText(this, getString(R.string.wallpaper_set), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.wallpaper_failed), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                showRecordDialog()
            } else {
                Toast.makeText(
                    this, getString(R.string.voice_permission_denied), Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    // ---------- v1.6: Kirim gambar & file ----------

    /** Pilih gambar dari galeri (ACTION_GET_CONTENT, tipe gambar). */
    private fun pickImage() {
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("image/*")
        startActivityForResult(intent, REQ_PICK_IMAGE)
    }

    /** Pilih file apa pun (ACTION_GET_CONTENT, semua tipe). */
    private fun pickFile() {
        val intent = Intent(Intent.ACTION_GET_CONTENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        startActivityForResult(intent, REQ_PICK_FILE)
    }

    /**
     * Baca file dari Uri, unggah ke Storage, lalu kirim sebagai pesan media
     * (kind='image'/'file', text = URL publik). Jujur saat gagal: toast
     * galat, jangan klaim terkirim.
     */
    private fun uploadAndPostMedia(uri: Uri, isImage: Boolean) {
        Toast.makeText(this, getString(R.string.media_uploading), Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val mime = contentResolver.getType(uri) ?: if (isImage) {
                    "image/jpeg"
                } else {
                    "application/octet-stream"
                }
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("tidak bisa membaca file")
                val ext = mimeToExtension(mime, isImage)
                val uuid = UUID.randomUUID().toString()
                val path = if (isImage) {
                    "$room/img_$uuid.$ext"
                } else {
                    "$room/${uuid}_${sanitizeFileName(displayNameOf(uri))}"
                }
                val url = Supabase.uploadFile(path, bytes, mime)
                val id = Supabase.postMessage(
                    room, currentRecipient, url, null,
                    if (isImage) "image" else "file"
                )
                runOnUiThread {
                    if (id > 0) {
                        loadMessages(silent = true)
                    } else {
                        Toast.makeText(this, getString(R.string.media_send_failed), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    Session.clear()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    val text = if (e is ApiException && e.status == 400) {
                        getString(R.string.media_not_ready)
                    } else {
                        getString(R.string.media_send_failed)
                    }
                    Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /** Nama tampilan file dari Uri (kolom DISPLAY_NAME, fallback nama Uri). */
    private fun displayNameOf(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        } catch (e: Exception) {
        }
        return uri.lastPathSegment ?: "file"
    }

    /** Sanitasi nama file: hanya huruf/angka/titik/dash/underscore, sisanya jadi _. */
    private fun sanitizeFileName(name: String): String {
        val clean = name.replace(Regex("[^A-Za-z0-9._-]"), "_").trim('.', '_')
        return clean.ifEmpty { "file" }.take(120)
    }

    /** Ekstensi dari mime (gambar dari galeri tidak selalu punya nama file). */
    private fun mimeToExtension(mime: String, isImage: Boolean): String {
        return when (mime.lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/bmp" -> "bmp"
            "video/mp4" -> "mp4"
            "application/pdf" -> "pdf"
            else -> if (isImage) "jpg" else "bin"
        }
    }

    // ---------- v1.6: Pesan suara ----------

    /** Alur pesan suara: minta izin mikrofon dulu bila belum ada. */
    private fun startVoiceFlow() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            showRecordDialog()
        } else {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO), REQ_RECORD_AUDIO
            )
        }
    }

    /** Dialog rekam: tombol mulai/berhenti + timer, maks 120 detik. */
    private fun showRecordDialog() {
        val timerView = TextView(this).apply {
            text = "0:00"
            textSize = 24f
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 16)
        }
        val stopButton = Button(this).apply {
            text = getString(R.string.voice_start)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(48, 16, 48, 16)
            addView(timerView)
            addView(stopButton)
        }
        recordTimerView = timerView
        recordStopButton = stopButton
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.voice_title))
            .setView(layout)
            .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                stopRecorderSilently()
                recordFile?.delete()
                recordFile = null
            }
            .setOnDismissListener {
                stopRecorderSilently()
                recordDialog = null
                recordTimerView = null
                recordStopButton = null
                handler.removeCallbacks(recordTick)
            }
            .create()
        recordDialog = dialog
        stopButton.setOnClickListener {
            if (recorder == null) {
                startRecording()
            } else {
                stopRecordingAndSend()
            }
        }
        dialog.show()
    }

    /** Detik timer rekaman; diperbarui tiap detik, berhenti otomatis di 120. */
    private val recordTick = object : Runnable {
        override fun run() {
            val seconds = ((System.currentTimeMillis() - recordStartMs) / 1000).toInt()
            recordTimerView?.text = formatVoiceDuration(seconds)
            if (seconds >= VOICE_MAX_SECONDS) {
                stopRecordingAndSend()
                return
            }
            handler.postDelayed(this, 1000)
        }
    }

    private fun startRecording() {
        try {
            val file = File(cacheDir, "voice_${UUID.randomUUID()}.m4a")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
            recorder = rec
            recordFile = file
            recordStartMs = System.currentTimeMillis()
            recordStopButton?.text = getString(R.string.voice_stop_send)
            recordTimerView?.text = "0:00"
            handler.postDelayed(recordTick, 1000)
        } catch (e: Exception) {
            stopRecorderSilently()
            Toast.makeText(this, getString(R.string.voice_record_failed), Toast.LENGTH_LONG).show()
            recordDialog?.dismiss()
        }
    }

    /** Berhenti merekam, unggah, kirim sebagai kind='voice'. */
    private fun stopRecordingAndSend() {
        handler.removeCallbacks(recordTick)
        val seconds = ((System.currentTimeMillis() - recordStartMs) / 1000).toInt()
            .coerceIn(1, VOICE_MAX_SECONDS)
        val file = recordFile
        stopRecorderSilently()
        recordDialog?.dismiss()
        recordDialog = null
        if (file == null || !file.exists() || file.length() == 0L) {
            Toast.makeText(this, getString(R.string.voice_record_failed), Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, getString(R.string.media_uploading), Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val bytes = file.readBytes()
                val path = "$room/voice_${UUID.randomUUID()}.m4a"
                val url = Supabase.uploadFile(path, bytes, "audio/mp4")
                val id = Supabase.postMessage(
                    room, currentRecipient, "$seconds\n$url", null, "voice"
                )
                runOnUiThread {
                    if (id > 0) {
                        loadMessages(silent = true)
                    } else {
                        Toast.makeText(this, getString(R.string.media_send_failed), Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: AuthExpiredException) {
                runOnUiThread {
                    Session.clear()
                    startActivity(Intent(this, LoginActivity::class.java))
                    finish()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    val text = if (e is ApiException && e.status == 400) {
                        getString(R.string.media_not_ready)
                    } else {
                        getString(R.string.media_send_failed)
                    }
                    Toast.makeText(this, text, Toast.LENGTH_LONG).show()
                }
            } finally {
                file.delete()
                recordFile = null
            }
        }.start()
    }

    /** Ketuk tombol putar: mulai yang baru = hentikan yang lama. */
    private fun toggleVoice(msg: ChatMessage) {
        val url = voiceUrl(msg.text)
        if (url.isEmpty()) return
        if (voicePlayingId == msg.id && voicePlaying) {
            // Sedang diputar: berhenti (ketuk lagi = putar dari awal).
            releaseVoicePlayer()
            refreshList()
            return
        }
        releaseVoicePlayer()
        try {
            val player = MediaPlayer()
            mediaPlayer = player
            voicePlayingId = msg.id
            voicePlaying = false
            player.setDataSource(url)
            player.setOnPreparedListener {
                voicePlaying = true
                refreshList()
                it.start()
            }
            player.setOnCompletionListener {
                releaseVoicePlayer()
                refreshList()
            }
            player.setOnErrorListener { _, _, _ ->
                releaseVoicePlayer()
                Toast.makeText(this, getString(R.string.voice_play_failed), Toast.LENGTH_SHORT).show()
                refreshList()
                true
            }
            player.prepareAsync()
            refreshList()
        } catch (e: Exception) {
            releaseVoicePlayer()
            Toast.makeText(this, getString(R.string.voice_play_failed), Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- v1.6: Unduh file & muat gambar ----------

    /** Unduh file media ke folder Unduhan via DownloadManager. */
    private fun downloadFile(url: String) {
        val name = mediaFileName(url)
        try {
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                )
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(req)
            Toast.makeText(this, getString(R.string.file_download_started, name), Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, getString(R.string.file_download_failed), Toast.LENGTH_LONG).show()
        }
    }

    /** Muat gambar dari URL publik ke ImageView (thread latar + cache, downsample ≤1080). */
    private fun loadImageInto(iv: ImageView, url: String) {
        val cached: Bitmap? = synchronized(imageCache) { imageCache[url] }
        if (cached != null) {
            iv.setImageBitmap(cached)
            return
        }
        iv.setImageDrawable(null)
        iv.tag = url
        Thread {
            val bmp = downloadBitmap(url)
            runOnUiThread {
                if (bmp != null) {
                    synchronized(imageCache) { imageCache[url] = bmp }
                    if (iv.tag == url) iv.setImageBitmap(bmp)
                }
            }
        }.start()
    }

    /** Unduh + downsample gambar (maks 1080px) supaya tidak OOM. */
    private fun downloadBitmap(url: String): Bitmap? {
        var conn: java.net.HttpURLConnection? = null
        try {
            val u = java.net.URL(url)
            conn = u.openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 30000
            conn.readTimeout = 60000
            conn.connect()
            if (conn.responseCode !in 200..299) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxDim / sample > 1080) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: Exception) {
            return null
        } finally {
            conn?.disconnect()
        }
    }

    /** Lihat gambar layar penuh (dialog sederhana). */
    private fun showImageFullscreen(url: String) {
        val iv = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val cached: Bitmap? = synchronized(imageCache) { imageCache[url] }
        if (cached != null) {
            iv.setImageBitmap(cached)
        } else {
            loadImageInto(iv, url)
        }
        AlertDialog.Builder(this)
            .setView(iv)
            .setPositiveButton(getString(R.string.close), null)
            .show()
    }

    // ---------- v1.6: Pesan terjadwal ----------

    /** Format waktu jadwal "31 Des 07:00" WIB. */
    private fun formatScheduleTime(millis: Long): String {
        val fmt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale("id", "ID"))
        fmt.timeZone = java.util.TimeZone.getTimeZone("Asia/Jakarta")
        return fmt.format(java.util.Date(millis))
    }

    /** Dialog jadwalkan pesan: teks + pemilih tanggal/waktu + penerima saat ini. */
    private fun showScheduleDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.message_hint)
            minLines = 3
        }
        val cal = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }
        val timeButton = Button(this).apply {
            text = formatScheduleTime(cal.timeInMillis)
        }
        timeButton.setOnClickListener {
            DatePickerDialog(
                this,
                { _, y, m, d ->
                    TimePickerDialog(
                        this,
                        { _, hh, mm ->
                            cal.set(y, m, d, hh, mm, 0)
                            cal.set(Calendar.MILLISECOND, 0)
                            timeButton.text = formatScheduleTime(cal.timeInMillis)
                        },
                        cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true
                    ).show()
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }
        val toLabel = TextView(this).apply {
            text = if (currentRecipient == getString(R.string.recipient_all)) {
                getString(R.string.recipient_to_all)
            } else {
                getString(R.string.recipient_to, currentRecipient)
            }
            setPadding(0, 0, 0, 16)
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(toLabel)
            addView(input)
            addView(timeButton)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.schedule_title))
            .setView(layout)
            .setPositiveButton(getString(R.string.schedule_save)) { _, _ ->
                val text = input.text.toString().trim()
                if (text.isEmpty()) {
                    Toast.makeText(this, getString(R.string.schedule_empty), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (cal.timeInMillis <= System.currentTimeMillis()) {
                    Toast.makeText(this, getString(R.string.schedule_past), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val msg = ScheduledMessage(
                    id = UUID.randomUUID().toString(),
                    room = room,
                    to = currentRecipient,
                    text = text,
                    replyTo = replyToMessage?.id,
                    sendAtMillis = cal.timeInMillis
                )
                ScheduledStore.add(this, msg)
                val exact = ScheduledReceiver.schedule(this, msg)
                clearReply()
                Toast.makeText(
                    this,
                    if (exact) {
                        getString(R.string.schedule_saved, formatScheduleTime(msg.sendAtMillis))
                    } else {
                        getString(R.string.schedule_saved_late, formatScheduleTime(msg.sendAtMillis))
                    },
                    Toast.LENGTH_LONG
                ).show()
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
        input.requestFocus()
    }

    /** Dialog daftar pesan terjadwal yang masih menunggu + batal per item. */
    private fun showScheduledListDialog() {
        val items = ScheduledStore.list(this).filter { it.room == room }
        if (items.isEmpty()) {
            Toast.makeText(this, getString(R.string.schedule_none), Toast.LENGTH_SHORT).show()
            return
        }
        val labels = items.map { m ->
            "${formatScheduleTime(m.sendAtMillis)} · ${m.to} · " +
                m.text.replace("\\s+".toRegex(), " ").take(60)
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.scheduled_list_title))
            .setItems(labels) { _, which ->
                val msg = items[which]
                AlertDialog.Builder(this)
                    .setMessage(getString(R.string.schedule_cancel_confirm, labels[which]))
                    .setPositiveButton(getString(R.string.yes)) { _, _ ->
                        ScheduledReceiver.cancel(this, msg.id)
                        ScheduledStore.remove(this, msg.id)
                        Toast.makeText(this, getString(R.string.schedule_cancelled), Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(getString(R.string.cancel), null)
                    .show()
            }
            .setNegativeButton(getString(R.string.close), null)
            .show()
    }

    private fun avatarBitmap(name: String): Bitmap {
        val cached = avatarCache[name]
        if (cached != null) return cached
        val sizePx = (40 * resources.displayMetrics.density).toInt()
        val bmp = Avatars.circular(resources, Avatars.resIdFor(name), sizePx)
        avatarCache[name] = bmp
        return bmp
    }

    /**
     * Sorot kata kunci yang dicari + tekankan @mention (pola web app.js:
     * @Nama anggota / @Semua dicocokkan terpanjang dulu, tanpa peduli
     * huruf besar-kecil).
     */
    private fun highlight(text: String): CharSequence {
        if (text.isEmpty()) return text
        val span = SpannableString(text)
        applyMentionSpans(span)
        if (searchQuery.isEmpty()) return span
        val lower = text.lowercase()
        val q = searchQuery.lowercase()
        var idx = lower.indexOf(q)
        val hl = getColor(R.color.search_highlight)
        while (idx >= 0) {
            span.setSpan(
                BackgroundColorSpan(hl), idx, idx + q.length,
                SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            idx = lower.indexOf(q, idx + q.length)
        }
        return span
    }

    /** Tekankan token @Nama di teks pesan (warna aksen + tebal). */
    private fun applyMentionSpans(span: SpannableString) {
        val text = span.toString()
        if (!text.contains('@')) return
        val names = (members.map { it.name } + "Semua")
            .filter { it.isNotEmpty() }
            .sortedByDescending { it.length }
        val lower = text.lowercase()
        val accent = getColor(R.color.accent)
        for (name in names) {
            val token = "@${name.lowercase()}"
            var idx = lower.indexOf(token)
            while (idx >= 0) {
                span.setSpan(
                    ForegroundColorSpan(accent), idx, idx + token.length,
                    SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                span.setSpan(
                    StyleSpan(Typeface.BOLD), idx, idx + token.length,
                    SpannableString.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                idx = lower.indexOf(token, idx + token.length)
            }
        }
    }

    private inner class MessageAdapter(private val items: List<ChatMessage>) : BaseAdapter() {
        override fun getCount(): Int = items.size
        override fun getItem(position: Int): Any = items[position]
        override fun getItemId(position: Int): Long = items[position].id

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: LayoutInflater.from(this@ChatActivity)
                .inflate(R.layout.item_message, parent, false)
            val msg = items[position]
            val own = msg.sender == Session.name
            val row = view.findViewById<LinearLayout>(R.id.rowMessage)
            val bubble = view.findViewById<LinearLayout>(R.id.bubble)
            val ivAvatar = view.findViewById<ImageView>(R.id.ivAvatar)
            val tvSender = view.findViewById<TextView>(R.id.tvSender)
            val tvTime = view.findViewById<TextView>(R.id.tvTime)
            val tvTo = view.findViewById<TextView>(R.id.tvTo)
            val tvText = view.findViewById<TextView>(R.id.tvText)

            if (own) {
                // Pesan sendiri: rata kanan, bubble gradien, tanpa avatar.
                row.gravity = Gravity.END
                ivAvatar.visibility = View.GONE
                bubble.setBackgroundResource(R.drawable.bg_bubble_own)
                tvSender.visibility = View.GONE
                tvTime.setTextColor(Color.parseColor("#E0D9FF"))
                tvTo.setTextColor(Color.parseColor("#E0D9FF"))
                tvText.setTextColor(Color.WHITE)
            } else {
                row.gravity = Gravity.START
                ivAvatar.visibility = View.VISIBLE
                ivAvatar.setImageBitmap(avatarBitmap(msg.sender))
                bubble.setBackgroundResource(R.drawable.bg_bubble_other)
                tvSender.visibility = View.VISIBLE
                tvSender.text = msg.sender
                tvTime.setTextColor(getColor(R.color.text_secondary))
                tvTo.setTextColor(getColor(R.color.text_secondary))
                tvText.setTextColor(getColor(R.color.bubble_other_text))
            }
            // Waktu + penanda kecil (v1.6): "(diedit)" bila pernah diedit, "📌" bila dipin.
            var timeText = formatTimeWib(msg.ts)
            if (!msg.deleted && msg.edited) timeText += " (diedit)"
            if (!msg.deleted && pinnedIds.contains(msg.id)) timeText += " 📌"
            tvTime.text = timeText
            if (msg.to.isNotEmpty() && msg.to != Supabase.BROADCAST_TO) {
                tvTo.visibility = View.VISIBLE
                tvTo.text = "→ ${msg.to}"
            } else {
                tvTo.visibility = View.GONE
            }
            // Kutipan balasan (v1.4): cari pesan asli di daftar lengkap.
            val llQuote = view.findViewById<LinearLayout>(R.id.llQuote)
            val tvQuote = view.findViewById<TextView>(R.id.tvQuote)
            if (msg.replyTo != null && !msg.deleted) {
                val original = messages.firstOrNull { it.id == msg.replyTo }
                val quoteText = when {
                    original == null -> getString(R.string.reply_unknown)
                    original.deleted -> getString(R.string.retracted)
                    else -> "${original.sender}: ${messageSnippet(original)}"
                }
                tvQuote.text = quoteText
                llQuote.visibility = View.VISIBLE
                // Ketuk kutipan: lompat ke pesan asli bila ada di daftar tampil.
                val originalPos = if (original != null) {
                    items.indexOfFirst { it.id == original.id }
                } else {
                    -1
                }
                if (originalPos >= 0) {
                    llQuote.setOnClickListener {
                        lvMessages.setSelection(originalPos)
                    }
                } else {
                    llQuote.setOnClickListener(null)
                }
            } else {
                llQuote.visibility = View.GONE
                llQuote.setOnClickListener(null)
            }
            // Isi pesan per kind (v1.6): teks / gambar / file / suara.
            // View didaur ulang ListView: semua tampilan media direset dulu.
            val ivMedia = view.findViewById<ImageView>(R.id.ivMedia)
            val llVoice = view.findViewById<LinearLayout>(R.id.llVoice)
            val btnVoicePlay = view.findViewById<TextView>(R.id.btnVoicePlay)
            val tvVoiceDuration = view.findViewById<TextView>(R.id.tvVoiceDuration)
            val llFile = view.findViewById<LinearLayout>(R.id.llFile)
            val tvFileName = view.findViewById<TextView>(R.id.tvFileName)
            ivMedia.visibility = View.GONE
            llVoice.visibility = View.GONE
            llFile.visibility = View.GONE
            if (msg.deleted) {
                tvText.visibility = View.VISIBLE
                tvText.text = getString(R.string.retracted)
            } else when (msg.kind) {
                "image" -> {
                    tvText.visibility = View.GONE
                    ivMedia.visibility = View.VISIBLE
                    loadImageInto(ivMedia, msg.text)
                    ivMedia.setOnClickListener { showImageFullscreen(msg.text) }
                }
                "file" -> {
                    tvText.visibility = View.GONE
                    llFile.visibility = View.VISIBLE
                    tvFileName.text = mediaFileName(msg.text)
                    tvFileName.setTextColor(
                        if (own) Color.WHITE else getColor(R.color.text_primary)
                    )
                    view.findViewById<TextView>(R.id.tvFileHint).setTextColor(
                        if (own) Color.parseColor("#E0D9FF")
                        else getColor(R.color.text_secondary)
                    )
                    llFile.setOnClickListener { downloadFile(msg.text) }
                }
                "voice" -> {
                    tvText.visibility = View.GONE
                    llVoice.visibility = View.VISIBLE
                    tvVoiceDuration.text = formatVoiceDuration(voiceSeconds(msg.text))
                    tvVoiceDuration.setTextColor(
                        if (own) Color.parseColor("#E0D9FF")
                        else getColor(R.color.text_secondary)
                    )
                    val playing = voicePlayingId == msg.id && voicePlaying
                    btnVoicePlay.text = if (playing) "⏸" else "▶"
                    btnVoicePlay.setOnClickListener { toggleVoice(msg) }
                }
                else -> {
                    tvText.visibility = View.VISIBLE
                    tvText.text = highlight(msg.text)
                }
            }
            // Chip reaksi (v1.4): satu chip per emoji; ketuk = toggle.
            val llReactions = view.findViewById<LinearLayout>(R.id.llReactions)
            llReactions.removeAllViews()
            if (!msg.deleted && msg.reactions.isNotEmpty()) {
                val density = resources.displayMetrics.density
                for ((emoji, names) in msg.reactions) {
                    val chip = TextView(this@ChatActivity).apply {
                        text = "$emoji ${names.size}"
                        textSize = 13f
                        setTextColor(Color.WHITE)
                        setBackgroundResource(R.drawable.bg_pill)
                        setPadding(
                            (10 * density).toInt(), (4 * density).toInt(),
                            (10 * density).toInt(), (4 * density).toInt()
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            marginEnd = (6 * density).toInt()
                        }
                        setOnClickListener { toggleReaction(msg, emoji) }
                        setOnLongClickListener {
                            Toast.makeText(
                                this@ChatActivity,
                                getString(
                                    R.string.reaction_by, emoji, names.joinToString(", ")
                                ),
                                Toast.LENGTH_SHORT
                            ).show()
                            true
                        }
                    }
                    llReactions.addView(chip)
                }
                llReactions.visibility = View.VISIBLE
            } else {
                llReactions.visibility = View.GONE
            }
            return view
        }
    }
}
