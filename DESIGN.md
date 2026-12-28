---
name: Whisrs Voice for Android
description: Native Material 3 auxiliary voice IME and floating dictation overlay for self-hosted Realtime speech servers
colors:
  primary: "#72BAFF"
  on-primary: "#002447"
  primary-container: "#173D63"
  on-primary-container: "#D8EBFF"
  secondary: "#A3BBD4"
  on-secondary: "#132638"
  secondary-container: "#25374B"
  on-secondary-container: "#DCE7F3"
  background: "#101318"
  surface: "#13171D"
  surface-variant: "#1E2530"
  surface-container-lowest: "#0B0E12"
  surface-container-low: "#161B23"
  surface-container: "#1B212B"
  surface-container-high: "#222936"
  surface-container-highest: "#2B3444"
  on-surface: "#E7ECF2"
  on-surface-variant: "#AEBAC9"
  outline: "#5F6D82"
  outline-variant: "#354052"
  error: "#F58282"
  on-error: "#470808"
  error-container: "#541F1F"
  on-error-container: "#FFDAD9"
  light-primary: "#1565C0"
  light-on-primary: "#FFFFFF"
  light-primary-container: "#D7E8FF"
  light-on-primary-container: "#001E42"
  light-secondary: "#4B6078"
  light-on-secondary: "#FFFFFF"
  light-secondary-container: "#DCE6F2"
  light-on-secondary-container: "#142536"
  light-background: "#F6F8FB"
  light-surface: "#F3F6FA"
  light-surface-variant: "#E3E9F1"
  light-surface-container-lowest: "#FFFFFF"
  light-surface-container-low: "#EEF2F7"
  light-surface-container: "#E7ECF3"
  light-surface-container-high: "#DFE6EF"
  light-surface-container-highest: "#D6DFEB"
  light-on-surface: "#151A21"
  light-on-surface-variant: "#445063"
  light-outline: "#697689"
  light-outline-variant: "#C4CFD9"
  light-error: "#C62828"
  light-on-error: "#FFFFFF"
  light-error-container: "#FFDAD6"
  light-on-error-container: "#410002"
typography:
  title-medium:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "16px"
    fontWeight: 500
    lineHeight: 1.5
    letterSpacing: "0.009em"
  body-large:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "16px"
    fontWeight: 400
    lineHeight: 1.5
  body-medium:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 400
    lineHeight: 1.43
  body-small:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "12px"
    fontWeight: 400
    lineHeight: 1.33
  label-large:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "14px"
    fontWeight: 500
    lineHeight: 1.43
  label-medium:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "12px"
    fontWeight: 500
    lineHeight: 1.33
  label-small:
    fontFamily: "Roboto, system-ui, sans-serif"
    fontSize: "11px"
    fontWeight: 500
    lineHeight: 1.45
  mono-input:
    fontFamily: "Roboto Mono, ui-monospace, monospace"
    fontSize: "14px"
    fontWeight: 400
    lineHeight: 1.43
rounded:
  key: "10px"
  card: "16px"
  bubble: "16px"
  pill: "999px"
spacing:
  xs: "4px"
  sm: "6px"
  md: "8px"
  lg: "12px"
  xl: "16px"
  2xl: "24px"
