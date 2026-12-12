package com.tapnote.transcribe

import android.content.Context
import com.tapnote.settings.SecretStore
import com.tapnote.settings.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

/** A recording's notes: a short title, key points and to-dos. */
data class Notes(val title: String, val summary: List<String>, val todos: List<String>)

/**
 * Writes [Notes] from a transcript with any OpenAI-compatible chat API (Groq, OpenAI, OpenRouter),
 * using the key already saved for transcription. Models are tried in order, so a retired one
 * just falls through to the next. The key is never put in messages or logs.
 */
class Summarizer(
    private val apiKey: String,
    private val baseUrl: String,
    private val models: List<String> = modelsFor(baseUrl),
) {
    companion object {
        /** Shorter transcripts are their own summary. */
        const val MIN_WORDS = 12
        /** Keeps one request inside free-tier token limits (about 8k tokens). */
        const val MAX_CHARS = 24_000

        private val SYSTEM = """
            You turn the transcript of a conversation the user recorded into short notes they can read later.
            Reply with only a JSON object: {"title": string, "summary": [string], "todos": [string]}.
            - title: at most 6 words naming what it was about.
            - summary: 1 to 5 short bullet points with the key points, decisions, names, numbers and dates.
            - todos: concrete things someone said they would do or must do, with who and when if it was said. Empty list if none.
            Write in the same language and script as the transcript (Roman-script Hinglish stays Roman Hinglish).
            Only use what is in the transcript. Never invent names, dates or tasks. The transcript may contain recognition errors.
        """.trimIndent()

        fun modelsFor(baseUrl: String): List<String> = when {
            "openrouter" in baseUrl -> listOf("openai/gpt-oss-120b", "meta-llama/llama-3.3-70b-instruct")
            "openai.com" in baseUrl -> listOf("gpt-5-mini", "gpt-4.1-mini", "gpt-4o-mini")
            else -> listOf("openai/gpt-oss-120b", "llama-3.3-70b-versatile", "openai/gpt-oss-20b", "llama-3.1-8b-instant")
        }

        /** Uses the Whisper key (usually Groq), else the OpenRouter key. Null when neither is set. */
        fun from(ctx: Context): Summarizer? {
            val s = Settings(ctx)
            val secrets = SecretStore(ctx)
            secrets.get(SecretStore.WHISPER_KEY)?.let { return Summarizer(it, s.whisperBaseUrl) }
            secrets.get(SecretStore.MUSE_KEY)?.let { return Summarizer(it, s.museBaseUrl) }
            return null
        }

        fun worthSummarizing(transcript: String?) =
            transcript != null && transcript.split(Regex("\\s+")).count { it.isNotBlank() } >= MIN_WORDS

        /** Long transcripts keep their start and end, where plans and wrap-ups usually are. */
        fun clip(t: String): String =
            if (t.length <= MAX_CHARS) t else t.take(MAX_CHARS / 2) + "\n[…middle left out…]\n" + t.takeLast(MAX_CHARS / 2)

        /** Reads the chat reply; tolerates code fences and a summary sent as one string. */
        fun parse(body: String): Notes {
            val content = runCatching {
                Json.parseToJsonElement(body).jsonObject["choices"]!!.jsonArray[0]
                    .jsonObject["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
            }.getOrNull() ?: throw TranscriptionException("Summary: unexpected response", retryable = false)
            val start = content.indexOf('{')
            val end = content.lastIndexOf('}')
            if (start < 0 || end <= start) throw TranscriptionException("Summary: no notes in reply", retryable = false)
            val obj = runCatching { Json.parseToJsonElement(content.substring(start, end + 1)).jsonObject }.getOrNull()
                ?: throw TranscriptionException("Summary: notes were not valid JSON", retryable = false)
            fun list(key: String): List<String> = when (val v = obj[key]) {
                is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                is JsonPrimitive -> v.contentOrNull?.lines().orEmpty()
                else -> emptyList()
            }.map { it.trim().trimStart('-', '•', '*', ' ') }.filter { it.isNotEmpty() }
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            return Notes(title, list("summary"), list("todos"))
        }
    }

    fun buildRequest(model: String, transcript: String): Request {
        val body = buildJsonObject {
            put("model", model)
            put("response_format", buildJsonObject { put("type", "json_object") })
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "system"); put("content", SYSTEM) })
                add(buildJsonObject { put("role", "user"); put("content", "Transcript:\n" + clip(transcript)) })
            })
        }.toString()
        return Request.Builder()
            .url(baseUrl.trimEnd('/').removeSuffix("/v1") + "/v1/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
    }

    fun summarize(transcript: String): Notes {
        var last: TranscriptionException? = null
        for (model in models) {
            try {
                Http.client.newCall(buildRequest(model, transcript)).execute().use { r ->
                    val body = r.body?.string().orEmpty()
                    if (r.isSuccessful) return parse(body)
                    val err = TranscriptionException("Summary: HTTP ${r.code} ${body.take(160)}".trim(),
                        retryable = r.code == 429 || r.code >= 500)
                    // Auth problems affect every model; anything else (retired model, too large,
                    // JSON mode unsupported, rate limit on this model) is worth trying the next.
                    if (r.code == 401 || r.code == 403) throw err
                    last = err
                }
            } catch (e: IOException) {
                throw TranscriptionException("Summary: network error (${e.javaClass.simpleName})", retryable = true, network = true)
            }
        }
        throw last ?: TranscriptionException("Summary: no model available", retryable = false)
    }
}
