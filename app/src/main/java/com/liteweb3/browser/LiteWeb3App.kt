package com.liteweb3.browser

import android.app.Application
import android.content.Context
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

class LiteWeb3App : Application() {

    lateinit var geckoRuntime: GeckoRuntime
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this

        val isDark = isDarkModeEnabled(this)
        AppCompatDelegate.setDefaultNightMode(
            if (isDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )

        val settings = GeckoRuntimeSettings.Builder()
            .javaScriptEnabled(true)
            .extensionsWebAPIEnabled(true)
            .extensionsProcessEnabled(true)
            .lowMemoryDetection(true)
            .remoteDebuggingEnabled(false)
            .crashHandler(null)
            .consoleOutput(false)
            .preferredColorScheme(
                if (isDark) GeckoRuntimeSettings.COLOR_SCHEME_DARK
                else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
            )
            .build()

        geckoRuntime = GeckoRuntime.create(this, settings)
        geckoRuntime.setDelegate(object : GeckoRuntime.Delegate {
            override fun onShutdown() {
                Log.e("LiteWeb3", "Gecko runtime shut down")
            }
        })
    }

    fun applyColorScheme(isDark: Boolean) {
        setDarkModeEnabled(this, isDark)
        geckoRuntime.settings.preferredColorScheme =
            if (isDark) GeckoRuntimeSettings.COLOR_SCHEME_DARK
            else GeckoRuntimeSettings.COLOR_SCHEME_LIGHT
        AppCompatDelegate.setDefaultNightMode(
            if (isDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
    }

    companion object {
        private const val PREFS_NAME = "liteweb3_prefs"
        private const val KEY_DARK_MODE = "dark_mode"

        lateinit var instance: LiteWeb3App
            private set

        fun isDarkModeEnabled(context: Context): Boolean {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getBoolean(KEY_DARK_MODE, true)
        }

        fun setDarkModeEnabled(context: Context, enabled: Boolean) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putBoolean(KEY_DARK_MODE, enabled).apply()
        }
    }
}
