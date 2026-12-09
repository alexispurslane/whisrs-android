package dev.alexispurslane.whisrs.core

import java.util.concurrent.CopyOnWriteArrayList

/** Which user-facing surface currently owns microphone capture. */
enum class DictationSurface {
    VoiceIme,
    FloatingBubble,
}

/** Predefined floating-bubble snooze durations assignable to any of the 3 bottom drop slots. */
enum class SnoozeDuration(
    val storageKey: String,
    val shortLabel: String,
    val fullLabel: String,
    val durationMs: Long,
) {
    TenMinutes("10m", "10m", "10 minutes", 10L * 60L * 1000L),
    ThirtyMinutes("30m", "30m", "30 minutes", 30L * 60L * 1000L),
    OneHour("1h", "1h", "1 hour", 60L * 60L * 1000L),
    FourHours("4h", "4h", "4 hours", 4L * 60L * 60L * 1000L),
    TwelveHours("12h", "12h", "12 hours", 12L * 60L * 60L * 1000L),
    OneDay("1d", "1d", "1 day", 24L * 60L * 60L * 1000L),
    TwoDays("2d", "2d", "2 days", 48L * 60L * 60L * 1000L),
    OneWeek("1w", "1w", "1 week", 7L * 24L * 60L * 60L * 1000L),
    ;

    companion object {
        const val SLOT_COUNT: Int = 3
        val DEFAULT_SLOTS: List<SnoozeDuration> = listOf(ThirtyMinutes, OneDay, TwoDays)

        fun fromStorageKey(raw: String?): SnoozeDuration? =
            entries.firstOrNull { it.storageKey == raw?.trim() }

        fun parseSlots(raw: String?): List<SnoozeDuration> {
            if (raw.isNullOrBlank()) return DEFAULT_SLOTS
            val parts = raw.split(',')
            if (parts.size != SLOT_COUNT) return DEFAULT_SLOTS
            val parsed = parts.mapNotNull(::fromStorageKey)
            return if (parsed.size == SLOT_COUNT) parsed else DEFAULT_SLOTS
        }

        fun encodeSlots(slots: List<SnoozeDuration>): String {
            val normalized = if (slots.size == SLOT_COUNT) slots else DEFAULT_SLOTS
            return normalized.joinToString(",") { it.storageKey }
        }
    }
}

/** Formats remaining snooze time cleanly across minutes, hours, and multi-day spans. */
fun formatSnoozeRemaining(remainingMs: Long): String {
    if (remainingMs <= 0L) return "0m"
    val totalMinutes = ((remainingMs / 60_000L) + if (remainingMs % 60_000L > 0L) 1L else 0L).coerceAtLeast(1L)
    val days = totalMinutes / (24L * 60L)
    val hours = (totalMinutes % (24L * 60L)) / 60L
    val minutes = totalMinutes % 60L
    return when {
        days > 0L && hours > 0L -> "${days}d ${hours}h"
        days > 0L -> "${days}d"
        hours > 0L && minutes > 0L -> "${hours}h ${minutes}m"
        hours > 0L -> "${hours}h"
        else -> "${minutes}m"
    }
}

/**
 * Resolves which bottom snooze drop slot (`0 until slotCount`) the dragged bubble center hovers,
 * or `null` if the bubble is outside the bottom snooze band.
 */
fun resolveSnoozeSlotIndex(
    centerX: Float,
    centerY: Float,
    screenWidthPx: Int,
    screenHeightPx: Int,
    bottomSafePx: Int,
    bandHeightPx: Float,
    horizontalInsetPx: Float,
    slotCount: Int = SnoozeDuration.SLOT_COUNT,
): Int? {
    if (slotCount <= 0 || screenWidthPx <= 0 || screenHeightPx <= 0) return null
    if (!centerX.isFinite() || !centerY.isFinite()) return null
    val bandBottom = (screenHeightPx - bottomSafePx).toFloat()
    val bandTop = bandBottom - bandHeightPx
    if (centerY < bandTop || centerY > screenHeightPx.toFloat()) return null
    val usableLeft = horizontalInsetPx.coerceAtLeast(0f)
    val usableRight = (screenWidthPx - horizontalInsetPx).coerceAtLeast(usableLeft + 1f)
    if (centerX < usableLeft || centerX > usableRight) return null
    val fraction = ((centerX - usableLeft) / (usableRight - usableLeft)).coerceIn(0f, 0.9999f)
    return (fraction * slotCount).toInt().coerceIn(0, slotCount - 1)
}

/**
 * Pure, testable arbitrator ensuring at most one dictation surface owns the microphone at a time
 * and coordinating floating-bubble snooze state across services, tiles, and the Home screen.
 */
