# Product

<!-- impeccable:product-schema 1 -->

## Platform

android

## Users

Self-hosters dictating on Android phones against their own local or VPN-hosted OpenAI-compatible Realtime transcription server (such as `caesura` or `whisrs`), alongside FUTO Keyboard or any standard Android IME.

## Product Purpose

Provide fast, private, zero-loss voice dictation on Android without relying on cloud speech APIs. Success means low-latency clause streaming directly into focused text fields, seamless retroactive clause revisions and cursor-aware splicing, effortless inline text editing without bouncing back to a full keyboard, and full transcript safety across flaky mobile/VPN links and app switches.

## Positioning

A server-agnostic, self-hosted OpenAI Realtime WebSocket voice client for Android that offers two equal first-class dictation surfaces unified under one visual and verbal grammar: FUTO Keyboard's auxiliary voice IME slot (with a built-in cursor/selection editor pad) and a persistent cross-app floating dictation bubble—coordinated by a shared session arbitrator and backed by optional on-device dictation history.

## Operating Context

- Invoked on Android phones either from FUTO Keyboard's microphone key (`imeSubtypeMode="voice"`, `isAuxiliary="true"`) or via an optional Accessibility floating bubble (`FloatingDictationService`) that docks to a screen edge, supports tap-to-toggle and hold-to-talk, shows a live tail preview, snoozes via drag-to-bottom or Quick Settings tile, and keeps recording across keyboard dismissal and app switches.
- Streams 16 kHz mono PCM16 audio with transient exclusive `AudioFocus` over a local network or tailnet/VPN (`ws://` or `wss://`) directly to a user-configured Realtime WebSocket endpoint.
- Coordinates mutual exclusion between the Floating Bubble and Voice IME via a shared process `DictationCoordinator` so the two surfaces never contend for the microphone.
- Handles flaky mobile/VPN links gracefully: typed failure classification (`Offline`, `CleartextBlocked`, `ServerError`, `MicError`, `InvalidConfig`), reconnect-and-append retry preserving already-transcribed text, immediate 0 ms stop when no trailing speech remains, two-tap long-dictation cancel guard with undoable discard notice, and private local Recent Dictation History.

## Capabilities and Constraints

- **Stack:** Native Android app written in Kotlin with Jetpack Compose and Material Design 3, built with Gradle 8.14 / JDK 21 / Android SDK 36.
- **Phone-first focus:** Designed primarily for compact phone screens in portrait and landscape; tablets are secondary (Settings constrains reading width to `600 dp`).
- **Privacy:** Strictly local/VPN audio streaming to the user's configured endpoint; zero cloud telemetry, analytics, or third-party speech APIs. On-device Recent Dictation History is stored privately inside app-internal storage with configurable retention (default 7 days, or Off / 24h / 30d / Forever) and 1-tap deletion.
- **Android IME & Overlay constraints:** Voice IME honors edge-to-edge `navigationBars` and `displayCutout` insets cleanly across Android versions without double-counting or pre-API-35 dead zones; floating overlays use `WRAP_CONTENT` `WindowManager` windows with `fitInsetsTypes = 0`, shadow-safe transparent margins (`16 dp` horizontal, `16 dp` top, `22 dp` bottom), full-bounds `setSystemGestureExclusionRects`, 4-sided `systemBars | displayCutout` insets, automatic suppression on password and Settings fields, and `68 dp` above-IME clearance.
- **Wire protocol:** OpenAI-compatible Realtime WebSocket sessions supporting incremental clause commits, `cursor_context` handshakes (`cursor_context_aware: true`), and bidirectional retroactive edits (`delete_suffix` / `delete_prefix` + `replace_text`).

## Brand Commitments

- **Name:** Whisrs Voice (`whisrs-android`).
- **Native feel:** Follow Material Design 3 conventions and honor Android 12+ Dynamic Color (Material You) with a contrast-verified static slate-blue light/dark fallback scheme.

## Evidence on Hand

- Implemented Compose UI surfaces and shared engines:
  - `app/src/main/java/dev/alexispurslane/whisrs/core/DictationSession.kt` (Realtime dictation state machine with pause/resume, immediate finalized stop, early-speech commit-after-connect, clause undo/redo, and typed `FailureKind`)
  - `app/src/main/java/dev/alexispurslane/whisrs/core/FloatingBubbleSession.kt` (floating overlay state machine with reconnect-and-append retry, push-to-talk, two-tap long cancel guard, undoable discard notices, and password/snooze suppression)
  - `app/src/main/java/dev/alexispurslane/whisrs/core/DictationCoordinator.kt` & `DictationHistory.kt` (cross-surface mutual exclusion, snooze state, and bounded on-device history)
  - `app/src/main/java/dev/alexispurslane/whisrs/VoiceStripUi.kt` & `VoiceImeService.kt` (auxiliary voice IME strip + compact cursor/selection editor pad)
  - `app/src/main/java/dev/alexispurslane/whisrs/FloatingBubbleUi.kt`, `FloatingDictationService.kt`, & `FloatingBubbleTileService.kt` (edge-docked bubble, live preview chip, push-to-talk pill, snooze drop zone, and Quick Settings tile)
  - `app/src/main/java/dev/alexispurslane/whisrs/SettingsActivity.kt` (two-tab History & Settings companion with search/filters, graduated Setup, cancellable server probe, dictation/bubble preferences, customizable/reorderable 3-slot Bubble snooze targets, and scratchpad)
  - `app/src/main/java/dev/alexispurslane/whisrs/WhisrsTheme.kt` & `UiComponents.kt` (Material 3 Dynamic Color + full tonal surface fallback ramp, reactive Reduce Motion, deferred-read waveform)
- No external marketing copy, user studies, or analytics exist; do not fabricate benchmarks or testimonials.

## Product Principles

1. **Private and local-first.** Audio flows only to the server the user configured; history stays on-device under explicit retention control; status and errors stay honest and local.
2. **Zero-loss by construction.** Failed links preserve buffered text for reconnect-and-append or salvage; long dictations require two taps to discard; discarded text remains undoable and recoverable in Recent History.
3. **Native Android ergonomics first.** Respect Material 3 roles, edge-to-edge + cutout insets, adaptive Enter keys, haptic feedback, and one-handed thumb reach inside both the IME slot and floating overlay.
4. **Stay out of the way until needed.** Keep the idle floating bubble dim, edge-tucked, snoozable, and automatically hidden on password fields; show live words and crisp status while capturing without covering the destination text.

## Accessibility & Inclusion

- Follow Android Material 3 accessibility baselines: 48×48 dp minimum touch targets with adequate spacing, `Role.Button` and custom TalkBack actions (edge flip, snooze) on floating controls, `sp` typography scaling with stacked rows at `fontScale >= 1.2f`, ≥3:1 non-text and ≥4.5:1 text contrast in light and dark modes, and live reactive Reduce Motion support.
