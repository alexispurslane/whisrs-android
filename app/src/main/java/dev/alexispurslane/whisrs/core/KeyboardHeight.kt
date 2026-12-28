package dev.alexispurslane.whisrs.core

/**
 * Height the soft keyboard takes up at the bottom of the screen, or 0 while it is hidden.
 *
 * [imeInsetPx] is the space apps lay out around, or `null` where the system cannot tell. It is the
 * better answer, but floating keyboards report nothing beyond the navigation bar, so [imeTopPx] then
 * stands in: the top of the area the keyboard takes touches in, or `null` while it has no window.
 * Keyboards such as FUTO stretch that area over the whole screen while a long-press popup is open,
 * and nothing else about them changes, so [previousPx] still holds.
 */
fun keyboardHeightPx(
    imeInsetPx: Int?,
    imeTopPx: Int?,
    previousPx: Int,
    screenHeightPx: Int,
    topSafePx: Int,
    bottomSafePx: Int,
): Int = when {
    imeInsetPx != null && imeInsetPx > bottomSafePx -> imeInsetPx
    imeTopPx == null -> 0
    imeTopPx <= topSafePx -> previousPx
    else -> (screenHeightPx - imeTopPx).coerceAtLeast(0)
}
