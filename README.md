# Whisrs Voice for Android

Android auxiliary voice Input Method Editor (IME) that streams 16 kHz mono PCM16 audio over Tailscale to an OpenAI-compatible Realtime transcription WebSocket server (`fluidaudio-realtime-server`).

FUTO Keyboard discovers this app through its `imeSubtypeMode="voice"` and `isAuxiliary="true"` subtype declaration (`Settings -> Voice Input`). Tapping FUTO Keyboard's microphone key opens Whisrs Voice in the keyboard slot, commits punctuated clauses as each pause finishes, provides inline punctuation, copy, paste, undo, and selection-aware delete controls, and returns to FUTO Keyboard when dictation stops.

## Build and test

Enter the Nix dev shell to get JDK 21, Gradle 8.14, Android SDK 36, and the Nix-packaged `aapt2` binary:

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
