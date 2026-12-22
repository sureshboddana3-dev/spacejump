# Changes to SpaceJump in this fork (private build)

This repository is a fork of [ManiraM-1/spacejump](https://github.com/ManiraM-1/spacejump),
taken from the `build-66` tag (commit `70277323`). It stays under the Apache License 2.0; the
original `LICENSE` file is unchanged.

## What this fork changes, and why

The point of the fork is one promise: **no picture or recording ever leaves the phone.** The app
still drives the phone through the accessibility service, so opening a photo, picking a video or
filling a form works by tapping and typing the elements the screen exposes, which is text.

1. **The screenshot path is gone.** `android:canTakeScreenshot="false"` in the accessibility
   service config; the screenshot capture, the JPEG encode and the 16x16 "look" thumbnail are
   deleted from `phone/AccessibilityPhone.kt`; `Screen` has no image field; `PhoneControl` has no
   screenshot method; `agent/Pilot.kt` no longer decides when to look; `Move.Look` and the
   `{"do":"look"}` command are gone from `model/Move.kt`, `model/MoveCodec.kt` and the prompt in
   `model/Brief.kt`.
2. **No recording is uploaded.** `stt/core/GeminiEar.kt` (Gemini hearing a WAV of the command) is
   deleted, along with its call sites in `stt/ModelListener.kt` and `service/SpaceJumpService.kt`.
   Speech is heard only on the phone: the bundled Moonshine / IndicConformer models, with the
   phone's own `SpeechRecognizer` as the fallback.
3. **One brain, one host.** `model/Planner.kt` has a single provider, Google AI Studio, with
   `gemini-3.5-flash-lite`; the OpenRouter endpoint, its `HTTP-Referer`/`X-Title` headers and the
   backup/race wiring are removed. `model/Brains.kt` returns that one brain. A missing key is
   reported in plain words before the session starts.
4. **Every safety mechanism is kept**: `agent/Guard.kt`, the consent cards (`agent/Consent.kt`),
   the never-type-passwords handback, the block on tapping its own settings or the accessibility
   entry, the 20-round / 30-move / 4-stuck caps, the Keystore-encrypted key
   (`data/Settings.kt`), and `allowBackup="false"`.
5. **A network chokepoint.** Every HTTP client is built in the new `model/Net.kt`, and every
   request passes `HostGuard`, which refuses any host other than
   `generativelanguage.googleapis.com` and `huggingface.co`, and refuses any request body that
   carries an image part. `stt/ModelStore.kt` downloads its models through the same guard.
6. **Tests that are the proof**: `app/src/test/java/com/spacejump/app/NoImageTest.kt` fails if a
   request body ever contains an image part; `HostGuardTest.kt` fails if any other host is allowed
   or if an image body gets through.
7. **Build**: `.github/workflows/build-apk.yml` builds `assembleDebug` (no signing secrets), keeps
   the APK as an artifact and publishes it as a release asset. `app/build.gradle.kts` gives the
   app its own id, `com.jarvis.private`, and the name "Jarvis", so it installs beside the original.
8. The payment-app exclusion default is untouched, and no work app is added to the exclusion list.
9. **Icon** (2026-12-22): the launcher icon is the peacock-feather artwork with the JARVIS wordmark
   underneath, the version the user approved. The adaptive foreground
   (`mipmap-*/ic_launcher_foreground.png`, 108dp) holds the artwork at 58% of the canvas, which
   keeps the feather tips and the letters inside the 66dp safe zone (brightest content at radius
   0.31 of the canvas, the mask reaches 0.33), on a transparent canvas with a soft edge; the background
   (`drawable/ic_launcher_background.xml`) is the solid colour #0A0F16 sampled from the artwork;
   the monochrome layer (`mipmap-*/ic_launcher_monochrome.png`) is a white silhouette of the same
   art for themed icons. Legacy `ic_launcher.png` and `ic_launcher_round.png` are generated at
   mdpi 48 through xxxhdpi 192 from the same file, `drawable-nodpi/logo.png` (the logo on the main
   screen) is regenerated from it, and `docs/jarvis-icon-512.png` is the 512 store icon. Nothing
   in the app's behaviour changed with the icon.
10. **Renamed to Jarvis**: the app label, the accessibility service label, the accessibility
   description and the on-screen text say Jarvis; the id is `com.jarvis.private`. The Kotlin
   package stays `com.spacejump.app` and the class `SpaceJumpService` keeps its name, so the fork
   stays diffable against upstream. `agent/Guard.kt` now refuses its own accessibility entry by
   the name "Jarvis" and still by "spacejump".

## Files changed

Deleted: `app/src/main/java/com/spacejump/app/stt/core/GeminiEar.kt`

Added: `app/src/main/java/com/spacejump/app/model/Net.kt`,
`app/src/test/java/com/spacejump/app/NoImageTest.kt`,
`app/src/test/java/com/spacejump/app/HostGuardTest.kt`, `MODIFICATIONS.md`

Changed: `app/build.gradle.kts`, `.github/workflows/build-apk.yml`,
`app/src/main/AndroidManifest.xml` (no change needed; `allowBackup="false"` kept),
`app/src/main/res/xml/accessibility_service_config.xml`, `app/src/main/res/values/strings.xml`,
`app/src/main/java/com/spacejump/app/model/Screen.kt`,
`app/src/main/java/com/spacejump/app/model/Planner.kt`,
`app/src/main/java/com/spacejump/app/model/Brains.kt`,
`app/src/main/java/com/spacejump/app/model/Move.kt`,
`app/src/main/java/com/spacejump/app/model/MoveCodec.kt`,
`app/src/main/java/com/spacejump/app/model/Brief.kt`,
`app/src/main/java/com/spacejump/app/model/AppNotes.kt`,
`app/src/main/java/com/spacejump/app/phone/PhoneControl.kt`,
`app/src/main/java/com/spacejump/app/phone/AccessibilityPhone.kt`,
`app/src/main/java/com/spacejump/app/agent/Pilot.kt`,
`app/src/main/java/com/spacejump/app/stt/ModelListener.kt`,
`app/src/main/java/com/spacejump/app/stt/ModelStore.kt`,
`app/src/main/java/com/spacejump/app/stt/SttTestActivity.kt`,
`app/src/main/java/com/spacejump/app/service/SpaceJumpService.kt`,
`app/src/main/java/com/spacejump/app/data/Settings.kt`,
`app/src/main/java/com/spacejump/app/ui/SettingsActivity.kt`,
`app/src/main/java/com/spacejump/app/ui/Setup.kt`,
`app/src/main/java/com/spacejump/app/ui/Names.kt`,
`app/src/main/java/com/spacejump/app/ui/MainActivity.kt`,
and the unit tests that follow these changes (`FreeBrainTest.kt`, `KeyTest.kt`, `ReplayTest.kt`,
`Test14ReplayTest.kt`, and the `capture(includeImage)` fakes in the remaining tests).
