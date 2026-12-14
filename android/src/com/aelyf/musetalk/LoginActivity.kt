package com.aelyf.musetalk

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast

/** Layar 1 — Masuk dengan email + sandi (Auth Supabase). */
class LoginActivity : BaseActivity() {

    private lateinit var etEmail: EditText
    private lateinit var etPassword: EditText
    private lateinit var btnLogin: Button
    private lateinit var tvError: TextView
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.init(this)
        setContentView(R.layout.activity_login)

        etEmail = findViewById(R.id.etEmail)
        etPassword = findViewById(R.id.etPassword)
        btnLogin = findViewById(R.id.btnLogin)
        tvError = findViewById(R.id.tvError)
        progress = findViewById(R.id.progressLogin)

        btnLogin.setOnClickListener { doLogin() }
    }

    private fun doLogin() {
        val email = etEmail.text.toString().trim()
        val password = etPassword.text.toString()
        if (email.isEmpty() || password.isEmpty()) {
            showError("Isi email dan sandi dulu.")
            return
        }
        setBusy(true)
        Thread {
            try {
                val auth = Supabase.signIn(email, password)
                // Nama anggota diambil dari email (bagian sebelum @) bila belum dikenal.
                val name = memberNameFor(email)
                Session.save(auth.accessToken, auth.refreshToken, auth.expiresIn, email, name)
                if (auth.userId.isNotEmpty()) Session.saveUserId(auth.userId)
                // Daftarkan token FCM (v1.7) diam-diam; gagal tidak mengganggu login.
                FcmTokenRegistrar.registerCurrent(applicationContext)
                runOnUiThread {
                    setBusy(false)
                    if (ThemePrefs.notifEnabled) PollService.start(this)
                    startActivity(Intent(this, RoomsActivity::class.java))
                    finish()
                }
            } catch (e: ApiException) {
                runOnUiThread {
                    setBusy(false)
                    showError(getString(R.string.login_failed))
                }
            } catch (e: NetworkException) {
                runOnUiThread {
                    setBusy(false)
                    showError(getString(R.string.network_error))
                }
            } catch (e: Exception) {
                runOnUiThread {
                    setBusy(false)
                    showError(getString(R.string.login_failed))
                }
            }
        }.start()
    }

    private fun memberNameFor(email: String): String {
        // Nama tampilan diturunkan dari bagian email sebelum "@"
        // (huruf pertama kapital). Samakan dengan kolom members.name
        // untuk akun ini di database, supaya DM/reaksi mengenali kamu.
        val local = email.substringBefore("@").trim()
        if (local.isEmpty()) return "Anggota"
        return local.replaceFirstChar { it.uppercase() }
    }

    private fun setBusy(busy: Boolean) {
        progress.visibility = if (busy) View.VISIBLE else View.GONE
        btnLogin.isEnabled = !busy
        etEmail.isEnabled = !busy
        etPassword.isEnabled = !busy
        if (busy) tvError.visibility = View.GONE
    }

    private fun showError(msg: String) {
        tvError.text = msg
        tvError.visibility = View.VISIBLE
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
