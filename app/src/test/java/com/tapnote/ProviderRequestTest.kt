package com.tapnote

import com.tapnote.audio.Wav
import com.tapnote.transcribe.MuseProvider
import com.tapnote.transcribe.TranscriptionException
import com.tapnote.transcribe.WhisperProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class ProviderRequestTest {
    private val wav = Wav.encode(16000, ShortArray(1001) { (it * 7).toShort() })

    @Test fun museRequest() {
        val req = MuseProvider("sk-test").buildRequest(wav)
        assertEquals("https://openrouter.ai/api/v1/audio/transcriptions", req.url.toString())
        assertEquals("Bearer sk-test", req.header("Authorization"))
        val body = req.body!!
        assertEquals("application/json", body.contentType().toString())
        val buf = Buffer().also { body.writeTo(it) }
        assertEquals(body.contentLength(), buf.size)
        val json = Json.parseToJsonElement(buf.readUtf8()).jsonObject
        assertEquals("meta/muse-voice-transcribe-1.0", json["model"]!!.jsonPrimitive.content)
        val audio = json["input_audio"]!!.jsonObject
        assertEquals("wav", audio["format"]!!.jsonPrimitive.content)
        assertArrayEquals(wav, Base64.getDecoder().decode(audio["data"]!!.jsonPrimitive.content))
    }

    @Test fun museBodyIsRepeatable() {
        val body = MuseProvider("k").buildRequest(wav).body!!
        val a = Buffer().also { body.writeTo(it) }.readUtf8()
        val b = Buffer().also { body.writeTo(it) }.readUtf8()
        assertEquals(a, b)
    }

    @Test fun whisperRequestGroq() {
        val req = WhisperProvider("gsk-test").buildRequest(wav)
        assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", req.url.toString())
        assertEquals("Bearer gsk-test", req.header("Authorization"))
        val text = Buffer().also { req.body!!.writeTo(it) }.readString(Charsets.ISO_8859_1)
        assertTrue(text.contains("name=\"model\""))
        assertTrue(text.contains("whisper-large-v3-turbo"))
        assertTrue(text.contains("name=\"file\"; filename=\"audio.wav\""))
        assertTrue(req.body!!.contentType().toString().startsWith("multipart/form-data"))
    }

    @Test fun baseUrlWithOrWithoutV1() {
        val a = WhisperProvider("k", "https://api.openai.com/v1/", "whisper-1").buildRequest(wav)
        val b = WhisperProvider("k", "https://api.openai.com", "whisper-1").buildRequest(wav)
        assertEquals("https://api.openai.com/v1/audio/transcriptions", a.url.toString())
        assertEquals(a.url, b.url)
    }

    @Test fun parsesText() {
        assertEquals("hello there", MuseProvider("k").parse("""{"text":"hello there","usage":{"seconds":3}}"""))
    }

    @Test(expected = TranscriptionException::class)
    fun badResponseThrows() {
        WhisperProvider("k").parse("""{"error":"nope"}""")
    }
}
