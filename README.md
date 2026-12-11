# TapNote

Android app that records conversations through a **NoiseFit Halo** smartwatch mic and transcribes them.

## How to record
1. Press **volume up or down twice** quickly (works with the phone locked and the screen off).
   Also: watch Music → Play, the alert slider, or the Quick Settings tile.
2. The watch rings: tap **Answer** on the watch.
3. Talk.
4. **Hang up** on the watch. The recording is saved and transcribed.

## Why a call?
The Halo only switches its microphone on for a call answered on the watch itself.
TapNote rings the watch with a self-managed call (Android Telecom) and records the
call audio (Bluetooth HFP, 16 kHz). If the watch isn't answered within 25 s, it records
on the phone mic instead.

## Transcription
Whisper via Groq (`whisper-large-v3-turbo`) or OpenAI, or Meta Muse via OpenRouter.
Add a key in Settings; keys are stored encrypted with the Android Keystore and never logged.

## Build
Requires JDK 17 and the Android SDK (compileSdk 35, minSdk 31).

```
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
