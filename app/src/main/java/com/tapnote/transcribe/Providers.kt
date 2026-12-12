package com.tapnote.transcribe

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.FilterOutputStream
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

class TranscriptionException(message: String, val retryable: Boolean, val network: Boolean = false) : Exception(message)

/** A speech-to-text API. Implementations must never put the key in messages or logs. */
interface TranscriptionProvider {
    val name: String
    fun buildRequest(wav: ByteArray): Request
    fun parse(body: String): String
}

internal fun parseText(provider: String, body: String): String =
    runCatching { Json.parseToJsonElement(body).jsonObject["text"]?.jsonPrimitive?.content }.getOrNull()
        ?: throw TranscriptionException("$provider: unexpected response", retryable = false)

/** Meta Muse Voice Transcribe via OpenRouter (JSON body with base64 WAV). */
class MuseProvider(
    private val apiKey: String,
    private val baseUrl: String = "https://openrouter.ai/api",
    private val model: String = "meta/muse-voice-transcribe-1.0",
) : TranscriptionProvider {
    override val name = "Muse"

    override fun buildRequest(wav: ByteArray): Request {
        val prefix = ("{\"model\":" + Json.encodeToString(String.serializer(), model) +
            ",\"input_audio\":{\"data\":\"").toByteArray()
        val suffix = "\",\"format\":\"wav\"}}".toByteArray()
        val b64Len = 4L * ((wav.size + 2) / 3)
        val body = object : RequestBody() {
            override fun contentType() = "application/json".toMediaType()
            override fun contentLength() = prefix.size + b64Len + suffix.size
            override fun writeTo(sink: BufferedSink) {
                sink.write(prefix)
                // Stream the base64 so a 5-minute chunk doesn't need a 13 MB string.
                val keepOpen = object : FilterOutputStream(sink.outputStream()) {
                    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
                    override fun close() = flush()
                }
                Base64.getEncoder().wrap(keepOpen).use { it.write(wav) }
                sink.write(suffix)
            }
        }
        return Request.Builder()
            .url(baseUrl.trimEnd('/').removeSuffix("/v1") + "/v1/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()
    }

    override fun parse(body: String) = parseText(name, body)
}

/**
 * Any OpenAI-compatible Whisper endpoint (OpenAI, Groq). Multipart upload.
 * [language] (ISO code) stops Whisper guessing a language on silence; [prompt] steers spelling and script.
 */
class WhisperProvider(
    private val apiKey: String,
    private val baseUrl: String = "https://api.groq.com/openai",
    private val model: String = "whisper-large-v3-turbo",
    private val language: String? = null,
    private val prompt: String? = null,
) : TranscriptionProvider {
    override val name = "Whisper"

    override fun buildRequest(wav: ByteArray): Request {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
            .apply { language?.let { addFormDataPart("language", it) } }
            .apply { prompt?.let { addFormDataPart("prompt", it) } }
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        return Request.Builder()
            .url(baseUrl.trimEnd('/').removeSuffix("/v1") + "/v1/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()
    }

    override fun parse(body: String) = parseWhisper(name, body)
}

/** Optional sink for segment confidence numbers (never the text or the key), for diagnostics. */
var segmentLog: ((String) -> Unit)? = null

/** Uses Whisper's per-segment confidence to drop text it invented, falling back to plain "text". */
internal fun parseWhisper(provider: String, body: String): String {
    val obj = runCatching { Json.parseToJsonElement(body).jsonObject }.getOrNull()
        ?: throw TranscriptionException("$provider: unexpected response", retryable = false)
    val segments = obj["segments"] as? JsonArray ?: return parseText(provider, body)
    return segments.mapNotNull { el ->
        val s = el as? JsonObject ?: return@mapNotNull null
        val text = s["text"]?.jsonPrimitive?.content?.trim().orEmpty()
        fun num(k: String) = s[k]?.jsonPrimitive?.doubleOrNull
        val keep = Hallucinations.keep(text, num("no_speech_prob"), num("avg_logprob"), num("compression_ratio"))
        segmentLog?.invoke("seg ${if (keep) "kept" else "dropped"} words=${text.split(' ').size} " +
            "nospeech=${num("no_speech_prob")} logprob=${num("avg_logprob")} cr=${num("compression_ratio")}")
        text.takeIf { keep }
    }.joinToString(" ").trim()
}

/** Rules for spotting Whisper's made-up segments (silence, music, background noise). */
object Hallucinations {
    // Phrases Whisper learned from video subtitles; real conversations almost never contain them alone.
    private val alwaysJunk = listOf(
        "thanks for watching", "thank you for watching", "please subscribe", "like and subscribe",
        "subtitles by", "amara.org", "ご視聴ありがとうございました", "продолжение следует", "субтитры",
    )
    // Real words that Whisper also invents on near-silence: dropped only when Whisper itself is unsure.
    private val junkIfUnsure = setOf("you", "thank you", "thanks", "bye", "okay", "so", "hmm", "uh")
    private val filler = junkIfUnsure + setOf(
        "thank you very much", "thank you so much", "thanks a lot", "bye bye", "oh", "um", "ah", "what", "hello", "",
        "gracias", "спасибо", "ありがとうございました", "ありがとう", "merci", "danke",
    )

    /** Only words Whisper produces from a cough or a click ("Thank you.", "Bye."), nothing else. */
    fun isFiller(text: String): Boolean {
        val parts = text.lowercase().split(Regex("[.!?,;…。、]+")).map { it.trim() }
        return text.isBlank() || parts.all { it in filler }
    }

    /**
     * Groq always reports no_speech_prob = 0, so Whisper's own confidence can't catch these:
     * a part with only a few seconds of sound that comes back as nothing but filler is treated as silence.
     */
    fun isNoise(text: String, speechMs: Long) = speechMs < 5000 && isFiller(text)

    fun keep(text: String, noSpeechProb: Double?, avgLogprob: Double?, compressionRatio: Double?): Boolean {
        if (text.isBlank()) return false
        val plain = text.lowercase().trim().trimEnd('.', '!', '?', ',', '…').trim()
        if (alwaysJunk.any { plain.contains(it) }) return false
        val noSpeech = noSpeechProb ?: 0.0
        val logprob = avgLogprob ?: 0.0
        if (noSpeech > 0.6 && logprob < -1.0) return false
        if ((compressionRatio ?: 0.0) > 2.4) return false // the same phrase looping
        if (plain in junkIfUnsure && (noSpeech > 0.3 || logprob < -0.7)) return false
        return true
    }
}

object Http {
    // No logging interceptor on purpose: requests carry the API key.
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    fun transcribe(p: TranscriptionProvider, wav: ByteArray): String {
        try {
            client.newCall(p.buildRequest(wav)).execute().use { r ->
                val body = r.body?.string().orEmpty()
                if (r.isSuccessful) return p.parse(body)
                val retry = r.code == 408 || r.code == 429 || r.code >= 500
                val hint = when (r.code) {
                    401, 403 -> " (check the API key in Settings)"
                    else -> ""
                }
                throw TranscriptionException("${p.name}: HTTP ${r.code}$hint ${body.take(200)}".trim(), retry)
            }
        } catch (e: IOException) {
            throw TranscriptionException("${p.name}: network error (${e.javaClass.simpleName})", retryable = true, network = true)
        }
    }

    /** Tries providers in order; a network failure is not worth trying the next one for. */
    fun transcribeWithFallback(providers: List<TranscriptionProvider>, wav: ByteArray): String {
        var last: TranscriptionException? = null
        for (p in providers) {
            try {
                return transcribe(p, wav)
            } catch (e: TranscriptionException) {
                if (e.network) throw e
                last = e
            }
        }
        throw last ?: TranscriptionException("No transcription provider configured", retryable = false)
    }
}
