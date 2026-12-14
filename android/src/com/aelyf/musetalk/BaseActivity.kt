package com.aelyf.musetalk

import android.app.Activity
import android.content.Context
import android.content.res.Configuration

/** Activity dasar: menerapkan mode tema (sistem/terang/gelap) sebelum tampilan dibuat. */
open class BaseActivity : Activity() {

    override fun attachBaseContext(newBase: Context) {
        ThemePrefs.init(newBase)
        val config = Configuration(newBase.resources.configuration)
        val nightMask = Configuration.UI_MODE_NIGHT_MASK
        val current = config.uiMode and nightMask
        val wanted = when (ThemePrefs.themeMode) {
            ThemePrefs.MODE_LIGHT -> Configuration.UI_MODE_NIGHT_NO
            ThemePrefs.MODE_DARK -> Configuration.UI_MODE_NIGHT_YES
            else -> current
        }
        if (wanted != current) {
            config.uiMode = (config.uiMode and nightMask.inv()) or wanted
            super.attachBaseContext(newBase.createConfigurationContext(config))
        } else {
            super.attachBaseContext(newBase)
        }
    }
}
