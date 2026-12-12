package com.tapnote.audio

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.tapnote.call.CallBridge
import com.tapnote.data.MicSource
import com.tapnote.settings.PhoneMic
import com.tapnote.settings.Settings
import com.tapnote.settings.WatchRate
import com.tapnote.trigger.EventLog
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Chooses between the watch mic (Bluetooth SCO, call-style routing) and the phone mic,
 * and opens an [AudioRecord] for it. Always call [close] when done: it clears the
 * communication device and resets the audio mode.
 */
@SuppressLint("MissingPermission")
class AudioRouter(ctx: Context) {
    private val app = ctx.applicationContext
    private var legacySco = false
    @Volatile private var ringDeadline = 0L
    private var callStarted = false
    private var vrHeadset: BluetoothHeadset? = null
    private var vrDevice: BluetoothDevice? = null
    private val am = ctx.getSystemService(AudioManager::class.java)
    private val settings = Settings(ctx)
    private var commDeviceSet = false

    class Opened(
        val record: AudioRecord,
        val source: MicSource,
        val sampleRate: Int,
        /** True when the watch was requested but the phone mic was used instead. */
        val fellBack: Boolean,
        val deviceName: String,
    )

    fun watchAvailable(): Boolean = findWatchDevice() != null

    private fun findWatchDevice(): AudioDeviceInfo? =
        am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private fun watchInput(): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private fun phoneInput(): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    /**
     * Routes call audio to the watch. The Halo reconnects its calling link when audio is
     * requested, so: ask once, wait, and ask again only if the watch rejects the audio or
     * its link reconnects. Never cancel an attempt that is still connecting.
     * Tries the modern API first, then the legacy startBluetoothSco() recorder apps use.
     */
    private suspend fun routeToWatch(): Boolean {
        if (findWatchDevice() == null) {
            EventLog.add("AUDIO no Bluetooth SCO device available")
            return false
        }
        if (!settings.watchCallMode) am.mode = AudioManager.MODE_IN_COMMUNICATION
        val events = Channel<String>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.action) {
                    AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED ->
                        events.trySend("sco:" + i.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1))
                    BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED ->
                        if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED) events.trySend("hfp")
                    BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED ->
                        if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothHeadset.STATE_AUDIO_CONNECTED)
                            events.trySend("sco:${AudioManager.SCO_AUDIO_STATE_CONNECTED}")
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
        }
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else app.registerReceiver(receiver, filter)
        try {
            val t0 = System.currentTimeMillis()
            if (settings.watchCallMode) {
                // The watch rings; answering on the watch opens its mic. Telecom owns routing
                // and the audio mode during the call; don't touch them here.
                CallBridge.setupListener = { events.trySend("callended") }
                CallBridge.answerListener = { events.trySend("answered") }
                val viaCall = waitForSco(events, "incoming call, answer on watch", RING_TIMEOUT_MS) {
                    // Auto mode places the call instead of ringing: Android keeps a placed call on
                    // the watch, while answering a ringing call from the phone moves audio away
                    // and the Halo then hides its hang-up screen.
                    if (!callStarted) callStarted =
                        if (settings.watchAutoAnswer) CallBridge.start(app) else CallBridge.startIncoming(app)
                    else CallBridge.routeToBluetooth()
                }
                // The audio link opens while the watch is still ringing (the ring is played
                // through it), but the watch mic only turns on once Answer is tapped:
                // open() starts the mic now (the phone takes ~3 s to do that) and discards
                // audio until the answer.
                ringDeadline = t0 + RING_TIMEOUT_MS
                CallBridge.setupListener = null
                CallBridge.answerListener = null
                if (viaCall) {
                    EventLog.add("AUDIO watch audio link up after ${System.currentTimeMillis() - t0}ms")
                    return true
                }
                endCall()
                // Other methods only ever gave silence on the Halo: go straight to the phone mic.
                EventLog.add("AUDIO call mode didn't open the watch mic")
                close()
                return false
            }
            val hs = headsetProxy()
            val watch = hs?.connectedDevices?.firstOrNull()
            if (hs != null && watch != null) {
                val viaVr = waitForSco(events, "voice-assistant mode", VR_TIMEOUT_MS) {
                    vrHeadset = hs
                    vrDevice = watch
                    val ok = runCatching { hs.startVoiceRecognition(watch) }.getOrDefault(false)
                    EventLog.add("AUDIO startVoiceRecognition returned $ok")
                }
                if (viaVr) {
                    findWatchDevice()?.let { commDeviceSet = am.setCommunicationDevice(it) }
                    EventLog.add("AUDIO watch audio connected via voice-assistant mode after ${System.currentTimeMillis() - t0}ms")
                    delay(300)
                    return true
                }
                stopVoiceRecognition()
            } else {
                EventLog.add("AUDIO no headset profile proxy (${hs != null}) or device")
            }
            val start = System.currentTimeMillis()
            val viaComm = waitForSco(events, "communication device", MODERN_TIMEOUT_MS) {
                findWatchDevice()?.let { commDeviceSet = am.setCommunicationDevice(it) }
            }
            if (viaComm) {
                EventLog.add("AUDIO watch audio connected via communication device after ${System.currentTimeMillis() - start}ms")
                delay(300)
                return true
            }
            if (commDeviceSet) runCatching { am.clearCommunicationDevice() }
            commDeviceSet = false
            val t2 = System.currentTimeMillis()
            @Suppress("DEPRECATION")
            val viaLegacy = waitForSco(events, "legacy SCO", LEGACY_TIMEOUT_MS) {
                legacySco = true
                am.startBluetoothSco()
                am.isBluetoothScoOn = true
            }
            if (viaLegacy) {
                EventLog.add("AUDIO watch audio connected via legacy SCO after ${System.currentTimeMillis() - t2}ms")
                delay(300)
                return true
            }
            EventLog.add("AUDIO watch never opened its call audio")
            close()
            return false
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
        }
    }

    private suspend fun headsetProxy(): BluetoothHeadset? {
        cachedHeadset?.let { return it }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        return withTimeoutOrNull(2000) {
            suspendCancellableCoroutine { cont ->
                val ok = adapter.getProfileProxy(app, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                        cachedHeadset = proxy as BluetoothHeadset
                        if (cont.isActive) cont.resume(proxy)
                    }
                    override fun onServiceDisconnected(profile: Int) { cachedHeadset = null }
                }, BluetoothProfile.HEADSET)
                if (!ok && cont.isActive) cont.resume(null)
            }
        }
    }

    private fun endCall() {
        if (callStarted) CallBridge.end()
        callStarted = false
    }

    private fun stopVoiceRecognition() {
        val hs = vrHeadset
        val d = vrDevice
        if (hs != null && d != null) runCatching { hs.stopVoiceRecognition(d) }
        vrHeadset = null
        vrDevice = null
    }

    private suspend fun waitForSco(events: Channel<String>, label: String, timeoutMs: Long, request: () -> Unit): Boolean {
        while (events.tryReceive().isSuccess) { /* drop the sticky/stale states */ }
        request()
        EventLog.add("AUDIO requesting watch audio ($label)")
        var sawConnecting = false
        var retries = 0
        return withTimeoutOrNull(timeoutMs) {
            while (true) {
                when (events.receive()) {
                    "sco:${AudioManager.SCO_AUDIO_STATE_CONNECTED}" -> return@withTimeoutOrNull true
                    "sco:${AudioManager.SCO_AUDIO_STATE_CONNECTING}" -> sawConnecting = true
                    "sco:${AudioManager.SCO_AUDIO_STATE_DISCONNECTED}", "sco:${AudioManager.SCO_AUDIO_STATE_ERROR}" ->
                        if (sawConnecting && retries < 3) {
                            sawConnecting = false
                            retries++
                            EventLog.add("AUDIO watch dropped call audio, asking again ($label, retry $retries)")
                            delay(500)
                            request()
                        }
                    "callended" -> {
                        EventLog.add("AUDIO call ended before the watch audio opened ($label)")
                        return@withTimeoutOrNull false
                    }
                    "hfp" -> if (!sawConnecting && retries < 3) {
                        retries++
                        EventLog.add("AUDIO watch calling link reconnected, asking again ($label)")
                        delay(500)
                        request()
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE") false
        } ?: false
    }

    /**
     * Opens the requested mic. Watch: tries the configured rates (16 kHz then 8 kHz on Auto);
     * if the watch can't be opened (up to ~18 s on the Halo), falls back to the phone mic (FR-8).
     */
    suspend fun open(want: MicSource, forcedRate: Int? = null, allowFallback: Boolean = true, phoneMic: PhoneMic? = null): Opened? {
        if (want == MicSource.WATCH) {
            if (routeToWatch()) {
                val rates = forcedRate?.let { listOf(it) } ?: when (settings.watchRate) {
                    WatchRate.AUTO -> listOf(16000, 8000)
                    WatchRate.HZ16000 -> listOf(16000)
                    WatchRate.HZ8000 -> listOf(8000)
                }
                val src = if (settings.watchUseVoiceRecognition) MediaRecorder.AudioSource.VOICE_RECOGNITION
                else MediaRecorder.AudioSource.VOICE_COMMUNICATION
                val input = watchInput()
                for (rate in rates) {
                    val rec = build(src, rate, input) ?: continue
                    if (start(rec)) {
                        if (settings.watchCallMode && !awaitAnswer(rec, rate)) {
                            runCatching { rec.stop() }
                            rec.release()
                            close()
                            break
                        }
                        val name = rec.routedDevice?.productName?.toString() ?: "watch"
                        EventLog.add("AUDIO recording watch @${rate}Hz src=$src routed=${rec.routedDevice?.type}")
                        return Opened(rec, MicSource.WATCH, rate, false, name)
                    }
                    rec.release()
                }
                close()
            }
            if (!allowFallback) return null
        }
        val kind = phoneMic ?: settings.phoneMic
        val src = phoneSource(kind)
        val rec = build(src, 16000, phoneInput()) ?: build(MediaRecorder.AudioSource.MIC, 16000, phoneInput()) ?: return null
        if (!start(rec)) { rec.release(); return null }
        EventLog.add("AUDIO recording phone mic @16000Hz ($kind, src=${rec.audioSource})")
        return Opened(rec, MicSource.PHONE, 16000, want == MicSource.WATCH, "phone")
    }

    @SuppressLint("MissingPermission")
    private fun build(source: Int, rate: Int, preferred: AudioDeviceInfo?): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        return runCatching {
            val rec = AudioRecord.Builder()
                .setAudioSource(source)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(min * 4, rate * 2)) // >= 1 s of audio
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); null }
            else rec.also { if (preferred != null) it.setPreferredDevice(preferred) }
        }.getOrNull()
    }

    private fun phoneSource(kind: PhoneMic): Int = when (kind) {
        PhoneMic.VOICE -> MediaRecorder.AudioSource.VOICE_RECOGNITION
        PhoneMic.CAMCORDER -> MediaRecorder.AudioSource.CAMCORDER
        PhoneMic.RAW ->
            if (am.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true")
                MediaRecorder.AudioSource.UNPROCESSED else MediaRecorder.AudioSource.MIC
    }

    /**
     * Reads and discards audio while the watch rings, so recording begins the moment the
     * user taps Answer. False if the call was declined or never answered.
     */
    private fun awaitAnswer(rec: AudioRecord, rate: Int): Boolean {
        val scratch = ShortArray(rate / 20)
        if (!CallBridge.answered) EventLog.add("AUDIO mic ready, waiting for Answer on the watch")
        if (settings.watchAutoAnswer && !CallBridge.answered) {
            // Let the watch register the ring first, then answer for the user.
            val until = System.currentTimeMillis() + AUTO_ANSWER_AFTER_MS
            while (System.currentTimeMillis() < until && CallBridge.connection != null) rec.read(scratch, 0, scratch.size)
            CallBridge.answerLocally()
        }
        while (!CallBridge.answered) {
            if (CallBridge.connection == null) { EventLog.add("AUDIO call ended before Answer"); return false }
            if (System.currentTimeMillis() > ringDeadline) {
                EventLog.add("AUDIO no Answer within ${RING_TIMEOUT_MS / 1000}s")
                return false
            }
            if (rec.read(scratch, 0, scratch.size) < 0) return false
        }
        // The watch needs a moment after Answer to switch its mic on.
        val until = System.currentTimeMillis() + 400
        while (System.currentTimeMillis() < until) rec.read(scratch, 0, scratch.size)
        EventLog.add("AUDIO answered, recording from the watch")
        return true
    }

    private fun start(rec: AudioRecord): Boolean = runCatching {
        rec.startRecording()
        rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
    }.getOrDefault(false)

    fun release(o: Opened) {
        runCatching { o.record.stop() }
        o.record.release()
        close()
    }

    /** Clears the communication device and resets the audio mode. Safe to call repeatedly. */
    fun close() {
        if (commDeviceSet) runCatching { am.clearCommunicationDevice() }
        commDeviceSet = false
        stopVoiceRecognition()
        endCall()
        if (legacySco) {
            @Suppress("DEPRECATION")
            runCatching { am.isBluetoothScoOn = false; am.stopBluetoothSco() }
            legacySco = false
        }
        if (am.mode != AudioManager.MODE_NORMAL) am.mode = AudioManager.MODE_NORMAL
    }
}

/** PRD FR-8 says 3 s; the Halo needs longer because it reconnects its calling link first. */
private const val CALL_TIMEOUT_MS = 12_000L
/** How long the watch rings for an Answer before TapNote uses the phone mic. */
private const val RING_TIMEOUT_MS = 25_000L
/** With auto-answer, how long the watch rings before TapNote answers. */
private const val AUTO_ANSWER_AFTER_MS = 800L
private const val VR_TIMEOUT_MS = 8_000L
private const val MODERN_TIMEOUT_MS = 8_000L
private const val LEGACY_TIMEOUT_MS = 6_000L

@Volatile private var cachedHeadset: BluetoothHeadset? = null