class SessionArbitrator(
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private var owner: DictationSurface? = null
    private var yieldCallback: (() -> Unit)? = null
    private var snoozeUntilMs: Long = 0L
    private var scratchpadFocused: Boolean = false

    val activeOwner: DictationSurface?
        get() = owner

    val isScratchpadFocused: Boolean
        get() = scratchpadFocused

    /**
     * Claims exclusive dictation ownership for [surface] and returns the displaced owner's yield
     * callback (if any) so callers can invoke it outside any synchronization lock.
     */
    fun claimAndTakeYield(surface: DictationSurface, onYield: () -> Unit): (() -> Unit)? {
        val previousOwner = owner
        val previousYield = yieldCallback
        owner = surface
        yieldCallback = onYield
        return if (previousOwner != null && previousOwner != surface) previousYield else null
    }

    /**
     * Claims exclusive dictation ownership for [surface], invoking the displaced owner's yield
     * callback immediately if another surface was active.
     */
    fun claim(surface: DictationSurface, onYield: () -> Unit) {
        claimAndTakeYield(surface, onYield)?.invoke()
    }

    /** Releases ownership if [surface] is still the active owner. */
    fun release(surface: DictationSurface) {
        if (owner == surface) {
            owner = null
            yieldCallback = null
        }
    }

    /** Snoozes the idle floating bubble for [durationMs] milliseconds and returns the expiry epoch. */
    fun snooze(durationMs: Long): Long {
        require(durationMs > 0L) { "snooze duration must be positive" }
        val until = clockMs() + durationMs
        snoozeUntilMs = until
        return until
    }

    /** Restores a previously persisted snooze expiry timestamp if it is still in the future. */
    fun restoreSnoozeUntil(epochMs: Long) {
        snoozeUntilMs = if (epochMs > clockMs()) epochMs else 0L
    }

    /** Returns the active snooze expiry timestamp in epoch milliseconds, or `0` if not snoozed. */
    fun snoozeUntilMs(): Long = if (isSnoozed()) snoozeUntilMs else 0L

    /** Immediately clears any active floating-bubble snooze. */
    fun clearSnooze() {
        snoozeUntilMs = 0L
    }

    /** Returns `true` while the floating bubble is actively snoozed. */
    fun isSnoozed(): Boolean {
        val until = snoozeUntilMs
        if (until <= 0L) return false
        val now = clockMs()
        if (now >= until) {
            snoozeUntilMs = 0L
            return false
        }
        return true
    }

    /** Returns remaining snooze time in milliseconds, or `0` when not snoozed. */
    fun snoozeRemainingMs(): Long {
        val until = snoozeUntilMs
        if (until <= 0L) return 0L
        val remaining = until - clockMs()
        return if (remaining > 0L) {
            remaining
        } else {
            snoozeUntilMs = 0L
            0L
        }
    }

    /** Tracks whether the in-app "Try dictation" scratchpad field is currently focused. */
    fun setScratchpadFocused(focused: Boolean) {
        scratchpadFocused = focused
    }

    /** Resets all state (intended for tests). */
    fun reset() {
        owner = null
        yieldCallback = null
        snoozeUntilMs = 0L
        scratchpadFocused = false
    }
}

/**
 * Process-wide singleton coordinating [VoiceImeService], [FloatingDictationService],
 * [FloatingBubbleTileService], and [SettingsActivity].
 */
object DictationCoordinator {
    val DEFAULT_SNOOZE_DURATION_MS: Long = SnoozeDuration.ThirtyMinutes.durationMs

    private val lock = Any()
    private val arbitrator = SessionArbitrator()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun claim(surface: DictationSurface, onYield: () -> Unit) {
        val displacedYield = synchronized(lock) {
            arbitrator.claimAndTakeYield(surface, onYield)
        }
        if (displacedYield != null) {
            runCatching { displacedYield() }
        }
        notifyListeners()
    }

    fun release(surface: DictationSurface) {
        val changed = synchronized(lock) {
            val wasOwner = arbitrator.activeOwner == surface
            arbitrator.release(surface)
            wasOwner
        }
        if (changed) notifyListeners()
    }

    fun activeSurface(): DictationSurface? = synchronized(lock) { arbitrator.activeOwner }

    fun snoozeBubble(durationMs: Long = DEFAULT_SNOOZE_DURATION_MS): Long {
        val until = synchronized(lock) { arbitrator.snooze(durationMs) }
        notifyListeners()
        return until
    }

    fun restoreBubbleSnoozeUntil(epochMs: Long) {
        val changed = synchronized(lock) {
            val prevUntil = arbitrator.snoozeUntilMs()
            arbitrator.restoreSnoozeUntil(epochMs)
            arbitrator.snoozeUntilMs() != prevUntil
        }
        if (changed) notifyListeners()
    }

    fun bubbleSnoozeUntilMs(): Long = synchronized(lock) { arbitrator.snoozeUntilMs() }

    fun clearBubbleSnooze() {
        val wasSnoozed = synchronized(lock) {
            val active = arbitrator.isSnoozed()
            arbitrator.clearSnooze()
            active
        }
        if (wasSnoozed) notifyListeners()
    }

    fun isBubbleSnoozed(): Boolean = synchronized(lock) { arbitrator.isSnoozed() }

    fun bubbleSnoozeRemainingMs(): Long = synchronized(lock) { arbitrator.snoozeRemainingMs() }

    fun setScratchpadFocused(focused: Boolean) {
        val changed = synchronized(lock) {
            if (arbitrator.isScratchpadFocused != focused) {
                arbitrator.setScratchpadFocused(focused)
                true
            } else {
                false
            }
        }
        if (changed) notifyListeners()
    }

    fun isScratchpadFocused(): Boolean = synchronized(lock) { arbitrator.isScratchpadFocused }

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyListeners() {
        for (listener in listeners) {
            runCatching { listener() }
        }
    }
}
