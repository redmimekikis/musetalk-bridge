package com.aelyf.musetalk

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Layar DIAGNOSTIK: menampilkan stack trace crash supaya pengguna bisa
 * screenshot dan mengirimkannya ke pengembang. Bukan bagian dari aplikasi normal.
 */
class CrashActivity : Activity() {

    companion object {
        const val EXTRA_TRACE = "trace"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val trace = intent.getStringExtra(EXTRA_TRACE)
            ?: getSharedPreferences("musetalk_crash", Context.MODE_PRIVATE)
                .getString("last_crash", "(tidak ada jejak crash)")
            ?: "(tidak ada jejak crash)"

        val scroll = ScrollView(this)
        val text = TextView(this).apply {
            text = "Aplikasi crash saat dibuka.\n\nMohon screenshot layar ini dan kirim ke pengembang.\n\n$trace"
            textSize = 13f
            setPadding(32, 32, 32, 32)
            setTextIsSelectable(true)
        }
        scroll.addView(text)

        val copyBtn = Button(this).apply {
            setText("Salin laporan crash")
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("crash", trace))
                Toast.makeText(this@CrashActivity, "Disalin — tempel ke chat pengembang.", Toast.LENGTH_LONG).show()
            }
        }

        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(copyBtn)
            addView(scroll)
        }
        setContentView(layout)
    }
}
