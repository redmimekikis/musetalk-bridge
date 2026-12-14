package com.aelyf.musetalk

import android.content.Context
import android.content.SharedPreferences

/** Sesi Auth Supabase yang disimpan di perangkat (tidak login ulang tiap buka). */
object Session {
    private const val PREFS = "musetalk_session"
    private const val KEY_ACCESS = "access_token"
    private const val KEY_REFRESH = "refresh_token"
    private const val KEY_EXPIRES_AT = "expires_at"
    private const val KEY_EMAIL = "email"
    private const val KEY_NAME = "name"
    private const val KEY_ROLE = "role"
    private const val KEY_USER_ID = "user_id"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    fun save(accessToken: String, refreshToken: String, expiresInSec: Long, email: String, name: String) {
        val expiresAt = System.currentTimeMillis() / 1000 + expiresInSec
        prefs.edit()
            .putString(KEY_ACCESS, accessToken)
            .putString(KEY_REFRESH, refreshToken)
            .putLong(KEY_EXPIRES_AT, expiresAt)
            .putString(KEY_EMAIL, email)
            .putString(KEY_NAME, name)
            .apply()
    }

    fun updateTokens(accessToken: String, refreshToken: String, expiresInSec: Long) {
        val expiresAt = System.currentTimeMillis() / 1000 + expiresInSec
        prefs.edit()
            .putString(KEY_ACCESS, accessToken)
            .putString(KEY_REFRESH, refreshToken)
            .putLong(KEY_EXPIRES_AT, expiresAt)
            .apply()
    }

    val accessToken: String get() = prefs.getString(KEY_ACCESS, "") ?: ""
    val refreshToken: String get() = prefs.getString(KEY_REFRESH, "") ?: ""
    val email: String get() = prefs.getString(KEY_EMAIL, "") ?: ""
    val name: String get() = prefs.getString(KEY_NAME, "") ?: ""
    val role: String get() = prefs.getString(KEY_ROLE, "") ?: ""
    /** UUID Auth milik sendiri (members.id) — dipakai untuk member_tokens (v1.7). */
    val userId: String get() = prefs.getString(KEY_USER_ID, "") ?: ""

    fun saveRole(role: String) {
        prefs.edit().putString(KEY_ROLE, role).apply()
    }

    fun saveUserId(userId: String) {
        prefs.edit().putString(KEY_USER_ID, userId).apply()
    }

    /** Token dianggap kedaluwarsa bila sisa waktunya di bawah 60 detik. */
    val isExpired: Boolean
        get() {
            val exp = prefs.getLong(KEY_EXPIRES_AT, 0)
            return exp == 0L || exp < System.currentTimeMillis() / 1000 + 60
        }

    val isLoggedIn: Boolean get() = accessToken.isNotEmpty()

    fun clear() {
        prefs.edit().clear().apply()
    }
}