components:
  idle-bubble:
    backgroundColor: "{colors.primary-container}"
    textColor: "{colors.on-primary-container}"
    rounded: "{rounded.bubble}"
    size: "48px"
  status-pill:
    backgroundColor: "{colors.surface-container-high}"
    textColor: "{colors.on-surface}"
    typography: "{typography.label-medium}"
    rounded: "{rounded.pill}"
    height: "48px"
    padding: "0 14px"
  live-preview-chip:
    backgroundColor: "{colors.surface-container-high}"
    textColor: "{colors.on-surface}"
    typography: "{typography.body-small}"
    rounded: "14px"
    padding: "6px 12px"
  confirm-action:
    backgroundColor: "{colors.primary}"
    textColor: "{colors.on-primary}"
    rounded: "{rounded.pill}"
    size: "48px"
  cancel-action:
    backgroundColor: "{colors.surface-container-high}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.pill}"
    size: "48px"
  editor-arrow-key:
    backgroundColor: "{colors.primary-container}"
    textColor: "{colors.on-primary-container}"
    rounded: "{rounded.key}"
  ime-action-key:
    backgroundColor: "{colors.surface-container-high}"
    textColor: "{colors.on-surface}"
    typography: "{typography.label-small}"
    rounded: "{rounded.key}"
  settings-card:
    backgroundColor: "{colors.surface-container-low}"
    textColor: "{colors.on-surface}"
    rounded: "{rounded.card}"
    padding: "16px"
  notice-pill:
    backgroundColor: "{colors.secondary-container}"
    textColor: "{colors.on-secondary-container}"
    typography: "{typography.label-large}"
    rounded: "{rounded.pill}"
    height: "48px"
    padding: "6px 16px"
---

# Design System: Whisrs Voice for Android

## Overview

**Creative North Star: "The Quiet Instrument"**

Whisrs Voice is an Operate-mode native Android utility built to feel like a calm, precision extension of the OS rather than competing app chrome. On Android 12+, it adopts the user's wallpaper via Material You Dynamic Color; on older releases, it falls back to a cool, low-glare slate-blue palette tuned for ≥3:1 non-text contrast and ≥4.5:1 text contrast across dark and light themes.

Inside the Voice IME strip, Editor pad, and Settings Home command center, surfaces stay flat and scannable using Material 3's `surfaceContainerLowest..Highest` tonal hierarchy and 1 dp hairlines. Ambient elevation appears only where the interface physically floats above other apps—the docked Accessibility bubble, active recording pill, optional live tail preview chip, snooze drop zone, and undoable notice—using restrained shadows and damped spring motion that stay clear of focused text fields and edge gestures.

**Key Characteristics:**
- Native Material Design 3 color roles (`surfaceContainer*`, `primary`, `secondary`, `error`) and system Roboto type scale, honoring Android 12+ Dynamic Color
- Unified `ic_mic` brand mark and calm, server-agnostic status grammar shared across the Floating Bubble, Voice IME, and Settings Home
- Flat tonal containers inside IME and Settings; ambient elevation reserved strictly for floating overlays
- Zero-loss dictation safeguards: immediate stop when no trailing speech remains, pause/resume across Editor mode, reconnect-and-append retry on drops, two-tap long-dictation cancel guard, undoable discard notices, and local Recent Dictation History
- Thumb-friendly phone ergonomics with haptic ticks, adaptive `EditorInfo` Enter keys, edge-to-edge system + cutout inset safety, and live reactive Reduce Motion support

## Colors

Dynamic Color (`dynamicDarkColorScheme` / `dynamicLightColorScheme`) is authoritative on Android 12+; the cool slate-blue static palettes in `WhisrsTheme.kt` define the complete Material 3 surface container ramp (`surfaceContainerLowest` through `surfaceContainerHighest`) and contrast-verified `outline` and `secondaryContainer` tokens.

### Primary
- **Ice Sky Blue / Cobalt Signal** (`primary`): Active listening waveform bars, confirm checkmark button, primary Save/Stop actions, completed setup checkmarks, and active select-mode indicators.
- **Deep Harbor / Pale Ice** (`primary-container` / `on-primary-container`): Compact floating idle bubble, editor-pad directional arrow keys, and Editor-mode quick Dictate pill.

### Secondary
- **Muted Steel / Slate Steel** (`secondary` / `secondary-container` / `on-secondary-container`): Connecting wait indicator and connecting waveform bars, neutral badges, non-primary toolbar toggles, and confirmation notice pills (`Copied to clipboard`, `Discarded`).

