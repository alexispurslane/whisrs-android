package dev.alexispurslane.whisrs

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype

/** Enabled fallback voice IME + exact voice subtype for one-tap offline switching. */
data class FallbackVoiceIme(
    val id: String,
    val subtype: InputMethodSubtype,
)

/**
 * Helpers for checking Android IME enablement, selecting Whisrs Voice inside FUTO Keyboard,
 * and falling back to another voice IME when offline.
 */
object FutoIntegration {

    private val FUTO_PACKAGES = listOf(
        "org.futo.inputmethod.latin.playstore",
        "org.futo.inputmethod.latin",
    )

    fun isWhisrsImeEnabled(context: Context): Boolean =
        findWhisrsImeId(context) != null

    fun findWhisrsImeId(context: Context): String? {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return null
        return imm.enabledInputMethodList
            .firstOrNull { it.packageName == context.packageName }
            ?.id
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

    fun isFloatingBubbleEnabled(context: Context): Boolean {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val target = ComponentName(context, FloatingDictationService::class.java)
        return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { info ->
            val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
            serviceInfo.packageName == target.packageName && serviceInfo.name == target.className
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /** Opens Android's App Info screen for Whisrs Voice (needed for Restricted Settings & mic perms). */
    fun openAppInfoSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    /**
     * Opens FUTO Keyboard's settings screen so the user can open `Voice Input` and enable
     * `Disable built-in voice input` (which delegates FUTO's microphone key to Android's
     * external auxiliary voice IME). Returns `false` if FUTO Keyboard is not installed.
     */
    fun openFutoSettings(context: Context): Boolean {
        val futoPkg = findInstalledFutoPackage(context) ?: return false
        val launch = context.packageManager.getLaunchIntentForPackage(futoPkg) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(launch)
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Finds another enabled IME that declares an enabled `voice` subtype (such as standalone FUTO
     * Voice Input or Google Voice Typing) for one-tap offline fallback.
     */
    fun findFallbackVoiceIme(context: Context): FallbackVoiceIme? {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            ?: return null
        for (info in imm.enabledInputMethodList) {
            if (info.packageName == context.packageName) continue
            val voiceSubtype = imm.getEnabledInputMethodSubtypeList(info, true)
                .firstOrNull { it.mode.equals("voice", ignoreCase = true) }
            if (voiceSubtype != null) {
                return FallbackVoiceIme(id = info.id, subtype = voiceSubtype)
            }
        }
        return null
    }
}
