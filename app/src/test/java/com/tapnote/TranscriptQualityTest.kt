package com.tapnote

import com.tapnote.audio.Wav
import com.tapnote.transcribe.Hallucinations
import com.tapnote.transcribe.Summarizer
import com.tapnote.transcribe.TranscriptionException
import com.tapnote.transcribe.WhisperProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptQualityTest {
    private val wav = Wav.encode(16000, ShortArray(1600))

    @Test fun whisperSendsLanguageAndPrompt() {
        val req = WhisperProvider("k", language = "en", prompt = "Haan yaar").buildRequest(wav)
        val text = Buffer().also { req.body!!.writeTo(it) }.readUtf8()
        assertTrue(text.contains("verbose_json"))
        assertTrue(text.contains("name=\"language\"\r\nContent-Length: 2\r\n\r\nen"))
        assertTrue(text.contains("Haan yaar"))
    }

    @Test fun whisperLeavesLanguageOutOnAuto() {
        val text = Buffer().also { WhisperProvider("k").buildRequest(wav).body!!.writeTo(it) }.readUtf8()
        assertFalse(text.contains("name=\"language\""))
        assertFalse(text.contains("name=\"prompt\""))
    }

    @Test fun dropsMadeUpSegments() {
        val body = """{"text":"all","segments":[
            {"text":" We meet at five on Friday.","no_speech_prob":0.01,"avg_logprob":-0.2,"compression_ratio":1.1},
            {"text":" Продолжение следует...","no_speech_prob":0.2,"avg_logprob":-0.5,"compression_ratio":1.0},
            {"text":" ご視聴ありがとうございました","no_speech_prob":0.9,"avg_logprob":-1.4,"compression_ratio":0.8},
            {"text":" Thank you.","no_speech_prob":0.5,"avg_logprob":-0.9,"compression_ratio":0.7},
            {"text":" la la la la la la la la","no_speech_prob":0.1,"avg_logprob":-0.3,"compression_ratio":3.1},
            {"text":" Okay, bring the charger.","no_speech_prob":0.05,"avg_logprob":-0.3,"compression_ratio":1.2}
        ]}"""
        assertEquals("We meet at five on Friday. Okay, bring the charger.", WhisperProvider("k").parse(body))
    }

    @Test fun keepsConfidentThankYou() {
        assertTrue(Hallucinations.keep("Thank you.", 0.02, -0.2, 0.8))
    }

    @Test fun fillerFromShortSoundIsNoise() {
        assertTrue(Hallucinations.isNoise("Thank you.", 1500))
        assertTrue(Hallucinations.isNoise("Thank you. Bye.", 900))
        assertTrue(Hallucinations.isNoise("Спасибо.", 1400))
        assertFalse(Hallucinations.isNoise("Thank you.", 12000))          // plenty of sound: keep it
        assertFalse(Hallucinations.isNoise("Thank you, see you at five.", 1500)) // real words
    }

    @Test fun plainTextResponseStillWorks() {
        assertEquals("hello", WhisperProvider("k").parse("""{"text":"hello"}"""))
    }

    @Test fun summaryRequest() {
        val req = Summarizer("gsk-test", "https://api.groq.com/openai").buildRequest("openai/gpt-oss-120b", "we meet friday")
        assertEquals("https://api.groq.com/openai/v1/chat/completions", req.url.toString())
        assertEquals("Bearer gsk-test", req.header("Authorization"))
        val json = Json.parseToJsonElement(Buffer().also { req.body!!.writeTo(it) }.readUtf8()).jsonObject
        assertEquals("openai/gpt-oss-120b", json["model"]!!.jsonPrimitive.content)
        assertEquals("json_object", json["response_format"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertTrue(json["messages"]!!.jsonArray[1].jsonObject["content"]!!.jsonPrimitive.content.endsWith("we meet friday"))
    }

    @Test fun parsesNotesEvenInCodeFences() {
        val content = "```json\n{\"title\":\"Demo plan\",\"summary\":[\"Demo moved to Friday\",\"- Priya presents\"],\"todos\":[\"Send deck to Priya by Thursday\"]}\n```"
        val body = """{"choices":[{"message":{"role":"assistant","content":${Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(content))}}}]}"""
        val n = Summarizer.parse(body)
        assertEquals("Demo plan", n.title)
        assertEquals(listOf("Demo moved to Friday", "Priya presents"), n.summary)
        assertEquals(listOf("Send deck to Priya by Thursday"), n.todos)
    }

    @Test fun summaryAsOneStringIsSplit() {
        val body = """{"choices":[{"message":{"content":"{\"title\":\"x\",\"summary\":\"one\\ntwo\",\"todos\":[]}"}}]}"""
        val n = Summarizer.parse(body)
        assertEquals(listOf("one", "two"), n.summary)
        assertTrue(n.todos.isEmpty())
    }

    @Test(expected = TranscriptionException::class)
    fun garbageReplyThrows() { Summarizer.parse("""{"choices":[{"message":{"content":"sorry"}}]}""") }

    @Test fun shortTranscriptsAreNotSummarized() {
        assertFalse(Summarizer.worthSummarizing("hey are you there"))
        assertTrue(Summarizer.worthSummarizing("so tomorrow we will meet at the cafe near the station and finish the slides together"))
    }

    @Test fun longTranscriptsKeepStartAndEnd() {
        val t = "a".repeat(20_000) + "MIDDLE" + "b".repeat(20_000)
        val c = Summarizer.clip(t)
        assertTrue(c.length < 25_000)
        assertTrue(c.startsWith("aaa") && c.endsWith("bbb") && !c.contains("MIDDLE"))
    }

    @Test fun modelsPerProvider() {
        assertEquals("openai/gpt-oss-120b", Summarizer.modelsFor("https://api.groq.com/openai").first())
        assertTrue(Summarizer.modelsFor("https://api.openai.com").all { !it.contains("/") })
    }
}