### Neutral
- **Deep Slate Ink / Cool Alabaster** (`background`, `surface`, `surface-container-lowest..highest`, `surface-variant`): Layered tonal surfaces for Settings section cards (`surfaceContainerLow`), floating status pills and IME utility keys (`surfaceContainerHigh`), and recessed previews (`surfaceContainer`).
- **Crisp Fog / Ink Graphite** (`on-surface`, `on-surface-variant`): Primary labels, key glyphs, secondary hints, and subtle status chrome.
- **Slate Hairline** (`outline`, `outline-variant`): High-contrast borders on floating overlays (`outline`), idle waveform bars (`outline`), IME top divider, and subtle card boundaries (`outlineVariant`).

### Semantic Error
- **Soft Coral / Crimson** (`error`, `error-container`, `on-error-container`): Offline, cleartext-blocked, mic-unavailable, or server-error banners, destructive two-tap cancel confirmation, error notice pills, and failed-session retry surfaces.

### Named Rules
**The Role-Only Rule.** Never hardcode raw hex values in composables; always reference `MaterialTheme.colorScheme.*` roles so Dynamic Color and light/dark themes adapt automatically.

**The State-by-Role Rule.** Reserve `primary` for active capture or confirm, `secondary` for connecting/paused/neutral status, and `error` strictly for failures or destructive cancel confirmation.

## Typography

**Display Font:** Roboto (Android system sans-serif)
**Body Font:** Roboto (Android system sans-serif)
**Label/Mono Font:** Roboto Mono (`FontFamily.Monospace`, used for Realtime WebSocket URLs and model IDs)

**Character:** Unadorned native Android legibility using Material 3's standard type roles in `sp` so every label, status pill, and hint scales faithfully with the user's system font-size setting (including stacked `SetupRow` layouts at `fontScale >= 1.2f`).

### Hierarchy
- **Title Medium** (500, 16 sp, 1.5 lh): Settings card headers (`Setup`, `Server`, `Dictation`, `Bubble snooze targets`, `Try dictation`) and permission headings.
- **Body Large** (400, 16 sp, 1.5 lh): Setup checklist item titles and empty-state copy.
- **Body Medium** (400, 14 sp, 1.43 lh): Permission explanations, monospace WebSocket URL input, and history transcript cards.
- **Body Small** (400, 12 sp, 1.33 lh): Setup subtitles, floating live clause preview strip, inline validation/cleartext warnings, and probe feedback.
- **Label Large** (500, 14 sp, 1.43 lh): IME status header text, Settings field labels, and notice pill messages.
- **Label Medium** (500, 12 sp, 1.33 lh): Floating pill status text (`Resume`, `Finishing…`, `Tap cancel again`, `Server offline · tap to retry`), push-to-talk release hints, and Editor-mode Voice pill.
- **Label Small** (500, 11 sp, 1.45 lh): History metadata, push-to-talk chip labels, and compact IME action labels.

### Named Rules
**The System Scale Rule.** Map every text node to `MaterialTheme.typography.*` in `sp`; never hardcode fixed `dp` font sizes.

## Layout

