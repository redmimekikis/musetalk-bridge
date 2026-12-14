package com.aelyf.musetalk

import android.content.Context

/** Ruangan yang dibisukan (v1.6): notifikasi pesan ruangan itu dimatikan.
 * Pesan tetap tampil normal saat aplikasi dibuka; mute hanya mematikan
 * notifikasi (dicek PollService sebelum menampilkan notifikasi). */
object MutePrefs {
    private const val PREFS = "musetalk_mute"
    private const val KEY_MUTED = "muted_rooms"

    fun isMuted(context: Context, room: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getStringSet(KEY_MUTED, emptySet())?.contains(room) == true
    }

    fun setMuted(context: Context, room: String, muted: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY_MUTED, emptySet())?.toMutableSet()
            ?: mutableSetOf()
        if (muted) set.add(room) else set.remove(room)
        prefs.edit().putStringSet(KEY_MUTED, set).apply()
    }
}
