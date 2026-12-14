package com.aelyf.musetalk

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View

/**
 * Wallpaper ruang obrolan (v1.4, P0 dari teardown Musenatix §6):
 * gradien bawaan atau gambar dari galeri, tersimpan per perangkat.
 * Gambar sendiri disimpan sebagai URI dokumen (izin baca persisten),
 * bukan disalin ke aplikasi — jadi tidak menambah ukuran APK.
 */
object WallpaperPrefs {
    const val MODE_DEFAULT = "default"
    const val MODE_PURPLE = "purple"
    const val MODE_GREEN = "green"
    const val MODE_DARK = "dark"
    const val MODE_CUSTOM = "custom"

    private const val PREFS = "musetalk_wallpaper"
    private const val KEY_MODE = "mode"
    private const val KEY_URI = "custom_uri"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    var mode: String
        get() = if (::prefs.isInitialized) {
            prefs.getString(KEY_MODE, MODE_DEFAULT) ?: MODE_DEFAULT
        } else MODE_DEFAULT
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putString(KEY_MODE, value).apply()
        }

    var customUri: String
        get() = if (::prefs.isInitialized) {
            prefs.getString(KEY_URI, "") ?: ""
        } else ""
        set(value) {
            if (::prefs.isInitialized) prefs.edit().putString(KEY_URI, value).apply()
        }

    /** Terapkan wallpaper ke tampilan chat (latar root). */
    fun applyTo(view: View, context: Context) {
        init(context)
        when (mode) {
            MODE_PURPLE -> view.setBackgroundResource(R.drawable.wp_gradient_purple)
            MODE_GREEN -> view.setBackgroundResource(R.drawable.wp_gradient_green)
            MODE_DARK -> view.setBackgroundResource(R.drawable.wp_gradient_dark)
            MODE_CUSTOM -> {
                val bmp = loadCustomBitmap(context)
                if (bmp != null) {
                    val drawable = BitmapDrawable(context.resources, bmp)
                    drawable.gravity = Gravity.FILL
                    view.background = drawable
                } else {
                    // Gambar hilang/tidak bisa dibaca: kembali ke bawaan.
                    view.setBackgroundResource(R.color.bg)
                }
            }
            else -> view.setBackgroundResource(R.color.bg)
        }
    }

    /** Muat gambar sendiri secukupnya (sisi terpanjang maks ~1080px). */
    private fun loadCustomBitmap(context: Context): android.graphics.Bitmap? {
        val uriStr = customUri
        if (uriStr.isEmpty()) return null
        return try {
            val uri = Uri.parse(uriStr)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            while (maxSide / sample > 1080) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            }
        } catch (e: Exception) {
            null
        }
    }
}
