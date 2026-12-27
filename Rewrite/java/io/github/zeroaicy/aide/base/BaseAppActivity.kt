package io.github.zeroaicy.aide.base

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.lifecycleScope
import androidx.viewbinding.ViewBinding
import com.hjq.language.MultiLanguages
import com.hjq.language.OnLanguageListener
import io.github.zeroaicy.aide.preference.ZeroAicySetting
import io.github.zeroaicy.aide.ui.windowpreferences.WindowPreferencesManager
import io.github.zeroaicy.aide.utils.ActivityBinding
import io.github.zeroaicy.aide.utils.ActivityBindingDelegate
import io.github.zeroaicy.util.Log
import kotlinx.coroutines.CoroutineScope
import java.util.Locale

/*
author : 罪慾
date : 2024/12/25 09:59
description : QQ3115093767
*/

abstract class BaseAppActivity<VB : ViewBinding> : AppCompatActivity(),
    ActivityBinding<VB> by ActivityBindingDelegate() {

    /**
     * Lifecycle-aware coroutine scope so work is cancelled automatically on destroy.
     */
    protected val mScope: CoroutineScope
        get() = lifecycleScope

    private var lastAppliedLightTheme: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        applyNightMode(recreateIfChanged = false)

        if (shouldApplyEdgeToEdgePreference()) {
            val windowPreferencesManager = WindowPreferencesManager(this)
            windowPreferencesManager.applyEdgeToEdgePreference(window)
        }

        registerLanguageListener()
        this.setContentViewWithBinding()
    }

    override fun onConfigurationChanged(configuration: Configuration) {
        super.onConfigurationChanged(configuration)
        applyNightMode(recreateIfChanged = true)
    }

    private fun applyNightMode(recreateIfChanged: Boolean) {
        if (ZeroAicySetting.enableFollowSystem()) {
            val shouldUseLightTheme = !ZeroAicySetting.isNightMode(this)
            if (ZeroAicySetting.isLightTheme() != shouldUseLightTheme) {
                ZeroAicySetting.setLightTheme(shouldUseLightTheme)
            }
        }

        val isLightTheme = ZeroAicySetting.isLightTheme()
        val targetMode = if (isLightTheme) {
            AppCompatDelegate.MODE_NIGHT_NO
        } else {
            AppCompatDelegate.MODE_NIGHT_YES
        }
        AppCompatDelegate.setDefaultNightMode(targetMode)

        val changed = lastAppliedLightTheme != null && lastAppliedLightTheme != isLightTheme
        lastAppliedLightTheme = isLightTheme
        if (recreateIfChanged && changed && !isFinishing && !isDestroyed) {
            recreate()
        }
    }

    private fun registerLanguageListener() {
        MultiLanguages.setOnLanguageListener(object : OnLanguageListener {
            override fun onAppLocaleChange(oldLocale: Locale, newLocale: Locale) {
                Log.i(
                    "MultiLanguages",
                    "App locale changed: $oldLocale -> $newLocale"
                )
                if (!isFinishing && !isDestroyed) {
                    runOnUiThread { recreate() }
                }
            }

            override fun onSystemLocaleChange(oldLocale: Locale, newLocale: Locale) {
                Log.i(
                    "MultiLanguages",
                    "System locale changed: $oldLocale -> $newLocale, followSystem=${MultiLanguages.isSystemLanguage(this@BaseAppActivity)}"
                )
                if (MultiLanguages.isSystemLanguage(this@BaseAppActivity) && !isFinishing && !isDestroyed) {
                    runOnUiThread { recreate() }
                }
            }
        })
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(MultiLanguages.attach(newBase))
    }

    open fun shouldApplyEdgeToEdgePreference(): Boolean {
        return true
    }
}
