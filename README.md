# TapNote

Android app that records conversations through a **NoiseFit Halo** smartwatch mic and transcribes them.

## How to record
1. Press **volume up or down twice** quickly (works with the phone locked and the screen off).
   Also: watch Music → Play, the alert slider, or the Quick Settings tile.
2. The watch rings: tap **Answer** on the watch.
3. Talk.
4. **Hang up** on the watch. The recording is saved and transcribed.

## Phone-mic mode (no watch needed)
Choose **Phone mic** on the Home screen (or in Settings → Microphone):
- **Volume ×2** starts, **volume ×2** stops, with the phone locked and the screen off.
  Only two presses of the same key count; single presses still change the volume.
- One long buzz means recording started; two short buzzes mean it stopped.
- If you forget to stop, it ends by itself after 5 minutes without speech (Settings).
- Phone mic type: Voice, Camcorder (all mics) or Unprocessed. Diagnostics has a test for each.

## Why a call?
The Halo only switches its microphone on for a call answered on the watch itself.
TapNote rings the watch with a self-managed call (Android Telecom) and records the
call audio (Bluetooth HFP, 16 kHz). If the watch isn't answered within 25 s, it records
on the phone mic instead.

## Transcription
Whisper via Groq (`whisper-large-v3-turbo`) or OpenAI, or Meta Muse via OpenRouter.
Add a key in Settings; keys are stored encrypted with the Android Keystore and never logged.

## Clean transcripts
Whisper invents text (often in another language) when it hears silence. TapNote stops that by:
- **Setting your language** (Settings → Language you speak: English, Hinglish, Hindi or Auto).
- **Checking for speech first:** parts with no speech aren't sent, and silences longer than 3 s are
  shortened to 1 s. Short pauses are left alone, so quiet speech isn't cut out.
- **Dropping made-up lines:** subtitle phrases ("Thanks for watching"), looping text, and filler
  such as "Thank you." when the part had only a moment of sound.

## Summary and to-dos
After each transcript, TapNote writes a short title, key points and a to-do list using the same
API key (Groq: `openai/gpt-oss-120b`, with fallbacks if a model is retired). The list shows the title
and the number of to-dos, and the notification shows the first point. Recordings under 12 words
are left as they are. Turn it off in Settings → Summary and to-dos.

## Build
Requires JDK 17 and the Android SDK (compileSdk 35, minSdk 31).

```
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
