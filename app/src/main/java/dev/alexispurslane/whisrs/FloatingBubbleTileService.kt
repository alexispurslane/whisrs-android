package dev.alexispurslane.whisrs

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import dev.alexispurslane.whisrs.core.DictationCoordinator
import dev.alexispurslane.whisrs.core.formatSnoozeRemaining

/**
 * Android Quick Settings tile letting users snooze or wake the floating dictation bubble
 * (or jump directly to Accessibility settings if the bubble service isn't enabled yet).
 */
class FloatingBubbleTileService : TileService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var listening = false

    private val coordinatorListener: () -> Unit = {
        mainHandler.post {
            if (listening) {
                updateTileState()
            }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        listening = true
        SettingsStore(this).syncSnoozeToCoordinator()
        DictationCoordinator.addListener(coordinatorListener)
        updateTileState()
    }

    override fun onStopListening() {
        listening = false
        DictationCoordinator.removeListener(coordinatorListener)
        mainHandler.removeCallbacksAndMessages(null)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun handleTileClick() {
        if (!FutoIntegration.isFloatingBubbleEnabled(this)) {
            val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }
        val store = SettingsStore(this)
        if (DictationCoordinator.isBubbleSnoozed()) {
            store.clearBubbleSnooze()
        } else {
            store.snoozeBubble()
        }
        updateTileState()
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        val enabled = FutoIntegration.isFloatingBubbleEnabled(this)
        val snoozed = DictationCoordinator.isBubbleSnoozed()
        tile.label = getString(R.string.floating_bubble_tile_label)
        when {
            !enabled -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Off · tap to enable"
            }
            snoozed -> {
                tile.state = Tile.STATE_INACTIVE
                tile.subtitle = "Snoozed (${formatSnoozeRemaining(DictationCoordinator.bubbleSnoozeRemainingMs())})"
            }
            else -> {
                tile.state = Tile.STATE_ACTIVE
                tile.subtitle = "Ready"
            }
        }
        tile.updateTile()
    }
}
