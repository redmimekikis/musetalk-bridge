package com.aelyf.musetalk

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader

/** Avatar tiap anggota (gambar bulat + huruf awal). */
object Avatars {

    /**
     * Drawable avatar untuk anggota. Snapshot publik ini tidak menyertakan
     * gambar avatar pribadi, jadi semua anggota memakai satu placeholder
     * `avatar_default` — sediakan file res/drawable/avatar_default.png
     * (atau .xml) milikmu, atau petakan nama -> drawable sendiri di sini.
     */
    fun resIdFor(name: String): Int = R.drawable.avatar_default

    /** Potong gambar avatar menjadi lingkaran (untuk ImageView). */
    fun circular(resources: Resources, resId: Int, sizePx: Int): Bitmap {
        val src = BitmapFactory.decodeResource(resources, resId)
        val scaled = Bitmap.createScaledBitmap(src, sizePx, sizePx, true)
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val radius = sizePx / 2f
        canvas.drawCircle(radius, radius, radius, paint)
        return out
    }
}
