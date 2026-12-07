package dev.alexispurslane.whisrs

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.view.inputmethod.InputMethodInfo
import android.view.inputmethod.InputMethodManager

/**
 * Helpers for checking Android IME enablement, selecting Whisrs Voice inside FUTO Keyboard,
 * and falling back to another voice IME when offline.
 */
object FutoIntegration {

    private val FUTO_PACKAGES = listOf(
        "org.futo.inputmethod.latin.playstore",
        "org.futo.inputmethod.latin",
    )

    private const val FUTO_VOICE_SWITCH_ACTIVITY =
        "org.futo.inputmethod.latin.uix.settings.VoiceInputSwitchActivity"

    fun isWhisrsImeEnabled(context: Context): Boolean {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return false
        return imm.enabledInputMethodList.any { it.packageName == context.packageName }
    }

    fun findInstalledFutoPackage(context: Context): String? {
        val pm = context.packageManager
        return FUTO_PACKAGES.firstOrNull { pkg ->
            try {
                pm.getPackageInfo(pkg, 0)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    fun openAndroidKeyboardSettings(context: Context) {
        val intent = Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /**
     * Opens FUTO Keyboard's built-in confirmation popup to set Whisrs Voice as the external
     * voice backend. Returns `false` if FUTO Keyboard is not installed or rejects the intent.
     */
    fun openFutoVoiceSwitchPopup(context: Context): Boolean {
        val futoPkg = findInstalledFutoPackage(context) ?: return false
        val popupIntent = Intent().apply {
            component = ComponentName(futoPkg, FUTO_VOICE_SWITCH_ACTIVITY)
            putExtra("targetPackage", context.packageName)
            putExtra("mode", "popup")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(popupIntent)
            true
        } catch (_: Exception) {
            val launch = context.packageManager.getLaunchIntentForPackage(futoPkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launch)
                true
            } else {
                false
            }
        }
    }

    /**
     * Finds another enabled IME that declares a `voice` subtype (such as standalone FUTO Voice
     * Input or Google Voice Typing) for one-tap offline fallback.
     */
    fun findFallbackVoiceIme(context: Context): InputMethodInfo? {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return null
        return imm.enabledInputMethodList.firstOrNull { info ->
            if (info.packageName == context.packageName) return@firstOrNull false
            (0 until info.subtypeCount).any { idx ->
                info.getSubtypeAt(idx).mode.equals("voice", ignoreCase = true)
            }
        }
    }
}