Phone-first compact layouts built for one-handed thumb operation and large-font resilience:
- **Home & Settings Companion (`SettingsActivity`):** Edge-to-edge `Scaffold` with pinned `TopAppBar`, native Material 3 bottom `NavigationBar` (`History` default once setup completes; `Settings` default during first-run onboarding or when opened from the Voice IME gear), `.imePadding()` on `SnackbarHost`, `safeDrawing` horizontal insets, and `widthIn(max = 600.dp)` centered column. **History** surfaces search, status filters, Copy/Share/Delete+Undo cards, and active snooze wake banners; **Settings** organizes collapsible Setup, `Server`, `Dictation`, customizable/reorderable 3-slot `Bubble snooze targets`, and `Try dictation`.
- **Voice IME & Editor Pad:** Full-width anchored panel separated from the host app by a top 1 dp `outlineVariant` divider, honoring `displayCutout` and `navigationBars` horizontal insets with single-counted bottom clearance (`max(navigationBars, systemBars, displayCutout, API-35 floor) + 8 dp`). Voice mode stacks status header + centered primary mic/waveform/pause control + 48 dp punctuation & adaptive Enter row (moving the adaptive Enter key into the bottom row in landscape) + thumb-reachable bottom row (`Keyboard · Edit · Space · Undo · Del`). Editor mode pauses the mic cleanly and presents a compact 4-column cursor/selection pad (`156 dp` portrait so stacked `Cut/Copy/Paste` tiles stay `48 dp` tall; `104 dp` landscape placing `Cut/Copy` over `Paste` beside the arrow grid so every key stays ≥49 dp tall).
- **Floating Overlay:** `WRAP_CONTENT` Accessibility window with `fitInsetsTypes = 0`, `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS`, physical `LayoutDirection.Ltr`, and full shadow-safe transparent margins (`16 dp` horizontal, `16 dp` top, `22 dp` bottom) applied *inside* the outer `graphicsLayer` so resting opacity (`alpha < 1f`) composites the entire shadow cleanly without clipping corners. Position is always measured from the docked side edge and the bottom of the screen (`OverlayPosition`, applied as physical `Gravity.BOTTOM | LEFT/RIGHT`), so every size change grows away from, and collapses into, that corner without a corrective move. System window-move animations are off; `OverlayMotion` decides every position and always keeps it on screen, and `OverlayWindow` is the only thing that moves the window. Matches `Connecting` and `Listening` center pill widths (`128 dp`), stays `68 dp` above the soft keyboard (`ABOVE_IME_GAP_DP = 68`) using the keyboard's inset rather than its touchable window bounds, which key popups stretch, respects 4-sided `systemBars | displayCutout` insets, excludes the full overlay rect from system Back gestures, builds the snooze drop zone invisibly while the bubble rests so a drag only has to reveal it, and persists docked edge + separate portrait/landscape Y fractions.

## Elevation & Depth

Hybrid depth model: completely flat tonal layering inside anchored screens (Voice IME, Editor pad, and Settings Home), paired with restrained ambient shadows exclusively on floating overlays that hover above third-party apps.

### Shadow Vocabulary
- **Overlay Rest** (`shadowElevation = 4.dp`, `tonalElevation = 2.dp`, 1 dp `outline` border at 55% alpha): Resting floating idle bubble, active recording pill, live tail preview chip, cancel/confirm buttons, and notice pill.
- **Overlay Collapse** (`220 ms`, `FastOutSlowInEasing`): Going idle, the outgoing pill or notice shrinks into the center of the bubble, which is already drawn at full size in the docked corner. The window keeps the outgoing size until the shrink ends and is then resized once. Instant under Reduce Motion.
- **Overlay Drag** (`shadowElevation = 10.dp`, `scale = 1.06×` on idle bubble / `1.02×` on wide recording bar from `TransformOrigin.Center`): Active finger drag feedback while repositioning the overlay across the screen or guiding it onto the bottom snooze targets.

### Named Rules
**The Flat-When-Anchored Rule.** Anchored IME strips and Settings cards use tonal containers (`surfaceContainerLow..Highest`) and 1 dp `outlineVariant` dividers—never drop shadows.

**The Unclipped Canvas Rule.** Every lifted `WindowManager` overlay must keep `clip = false`, `clipChildren = false`, and enough transparent padding to contain both its `10 dp` shadow spread and drag scale.

## Shapes

