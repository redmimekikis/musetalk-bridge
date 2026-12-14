package com.aelyf.musetalk

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Penangkap crash DIAGNOSTIK (v1.7.1-diag).
 *
 * Dipasang sebagai ContentProvider dengan initOrder 1000 — LEBIH TINGGI dari
 * FirebaseInitProvider (100), sehingga handler terpasang SEBELUM Firebase
 * diinisialisasi. Tanpa ini, crash di FirebaseInitProvider tidak tertangkap
 * karena MainActivity belum sempat jalan.
 *
 * Saat crash tak tertangkap terjadi:
 *  1. Stack trace ditulis ke file eksternal (Download/musetalk-crash.txt)
 *     dan ke SharedPreferences, supaya tidak hilang bila proses mati.
 *  2. CrashActivity dibuka (NEW_TASK) menampilkan stack trace di layar,
 *     supaya pengguna bisa screenshot dan mengirimkannya ke pengembang.
 *
 * HAPUS provider ini + CrashActivity setelah penyebab crash ketemu.
 */
class CrashInitProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        val appContext = context?.applicationContext ?: return true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val trace = buildReport(thread, throwable)
                saveReport(appContext, trace)
                val intent = Intent(appContext, CrashActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    putExtra(CrashActivity.EXTRA_TRACE, trace)
                }
                appContext.startActivity(intent)
            } catch (ignored: Exception) {
            }
            // Biarkan handler bawaan menutup proses seperti biasa.
            previous?.uncaughtException(thread, throwable)
                ?: android.os.Process.killProcess(android.os.Process.myPid())
        }
        return true
    }

    private fun buildReport(thread: Thread, throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            appendLine("Muse Talk v1.7.1-diag — CRASH")
            appendLine("Waktu: $stamp")
            appendLine("Perangkat: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})")
            appendLine("Thread: ${thread.name}")
            appendLine()
            append(sw.toString())
        }
    }

    private fun saveReport(context: Context, trace: String) {
        try {
            // File di Download — mudah ditemukan pengguna.
            val downloads = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS
            )
            File(downloads, "musetalk-crash.txt").writeText(trace)
        } catch (ignored: Exception) {
        }
        try {
            context.getSharedPreferences("musetalk_crash", Context.MODE_PRIVATE)
                .edit().putString("last_crash", trace).apply()
        } catch (ignored: Exception) {
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0
}
