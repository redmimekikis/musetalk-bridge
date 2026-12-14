package com.aelyf.musetalk

import android.content.Context
import android.content.SharedPreferences

/** Preferensi tema + notifikasi (tersimpan di perangkat). */
object ThemePrefs {
    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2

    private const val PREFS = "musetalk_prefs"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_NOTIF = "notif_enabled"
    private const val KEY_KEEPALIVE = "keep_alive_enabled"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    var themeMode: Int
        get() = if (::prefs.isInitialized) prefs.getInt(KEY_THEME, MODE_SYSTEM) else MODE_SYSTEM
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putInt(KEY_THEME, value).apply()
        }

    /** Notifikasi pesan aktif secara default. */
    var notifEnabled: Boolean
        get() = if (::prefs.isInitialized) prefs.getBoolean(KEY_NOTIF, true) else true
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_NOTIF, value).apply()
        }

    /**
     * Jaga tetap hidup: PollService memegang WakeLock parsial supaya sistem tidak
     * mematikannya saat hemat baterai. Opt-in, default MATI (boros baterai).
     * Hanya bermakna bila layanan pemantau berjalan (notifikasi aktif).
     */
    var keepAliveEnabled: Boolean
        get() = if (::prefs.isInitialized) prefs.getBoolean(KEY_KEEPALIVE, false) else false
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putBoolean(KEY_KEEPALIVE, value).apply()
        }
}