Distinct silhouette hierarchy separating anchored keys and cards from floating controls:
- **Soft Key (`10 dp` / `12 dp` radius):** IME punctuation keys, action row keys, clipboard tiles (`10 dp`), and editor-pad directional arrows (`12 dp`).
- **Live Clause Chip (`14 dp` radius):** Prefix-ellipsized floating live clause preview chip above the active recording bar.
- **Tonal Card & Compact Squircle (`16 dp` radius; `14 dp` in Compact bubble size):** Settings section cards and the floating idle dictation bubble—recognizably tappable without mimicking a generic circular chat head.
- **Full Pill / Circle (`999 dp` / `CircleShape`):** Active floating status pill, snooze drop zone, notice pill, cancel/confirm floating buttons, and Editor quick-dictate chip.

## Components

Every interactive component delivers crisp touch feedback (`HapticFeedbackType.TextHandleMove` or `LongPress`) and pairs iconography with `Role.Button` and `semantics { contentDescription = ... }`.

### Floating Idle Bubble
Tactile, unobtrusive entry point docked to the left or right screen edge.
- **Shape & Size:** Squircle with 3 discrete `BubbleSize` stops: `Compact` (`42 dp` visual squircle inside a `48 dp` minimum touch box), `Default` (`48 dp`), and `Large` (`56 dp`).
- **Colors & Resting Dim:** `primaryContainer` fill, `onPrimaryContainer` unified `ic_mic` glyph, `1 dp` `outline` border, configurable resting opacity (`0.35..1.0`, default `0.72`) that snaps to `1.0` on drag or active capture.
- **Gestures & Suppression:** Tap to toggle hands-free recording, hold (`350 ms` inside the interactive surface bounds) for push-to-talk (release to send — keeping the single-pill `"Finishing…"` UI through finalization without flashing the hands-free bar; slide up toward the vector-arrow Lock chip + release to lock hands-free; slide inward toward the vector-arrow Cancel chip + release to discard), drag to reposition (tracks the finger 1:1 from the first pixel, with touch slop only deciding whether letting go counts as a tap or a drag; flicks snap to left/right edge with `stiffness = 380f`, `dampingRatio = 0.80f`), or slow-drag onto any of the 3 configurable bottom snooze targets (default `30m`, `1d`, `2d`, persisted across restarts and controllable from the Quick Settings tile or Snooze banner). Automatically suppresses on password fields, Whisrs's own Settings fields, and whenever the Voice IME is active.

### Floating Active Recording Pill & Live Preview Chip
Three-part horizontal bar (`8 dp` spacing) that mirrors action order by docked edge (`[Confirm | pill | Cancel]` on `LEFT`, `[Cancel | pill | Confirm]` on `RIGHT`) so confirm stays nearest the thumb edge. Dragging the pill leaves it where it is dropped and makes that spot the bubble's new home: on finishing, it collapses into whichever edge is nearest, and only then does the button order mirror. When space is short the center pill gives way first (its message wraps to two lines), so both buttons always keep their full `48 dp`:
- **Live Clause Preview Chip:** Optional single-line chip above the pill (`maxLines = 1`, `softWrap = false`, native `TextOverflow.StartEllipsis`) that truncates only the leading prefix so the newest spoken tail words never truncate, without word-count clutter.
- **Center Pill:** Minimum `128 dp` width; shows a pause icon alongside the deferred-read 9-bar audio waveform (tap anywhere on the pill to pause, shifting calmly to `secondaryContainer` `[mic icon | Resume]` while preserving the buffered transcript and allowing immediate confirm), reactive Reduce-Motion `StateWaitIndicator`, `Finishing…`, push-to-talk release hints, or typed failure recovery (`Server offline · save or retry`, `ws:// blocked · tap to retry`, `Mic unavailable`).
- **Confirm & Cancel:** Matching `48×48 dp` `Surface` elevation; Confirm uses `primary`/`onPrimary`; Cancel guards ≥15-word dictations with a two-tap confirmation (`Tap cancel again`) and always surfaces an undoable `"Discarded"` notice while saving to local history.

### Notice Pill
Auto-dismissing confirmation, undo, or error banner rendered inline in the overlay slot (`heightIn(min = 48.dp)`, `999 dp` radius, `ic_check` or `ic_warning`, optional inline `Undo` text button, `secondaryContainer` or `errorContainer`).

