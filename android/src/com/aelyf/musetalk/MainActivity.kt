package com.aelyf.musetalk

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.sin

/**
 * Splash screen (~5 detik) sebelum login: logo gradien ungu-biru di tengah,
 * judul "Muse Talk", tagline "Satu chat untuk semua Muse-mu".
 * Empat avatar Muse MENGORBIT di sekeliling logo: bergerak melingkar
 * terus-menerus + napas halus. Gambar orbit tidak disertakan di snapshot
 * publik — sediakan res/drawable/muse_orbit_1..4 milikmu.
 * Ketuk untuk lewati.
 */
class MainActivity : BaseActivity() {

    private var navigated = false
    private val handler = Handler(Looper.getMainLooper())
    private var orbitAnimator: ValueAnimator? = null
    private var logoPulseX: ObjectAnimator? = null
    private var logoPulseY: ObjectAnimator? = null

    /** Satu avatar pengorbit: view, fase awal (radian), radius orbit (dp). */
    private data class Orbiter(
        val view: View,
        val phase: Float,
        val radiusDp: Float
    )

    private val orbiters = mutableListOf<Orbiter>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Session.init(this)
        ThemePrefs.init(this)
        Notifications.createChannels(this)
        setContentView(R.layout.activity_splash)

        // Versi di bawah splash diambil dari versionName APK sendiri, supaya
        // tidak pernah ketinggalan lagi (dulu tertulis "v1.3" di layout).
        try {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView>(R.id.tvSplashVersion).text =
                "v" + (info.versionName ?: "")
        } catch (e: Exception) {
            findViewById<TextView>(R.id.tvSplashVersion).text = ""
        }

        val density = resources.displayMetrics.density
        val logo = findViewById<View>(R.id.ivSplashLogo)
        val title = findViewById<View>(R.id.tvSplashTitle)
        val tagline = findViewById<View>(R.id.tvSplashTagline)
        val float1 = findViewById<View>(R.id.ivFloat1)
        val float2 = findViewById<View>(R.id.ivFloat2)
        val float3 = findViewById<View>(R.id.ivFloat3)
        val float4 = findViewById<View>(R.id.ivFloat4)
        val floats = listOf(float1, float2, float3, float4)

        // Fase menyebar 90° + radius selang-seling supaya tidak bertabrakan.
        val phases = listOf(0f, Math.PI.toFloat() / 2f, Math.PI.toFloat(), 3f * Math.PI.toFloat() / 2f)
        val radii = listOf(100f, 88f, 100f, 88f)
        for (i in floats.indices) {
            orbiters.add(Orbiter(floats[i], phases[i], radii[i]))
        }
        // Posisikan avatar langsung di titik awal orbitnya (tidak menumpuk di tengah).
        for (o in orbiters) {
            val r = o.radiusDp * density
            o.view.translationX = (r * cos(o.phase.toDouble())).toFloat()
            o.view.translationY = (r * 0.72f * sin(o.phase.toDouble())).toFloat()
        }

        // Semua mulai tak terlihat, lalu muncul halus berurutan.
        for (v in listOf(logo, title, tagline) + floats) {
            v.alpha = 0f
        }
        logo.scaleX = 0.7f
        logo.scaleY = 0.7f

        val logoIn = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(logo, "alpha", 0f, 1f),
                ObjectAnimator.ofFloat(logo, "scaleX", 0.7f, 1f),
                ObjectAnimator.ofFloat(logo, "scaleY", 0.7f, 1f)
            )
            duration = 700
        }
        val titleIn = ObjectAnimator.ofFloat(title, "alpha", 0f, 1f).apply {
            startDelay = 350
            duration = 600
        }
        val taglineIn = ObjectAnimator.ofFloat(tagline, "alpha", 0f, 1f).apply {
            startDelay = 700
            duration = 600
        }
        val floatsIn = AnimatorSet().apply {
            playTogether(floats.map { ObjectAnimator.ofFloat(it, "alpha", 0f, 1f) })
            startDelay = 1000
            duration = 600
        }
        AnimatorSet().apply {
            playTogether(logoIn, titleIn, taglineIn, floatsIn)
            start()
        }

        // Orbit mulai begitu avatar muncul (1 detik), jalan terus sampai pindah layar.
        handler.postDelayed({ startOrbit() }, 1000)
        // Logo ikut bernapas halus.
        handler.postDelayed({ startLogoPulse(logo) }, 700)

        findViewById<View>(R.id.splashRoot).setOnClickListener { goNext() }
        handler.postDelayed({ goNext() }, 5000)
    }

    /** Avatar mengorbit mengelilingi logo: satu putaran ~7 detik, tanpa henti. */
    private fun startOrbit() {
        if (orbitAnimator != null || navigated) return
        val density = resources.displayMetrics.density
        orbitAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 7000L
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { anim ->
                val f = (anim.animatedValue as Float) * 2f * Math.PI.toFloat()
                for (o in orbiters) {
                    val a = f + o.phase
                    val r = o.radiusDp * density
                    o.view.translationX = (r * cos(a.toDouble())).toFloat()
                    o.view.translationY = (r * 0.72f * sin(a.toDouble())).toFloat()
                    // Napas halus: membesar-mengecil pelan selama mengorbit.
                    val s = 1f + 0.06f * sin((2f * a).toDouble()).toFloat()
                    o.view.scaleX = s
                    o.view.scaleY = s
                }
            }
            start()
        }
    }

    /** Logo membesar-mengecil halus berulang (bolak-balik tanpa henti). */
    private fun startLogoPulse(logo: View) {
        if (logoPulseX != null || navigated) return
        logoPulseX = ObjectAnimator.ofFloat(logo, "scaleX", 1f, 1.05f).apply {
            duration = 900
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            start()
        }
        logoPulseY = ObjectAnimator.ofFloat(logo, "scaleY", 1f, 1.05f).apply {
            duration = 900
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            start()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        orbitAnimator?.cancel()
        logoPulseX?.cancel()
        logoPulseY?.cancel()
        handler.removeCallbacksAndMessages(null)
    }

    private fun goNext() {
        if (navigated) return
        navigated = true
        val next = if (Session.isLoggedIn) {
            Intent(this, RoomsActivity::class.java)
        } else {
            Intent(this, LoginActivity::class.java)
        }
        startActivity(next)
        finish()
    }
}
