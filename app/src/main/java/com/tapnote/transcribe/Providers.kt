package com.tapnote.transcribe

import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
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

/** Any OpenAI-compatible Whisper endpoint (OpenAI, Groq). Multipart upload. */
class WhisperProvider(
    private val apiKey: String,
    private val baseUrl: String = "https://api.groq.com/openai",
    private val model: String = "whisper-large-v3-turbo",
) : TranscriptionProvider {
    override val name = "Whisper"

    override fun buildRequest(wav: ByteArray): Request {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("model", model)
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "audio.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        return Request.Builder()
            .url(baseUrl.trimEnd('/').removeSuffix("/v1") + "/v1/audio/transcriptions")
            .header("Authorization", "Bearer $apiKey")
            .post(body)
            .build()
    }

    override fun parse(body: String) = parseText(name, body)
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