### Voice IME Strip & Trimmed Cursor Editor Pad
Anchored bottom sheet inside the keyboard window:
- **Voice mode:** Plain-language status header + symmetric equal-weight centered Stop/Retry/Waveform/Pause control + 48 dp punctuation row (5 keys + `EditorInfo`-adaptive Enter/Send/Search/Done; adaptive Enter moves into the bottom row in landscape) + thumb-reachable bottom row (`Keyboard · Edit · Space · Undo · Del`).
- **Editor mode:** Pauses active dictation cleanly while open and resumes when switching back. `156 dp` portrait / `104 dp` landscape pad (directional arrows, `Cut/Copy/Paste`, `Select`, `All`, `Undo`, `Redo`, `Del`) using `RepeatingActionSurface` with clipped `ripple()`, keyboard focusability, pointer-bounds drag-out cancel, and accelerated hold-to-repeat.

### History & Settings Companion
Two-tab Material 3 `NavigationBar` companion (`History` default once setup completes; `Settings` tab during onboarding or when launched from the Voice IME gear). **History** provides search, status filter chips, expandable transcript cards with live relative timestamps, 1-tap Copy/Share/Delete+Undo, and active snooze wake banners. **Settings** houses collapsible graduated Setup (including permanent-denial `"App info"` shortcut, Android 13+ sideloaded Restricted Settings helper, FUTO `"Mark done"` toggle, and optional Bubble & notification controls), tonal `Server` card (cancellable `Test connection` with `"Save & apply"`, dirty-state `Save`/`Discard`, cleartext `ws://` & emulator-URL warnings), auto-saving `Dictation` controls (IME auto-stop, `BubbleSize` selector, opacity slider, live preview toggle, history retention), customizable/reorderable 3-slot `Bubble snooze targets`, and `Try dictation` scratchpad.

## Do's and Don'ts

### Do:
- **Do** keep every tappable control at a **48×48 dp minimum touch target** (expanding hit slop or sizing controls to `48.dp`, with at least `8 dp` separation where space allows).
- **Do** observe Android's system animation scale reactively (`rememberReduceMotion()`) and disable continuous motion (waveform pulse, waiting dot bounce, spring bounce) when Remove Animations is enabled.
- **Do** defer high-frequency audio meter reads (`levelProvider: () -> Float`) inside `Canvas` draw scopes so 20 Hz mic updates never recompose parent surfaces.
- **Do** use `MaterialTheme.colorScheme` roles and `MaterialTheme.typography` `sp` styles exclusively so Dynamic Color, Dark Theme, and ≥1.3× system font scaling work without clipping.
- **Do** keep error copy typed (`FailureKind`) and server-agnostic, and never discard spoken text on network drop, retry, or accidental cancel.
- **Do** preserve `clip = false`, `clipChildren = false`, and sufficient transparent padding around lifted `WindowManager` overlays so drag shadows never slice off.

### Don't:
- **Don't** ship `40 dp` or `44 dp` touch targets on icon buttons or floating pill actions without a 48 dp minimum hit target.
- **Don't** wrap lifted `WindowManager` overlay states in `AnimatedContent` fade/scale morphs or animate `WRAP_CONTENT` window dimensions frame-by-frame—offscreen alpha layers clip elevation shadows into sharp squares. Swap overlay states directly, or animate scale only, inside a window that keeps its size (see **Overlay Collapse**).
- **Don't** subscribe an AccessibilityService globally to `typeWindowContentChanged`—keep event types scoped to window state, focus, selection, and text changes.
- **Don't** add drop shadows to anchored IME keys or Settings cards.
- **Don't** introduce iOS-style controls, third-party cloud marketing copy, or nested tab hierarchies beyond the two-tab Material 3 `NavigationBar` (`History` and `Settings`).
