# Whisrs Voice for Android

Android voice dictation client that streams 16 kHz mono PCM16 audio over LAN or VPN/Tailscale to a self-hosted OpenAI-compatible Realtime transcription WebSocket server (such as `caesura` or `whisrs`).

## Two first-class surfaces

- **Auxiliary Voice IME & Editor Pad (`VoiceImeService`):** Discovered by FUTO Keyboard through `imeSubtypeMode="voice"` and `isAuxiliary="true"` (`Settings -> Voice Input`). Streams punctuated clauses inline with Pause/Resume, adaptive `EditorInfo` Enter/Send/Search/Done keys, thumb-reachable punctuation + `Keyboard · Edit · Space · Undo · Del` bottom row, and a compact FUTO-style cursor/selection editor pad (`← ↑ ↓ →`, `Select`, `All`, `Cut/Copy/Paste`, `Undo/Redo`, `Del`) that pauses capture cleanly while editing.
- **Floating Dictation Bubble (`FloatingDictationService` + Quick Settings tile):** Optional Accessibility overlay that tucks dimly against either screen edge, hides automatically on password and Whisrs Settings fields, supports tap-to-toggle hands-free recording (with Pause/Resume right on the center pill) or hold-to-talk (staying in the single-pill UI through `"Finishing…"`, slide up to lock hands-free, slide inward to cancel), shows an optional prefix-truncated live clause strip above the pill across app switches, mirrors `[Confirm | pill | Cancel]` order by docked edge, snoozes via 3 configurable & reorderable bottom drop targets (default `30m`, `1d`, `2d`, persisted across restarts) or the Quick Settings tile, reconnects-and-appends on network drops without losing buffered text, guards long discards with two-tap confirmation + Undo, and delivers directly into whichever text field is focused (or copies to clipboard).
- **History & Settings Companion (`SettingsActivity`):** Material 3 two-tab bottom navigation opening onto searchable, filterable on-device **History** (1-tap Copy, Share, Delete with Undo, configurable retention defaulting to 7 days) once initial setup completes, alongside **Settings** (collapsible Setup with FUTO toggle guide and Android 13+ Restricted Settings helper, non-destructive connection test, bubble appearance and 3-slot snooze target customization, and an inline dictation scratchpad).

Both surfaces coordinate mutual exclusion through a shared `DictationCoordinator`, read surrounding cursor text (`before` and `after`) to send `cursor_context` in `session.update`, apply bidirectional `delete_suffix` / `delete_prefix` retroactive edits when `cursor_context_aware: true`, and fall back to deterministic local seam spacing and casing otherwise.

## Build and test

Enter the Nix dev shell (or use `mise x gradle@8.14.8`) to get JDK 21, Gradle 8.14, and Android SDK 36:

```bash
nix develop --command bash -c 'gradle testDebugUnitTest --no-daemon'
nix develop --command bash -c 'gradle assembleDebug -Pwhisrs.defaultServerUrl=ws://your-host.your-tailnet.ts.net:8772/realtime --no-daemon'
```

Optional Gradle build properties:

- `-Pwhisrs.defaultServerUrl=<ws://host:port/realtime>` — baked-in default Realtime WebSocket URL (any `ws://` host is automatically added to the generated `network_security_config.xml`)
- `-Pwhisrs.defaultModel=<model-id>` — baked-in default model identifier
- `-Pwhisrs.knownModels=<m1,m2,...>` — comma-separated model chips shown in Settings
- `-Pwhisrs.cleartextDomains=<h1,h2,...>` — extra VPN hosts or domains permitted for cleartext `ws://` traffic (in addition to `ts.net` and loopback)

The debug APK writes to `app/build/outputs/apk/debug/app-debug.apk`.
