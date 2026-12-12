package com.tapnote.settings

import android.content.Context
import com.tapnote.data.MicSource

enum class Provider { MUSE, WHISPER }
enum class WatchRate { AUTO, HZ16000, HZ8000 }
/** Android audio source used for the phone mic: speech-tuned, multi-mic camcorder, or unprocessed. */
enum class PhoneMic { VOICE, CAMCORDER, RAW }
/**
 * Language Whisper should expect. Fixing it stops made-up foreign text on silence.
 * Hinglish is sent as English with a Roman-script Hinglish prompt, so it stays in Roman letters.
 */
enum class TranscriptLanguage(val code: String?, val prompt: String?) {
    ENGLISH("en", null),
    HINGLISH("en", "Haan yaar, kal meeting hai na? Okay, main 5 baje call karunga. Theek hai, bye."),
    HINDI("hi", null),
    AUTO(null, null),
}
/** Strength of the start/stop buzz. */
enum class Vibration { LIGHT, STRONG, OFF }

/** Plain (non-secret) preferences. API keys live in [SecretStore]. */
class Settings(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var onboarded: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit().putBoolean("onboarded", v).apply()

    var provider: Provider
        get() = enumOr(p.getString("provider", null), Provider.MUSE)
        set(v) = p.edit().putString("provider", v.name).apply()

    var defaultSource: MicSource
        get() = enumOr(p.getString("defaultSource", null), MicSource.WATCH)
        set(v) = p.edit().putString("defaultSource", v.name).apply()

    var language: TranscriptLanguage
        get() = enumOr(p.getString("language", null), TranscriptLanguage.ENGLISH)
        set(v) = p.edit().putString("language", v.name).apply()

    /** After each transcript, write a title, summary and to-dos with the same API key. */
    var summaryEnabled: Boolean
        get() = p.getBoolean("summaryEnabled", true)
        set(v) = p.edit().putBoolean("summaryEnabled", v).apply()

    var vibration: Vibration
        get() = enumOr(p.getString("vibration", null), Vibration.LIGHT)
        set(v) = p.edit().putString("vibration", v.name).apply()

    var phoneMic: PhoneMic
        get() = enumOr(p.getString("phoneMic", null), PhoneMic.VOICE)
        set(v) = p.edit().putString("phoneMic", v.name).apply()

    /** Phone-mic recordings end by themselves after this long without speech; 0 = never. */
    var autoStopSilenceMin: Int
        get() = p.getInt("autoStopSilenceMin", 5)
        set(v) = p.edit().putInt("autoStopSilenceMin", v).apply()

    var watchRate: WatchRate
        get() = enumOr(p.getString("watchRate", null), WatchRate.AUTO)
        set(v) = p.edit().putString("watchRate", v.name).apply()

    /** false = VOICE_COMMUNICATION (default per PRD), true = VOICE_RECOGNITION. */
    var watchUseVoiceRecognition: Boolean
        get() = p.getBoolean("watchUseVoiceRecognition", false)
        set(v) = p.edit().putBoolean("watchUseVoiceRecognition", v).apply()

    /** Experimental: place a self-managed call so the watch opens its mic. */
    var watchCallMode: Boolean
        get() = p.getBoolean("watchCallMode", true)
        set(v) = p.edit().putBoolean("watchCallMode", v).apply()

    /** TapNote answers its own call once the watch is ringing, so no Answer tap is needed. */
    var watchAutoAnswer: Boolean
        get() = p.getBoolean("watchAutoAnswer", false)
        set(v) = p.edit().putBoolean("watchAutoAnswer", v).apply()

    var voiceTriggerEnabled: Boolean
        get() = p.getBoolean("voiceTrigger", true)
        set(v) = p.edit().putBoolean("voiceTrigger", v).apply()

    /** Pressing a volume button twice quickly starts or stops a recording, even with the screen off. */
    var volumeTriggerEnabled: Boolean
        get() = p.getBoolean("volumeTrigger", true)
        set(v) = p.edit().putBoolean("volumeTrigger", v).apply()

    /** Flicking the OnePlus alert slider starts or stops a recording. */
    var sliderTriggerEnabled: Boolean
        get() = p.getBoolean("sliderTrigger", true)
        set(v) = p.edit().putBoolean("sliderTrigger", v).apply()

    var mediaTriggerEnabled: Boolean
        get() = p.getBoolean("mediaTrigger", true)
        set(v) = p.edit().putBoolean("mediaTrigger", v).apply()

    /** Stop a watch-mic recording when the watch closes its call audio (its own "stop" press). */
    var stopOnWatchAudioEnd: Boolean
        get() = p.getBoolean("stopOnScoEnd", true)
        set(v) = p.edit().putBoolean("stopOnScoEnd", v).apply()

    /** Keep the background service running so watch presses reach the app while locked. */
    var keepArmed: Boolean
        get() = p.getBoolean("keepArmed", true)
        set(v) = p.edit().putBoolean("keepArmed", v).apply()

    var museBaseUrl: String
        get() = p.getString("museBaseUrl", null) ?: "https://openrouter.ai/api"
        set(v) = p.edit().putString("museBaseUrl", v.trim()).apply()

    var museModel: String
        get() = p.getString("museModel", null) ?: "meta/muse-voice-transcribe-1.0"
        set(v) = p.edit().putString("museModel", v.trim()).apply()

    var whisperBaseUrl: String
        get() = p.getString("whisperBaseUrl", null) ?: "https://api.groq.com/openai"
        set(v) = p.edit().putString("whisperBaseUrl", v.trim()).apply()

    var whisperModel: String
        get() = p.getString("whisperModel", null) ?: "whisper-large-v3-turbo"
        set(v) = p.edit().putString("whisperModel", v.trim()).apply()

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: default
}
