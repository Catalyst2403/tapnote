package com.tapnote.recorder

import android.app.Service
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import com.tapnote.audio.AudioRouter
import com.tapnote.call.CallBridge
import com.tapnote.audio.ChunkWriter
import com.tapnote.audio.SilenceDetector
import com.tapnote.data.AppDatabase
import com.tapnote.data.Chunk
import com.tapnote.data.ChunkStatus
import com.tapnote.data.MicSource
import com.tapnote.data.Recording
import com.tapnote.data.RecordingDao
import com.tapnote.data.RecordingStatus
import com.tapnote.data.TriggerSource
import com.tapnote.settings.Settings
import com.tapnote.transcribe.TranscriptionQueue
import com.tapnote.trigger.Debouncer
import com.tapnote.trigger.EventLog
import com.tapnote.trigger.MediaButtonReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Foreground service (type microphone). While idle it stays "armed": it holds the media
 * session that receives the watch's play/pause and keeps the app eligible to use the mic
 * when a watch press arrives with the phone locked. A toggle starts or stops a recording.
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_ARM = "com.tapnote.ARM"
        const val ACTION_TOGGLE = "com.tapnote.TOGGLE"
        const val ACTION_STOP = "com.tapnote.STOP"
        const val ACTION_DISARM = "com.tapnote.DISARM"
        const val ACTION_RECLAIM_MEDIA = "com.tapnote.RECLAIM_MEDIA"
        const val EXTRA_TRIGGER = "trigger"
        const val EXTRA_ORIGIN = "origin"

        fun intent(ctx: Context, action: String, trigger: TriggerSource? = null, origin: String? = null): Intent =
            Intent(ctx, RecorderService::class.java).setAction(action).apply {
                trigger?.let { putExtra(EXTRA_TRIGGER, it.name) }
                origin?.let { putExtra(EXTRA_ORIGIN, it) }
            }

        /** Returns false if Android refused to start the service (e.g. from the background). */
        fun send(ctx: Context, action: String, trigger: TriggerSource? = null, origin: String? = null): Boolean =
            try {
                ctx.startForegroundService(intent(ctx, action, trigger, origin))
                true
            } catch (e: Exception) {
                EventLog.add("SERVICE start refused for $action from $origin: ${e.javaClass.simpleName}")
                false
            }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var settings: Settings
    private lateinit var dao: RecordingDao
    private lateinit var router: AudioRouter
    private val debouncer = Debouncer(1500) { SystemClock.elapsedRealtime() }
    private var session: MediaSession? = null
    private var recordJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var stopRequested = false
    @Volatile private var switchToPhone = false
    @Volatile private var recordingSource: MicSource? = null
    @Volatile private var recordingStartedAt = 0L
    @Volatile private var recordingStartedElapsed = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        dao = AppDatabase.get(this).dao()
        router = AudioRouter(this)
        CallBridge.onRemoteEnd = {
            main.post {
                if (RecorderBus.busy) {
                    EventLog.add("STOP: watch hung up the TapNote call")
                    debouncer.accept()
                    stopRecording()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED)
            addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
            addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(btReceiver, filter, RECEIVER_EXPORTED)
        else registerReceiver(btReceiver, filter)
        // System broadcast: protected, so not exported to other apps.
        val vol = IntentFilter(VOLUME_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(callVolumeReceiver, vol, RECEIVER_NOT_EXPORTED)
        else registerReceiver(callVolumeReceiver, vol)
        val slider = IntentFilter(AudioManager.RINGER_MODE_CHANGED_ACTION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(sliderReceiver, slider, RECEIVER_NOT_EXPORTED)
        else registerReceiver(sliderReceiver, slider)
    }

    /**
     * The OnePlus alert slider changes the ringer mode, which works with the phone locked and
     * in a pocket: any flick of the slider toggles recording.
     */
    private val sliderReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (isInitialStickyBroadcast || !settings.sliderTriggerEnabled) return
            val mode = i.getIntExtra(AudioManager.EXTRA_RINGER_MODE, -1)
            toggle(TriggerSource.SLIDER, "alert slider (ringer mode $mode)")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_ARM
        if (intent == null) EventLog.add("SERVICE restarted by system")
        if (!goForeground()) {
            if (!RecorderBus.busy) {
                RecorderBus.mutable.value = RecorderState.Off
                stopSelf()
            }
            return START_NOT_STICKY
        }
        val trigger = intent?.getStringExtra(EXTRA_TRIGGER)
            ?.let { runCatching { TriggerSource.valueOf(it) }.getOrNull() } ?: TriggerSource.PHONE
        val origin = intent?.getStringExtra(EXTRA_ORIGIN) ?: "app"
        when (action) {
            ACTION_ARM -> {
                setupSession()
                if (!RecorderBus.busy) setArmed()
            }
            ACTION_TOGGLE -> {
                setupSession()
                toggle(trigger, origin)
            }
            ACTION_STOP -> {
                EventLog.add("STOP from $origin")
                stopRecording()
            }
            ACTION_DISARM -> if (!RecorderBus.busy) shutdown()
            ACTION_RECLAIM_MEDIA -> {
                setupSession()
                claimMediaButtons()
            }
        }
        return START_STICKY
    }

    private fun goForeground(): Boolean {
        val n = when (val s = RecorderBus.state.value) {
            is RecorderState.Recording -> Notifs.recording(this, s.startedAt, sourceText(s.source, s.fellBack))
            else -> Notifs.armed(this)
        }
        return try {
            startForeground(Notifs.FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            true
        } catch (e: Exception) {
            EventLog.add("SERVICE startForeground(microphone) refused: ${e.javaClass.simpleName}: ${e.message?.take(120)}")
            false
        }
    }

    // ---- toggle ------------------------------------------------------------------------

    private fun toggle(trigger: TriggerSource, origin: String) {
        if (!debouncer.accept()) {
            EventLog.add("TOGGLE ignored (within 1.5 s) from $origin")
            return
        }
        EventLog.add("TOGGLE from $origin (${if (RecorderBus.busy) "stop" else "start"})")
        if (RecorderBus.busy) stopRecording() else startRecording(trigger)
    }

    private fun startRecording(trigger: TriggerSource) {
        if (recordJob?.isActive == true) return
        stopRequested = false
        switchToPhone = false
        RecorderBus.mutable.value = RecorderState.Starting
        Haptics.pulse(this, 1)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TapNote:recording")
            .apply { acquire(4 * 60 * 60 * 1000L) }

        recordJob = scope.launch {
            val opened = withContext(Dispatchers.IO) { router.open(settings.defaultSource) }
            if (opened == null) {
                EventLog.add("REC could not open any microphone")
                Notifs.error(this@RecorderService, "Couldn't open the microphone")
                finishIdle()
                return@launch
            }
            if (stopRequested) {
                // Declined on the watch or stopped while it was ringing: nothing to record.
                EventLog.add("REC cancelled before recording started")
                router.release(opened)
                finishIdle()
                return@launch
            }
            val startedAt = System.currentTimeMillis()
            val note = if (opened.fellBack) "Watch mic unavailable, recorded on phone mic" else null
            val id = dao.insert(
                Recording(
                    startedAt = startedAt, source = opened.source, trigger = trigger,
                    status = RecordingStatus.RECORDING, note = note,
                )
            )
            recordingSource = opened.source
            recordingStartedAt = startedAt
            recordingStartedElapsed = SystemClock.elapsedRealtime()
            RecorderBus.mutable.value = RecorderState.Recording(id, startedAt, opened.source, opened.fellBack)
            val text = sourceText(opened.source, opened.fellBack)
            updateFg(Notifs.recording(this@RecorderService, startedAt, text))
            Notifs.status(this@RecorderService, id, "Recording", text, chronometerFrom = startedAt, withStop = true)
            session?.let { setPlayback(it, true) }

            prepareCallVolume()
            val dir = File(filesDir, "recordings/$id")
            withContext(Dispatchers.IO) { captureLoop(id, dir, opened) }
            restoreCallVolume()
            finishRecording(id)
        }
    }

    private fun stopRecording() {
        if (!RecorderBus.busy) {
            EventLog.add("STOP ignored: not recording")
            return
        }
        stopRequested = true
        // Still ringing the watch: hang up so the router stops waiting.
        if (RecorderBus.state.value == RecorderState.Starting) CallBridge.end()
    }

    /** Blocking capture loop; runs on an IO thread until [stopRequested]. */
    private fun captureLoop(id: Long, dir: File, first: AudioRouter.Opened) {
        var o = first
        var writer = newWriter(id, dir, o.sampleRate, 0)
        var buf = ShortArray(o.sampleRate / 10)
        var errors = 0
        // The Halo can open its audio link yet stream pure silence. Check the first seconds.
        var checkedSamples = 0
        var watchPeak = 0
        var switchNote = "Watch disconnected, continued on phone mic"
        val silenceMin = settings.autoStopSilenceMin
        var silence = if (silenceMin > 0) SilenceDetector(o.sampleRate, silenceMin * 60_000L) else null
        try {
            while (!stopRequested) {
                if (switchToPhone && o.source == MicSource.WATCH) {
                    switchToPhone = false
                    EventLog.add("REC switching to phone mic: $switchNote")
                    writer.close()
                    router.release(o)
                    val next = runBlocking { router.open(MicSource.PHONE) } ?: break
                    o = next
                    recordingSource = MicSource.PHONE
                    writer = newWriter(id, dir, o.sampleRate, writer.lastIndex + 1)
                    buf = ShortArray(o.sampleRate / 10)
                    runBlocking {
                        dao.get(id)?.let { dao.update(it.copy(note = switchNote)) }
                    }
                    main.post { updateFg(Notifs.recording(this, recordingStartedAt, "Recording on phone mic")) }
                }
                val n = o.record.read(buf, 0, buf.size)
                if (n > 0) {
                    writer.write(buf, n)
                    errors = 0
                    // Phone mic only: a forgotten recording ends itself after long silence.
                    if (o.source == MicSource.PHONE && silence?.feed(buf, n) == true) {
                        EventLog.add("STOP: no speech for $silenceMin min (auto-stop)")
                        silence = null
                        runBlocking { dao.get(id)?.let { dao.update(it.copy(note = "Stopped automatically after $silenceMin min of silence")) } }
                        break
                    }
                    // Answered-call mode is known to carry the watch mic, and the Halo mutes itself
                    // when nobody talks, so silence there is normal: only check the other modes.
                    if (o.source == MicSource.WATCH && !settings.watchCallMode && checkedSamples < o.sampleRate * SILENCE_CHECK_S) {
                        for (i in 0 until n) watchPeak = maxOf(watchPeak, kotlin.math.abs(buf[i].toInt()))
                        checkedSamples += n
                        if (checkedSamples >= o.sampleRate * SILENCE_CHECK_S) {
                            EventLog.add("REC watch audio peak after ${SILENCE_CHECK_S}s = $watchPeak")
                            if (watchPeak < SILENCE_PEAK) {
                                switchNote = "Watch mic sent no sound, continued on phone mic"
                                switchToPhone = true
                            }
                        }
                    }
                } else if (n < 0) {
                    errors++
                    EventLog.add("REC read error $n")
                    if (o.source == MicSource.WATCH) switchToPhone = true
                    else if (errors > 20) break
                    Thread.sleep(50)
                }
            }
        } catch (e: Exception) {
            EventLog.add("REC capture crashed: ${e.javaClass.simpleName}")
        } finally {
            runCatching { writer.close() }
            router.release(o)
        }
    }

    private fun newWriter(id: Long, dir: File, rate: Int, startIndex: Int) = ChunkWriter(
        dir = dir,
        sampleRate = rate,
        startIndex = startIndex,
        onChunkOpened = { idx, f ->
            runBlocking { dao.upsertChunk(Chunk(id, idx, f.absolutePath, rate, 0, ChunkStatus.RECORDING)) }
        },
        onChunkClosed = { idx, f, dur ->
            runBlocking { dao.upsertChunk(Chunk(id, idx, f.absolutePath, rate, dur, ChunkStatus.PENDING)) }
        },
    )

    private suspend fun finishRecording(id: Long) {
        val chunks = dao.chunks(id)
        val dur = chunks.sumOf { it.durationMs }
        val rec = dao.get(id)
        if (rec != null) {
            if (dur < 500) {
                dao.update(rec.copy(durationMs = dur, status = RecordingStatus.FAILED, error = "No audio captured"))
                Notifs.status(this, id, "Recording too short", "No audio was captured")
            } else if (!TranscriptionQueue.hasProvider(this)) {
                dao.update(rec.copy(durationMs = dur, status = RecordingStatus.SAVED))
                Notifs.status(this, id, "Recording saved", "${formatDuration(dur)} · ${sourceText(rec.source, false)}")
            } else {
                dao.update(rec.copy(durationMs = dur, status = RecordingStatus.QUEUED))
                TranscriptionQueue.enqueue(this, id)
                Notifs.status(this, id, "Transcribing…", "${formatDuration(dur)} recording")
            }
        }
        EventLog.add("REC stopped id=$id duration=${dur}ms chunks=${chunks.size}")
        Haptics.pulse(this, 2)
        finishIdle()
    }

    private fun finishIdle() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        recordJob = null
        recordingSource = null
        session?.let { setPlayback(it, false) }
        if (settings.keepArmed) {
            setArmed()
            claimMediaButtons()
        } else {
            shutdown()
        }
    }

    private fun setArmed() {
        RecorderBus.mutable.value = RecorderState.Armed
        updateFg(Notifs.armed(this))
    }

    private fun updateFg(n: android.app.Notification) {
        runCatching { getSystemService(android.app.NotificationManager::class.java).notify(Notifs.FG_ID, n) }
    }

    private fun shutdown() {
        session?.release()
        session = null
        RecorderBus.mutable.value = RecorderState.Off
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopRequested = true
        CallBridge.onRemoteEnd = null
        runCatching { unregisterReceiver(btReceiver) }
        runCatching { unregisterReceiver(sliderReceiver) }
        runCatching { unregisterReceiver(callVolumeReceiver) }
        session?.release()
        session = null
        wakeLock?.let { if (it.isHeld) it.release() }
        RecorderBus.mutable.value = RecorderState.Off
        scope.cancel()
        super.onDestroy()
    }

    private fun sourceText(source: MicSource, fellBack: Boolean) = when {
        fellBack -> "Recording on phone mic"
        source == MicSource.WATCH -> "Watch mic"
        else -> "Phone mic"
    }

    // ---- watch Bluetooth events ----------------------------------------------------------

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
            when (intent.action) {
                BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED -> {
                    EventLog.add("BT headset audio state=${audioStateName(state)}")
                    if (state == BluetoothHeadset.STATE_AUDIO_DISCONNECTED) onWatchAudioEnded()
                }
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED -> {
                    EventLog.add("BT headset connection state=$state")
                    if (state == BluetoothProfile.STATE_DISCONNECTED && recordingSource == MicSource.WATCH) {
                        switchToPhone = true
                    }
                }
                AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED -> {
                    EventLog.add("SCO audio state=${intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1)}")
                }
            }
        }
    }

    /**
     * The watch closed its call audio. If the watch is still connected this was most likely
     * its own button press ending the "voice assistant" session, so treat it as Stop.
     */
    private fun onWatchAudioEnded() {
        if (recordingSource != MicSource.WATCH) return
        if (SystemClock.elapsedRealtime() - recordingStartedElapsed < 2500) return
        scope.launch {
            delay(700)
            if (recordingSource != MicSource.WATCH) return@launch
            if (router.watchAvailable()) {
                if (settings.stopOnWatchAudioEnd && debouncer.accept()) {
                    EventLog.add("STOP: watch ended its call audio (watch button)")
                    stopRecording()
                }
            } else {
                switchToPhone = true
            }
        }
    }

    private fun audioStateName(s: Int) = when (s) {
        BluetoothHeadset.STATE_AUDIO_CONNECTED -> "CONNECTED"
        BluetoothHeadset.STATE_AUDIO_CONNECTING -> "CONNECTING"
        BluetoothHeadset.STATE_AUDIO_DISCONNECTED -> "DISCONNECTED"
        else -> s.toString()
    }

    // ---- media session (watch play/pause) ----------------------------------------------

    private fun setupSession() {
        if (!settings.mediaTriggerEnabled && !settings.volumeTriggerEnabled) {
            session?.release()
            session = null
            return
        }
        if (session != null) return
        val s = MediaSession(this, "TapNote")
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val ev = if (Build.VERSION.SDK_INT >= 33)
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                else @Suppress("DEPRECATION") mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                if (ev == null) return false
                val name = KeyEvent.keyCodeToString(ev.keyCode)
                EventLog.add("MEDIA button $name action=${ev.action} repeat=${ev.repeatCount}")
                if (ev.action == KeyEvent.ACTION_DOWN && ev.repeatCount == 0 && ev.keyCode in TOGGLE_KEYS) {
                    toggle(TriggerSource.WATCH_MEDIA, "watch play/pause ($name)")
                }
                return true
            }
        })
        s.setMediaButtonBroadcastReceiver(ComponentName(this, MediaButtonReceiver::class.java))
        s.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "TapNote")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Press play/pause on your watch to record")
                .build()
        )
        // Volume keys go to the "playing" session, also with the screen off. Taking them over
        // with a virtual volume lets TapNote see a double press; single presses are passed on.
        if (settings.volumeTriggerEnabled) s.setPlaybackToRemote(volumeProvider)
        setPlayback(s, false)
        s.isActive = true
        session = s
        claimMediaButtons()
    }

    private val volumeProvider = object : android.media.VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
        override fun onAdjustVolume(direction: Int) {
            if (direction != 0) main.post { onVolumePress(direction) }
        }
    }
    private var volPresses = 0
    private var volDirection = 0
    private var volMixed = false
    private val volFlush = Runnable {
        val n = volPresses
        val mixed = volMixed
        volPresses = 0
        volMixed = false
        // Only two presses of the same key count, which keeps pocket bumps from triggering.
        if (n == 2 && !mixed) {
            toggle(TriggerSource.VOLUME, "volume double-press")
        } else {
            // Not a double press: behave like a normal volume key.
            val am = getSystemService(AudioManager::class.java)
            val stream = if (RecorderBus.busy) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
            val ui = if (getSystemService(PowerManager::class.java).isInteractive) AudioManager.FLAG_SHOW_UI else 0
            repeat(n) { am.adjustStreamVolume(stream, volDirection, ui) }
        }
    }

    // During the recording call Android sends volume keys to the call volume, not to the
    // session, so a double press is seen as two quick call-volume changes instead.
    private var savedCallVolume = -1
    private var ignoreVolumeUntil = 0L
    private var lastCallVolumeEvent = 0L
    private var callVolPresses = 0
    private val callVolFlush = Runnable {
        val n = callVolPresses
        callVolPresses = 0
        if (n == 2 && RecorderBus.state.value is RecorderState.Recording) toggle(TriggerSource.VOLUME, "volume double-press (in call)")
    }

    private val callVolumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!settings.volumeTriggerEnabled || RecorderBus.state.value !is RecorderState.Recording) return
            val stream = i.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
            if (stream != AudioManager.STREAM_VOICE_CALL && stream != STREAM_BLUETOOTH_SCO) return
            val now = SystemClock.elapsedRealtime()
            // Our own reset, or the same press reported again for the Bluetooth alias stream.
            if (now < ignoreVolumeUntil || now - lastCallVolumeEvent < 80) return
            lastCallVolumeEvent = now
            callVolPresses++
            main.removeCallbacks(callVolFlush)
            main.postDelayed(callVolFlush, VOLUME_BURST_MS)
        }
    }

    /** Puts the call volume mid-range so both volume keys change it (and so get noticed). */
    private fun prepareCallVolume() {
        if (!settings.volumeTriggerEnabled) return
        val am = getSystemService(AudioManager::class.java)
        val s = AudioManager.STREAM_VOICE_CALL
        savedCallVolume = am.getStreamVolume(s)
        val mid = (am.getStreamMinVolume(s) + am.getStreamMaxVolume(s)) / 2
        ignoreVolumeUntil = SystemClock.elapsedRealtime() + 300
        runCatching { am.setStreamVolume(s, mid, 0) }
    }

    private fun restoreCallVolume() {
        if (savedCallVolume < 0) return
        ignoreVolumeUntil = SystemClock.elapsedRealtime() + 300
        runCatching { getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_VOICE_CALL, savedCallVolume, 0) }
        savedCallVolume = -1
    }

    /** Counts presses in a burst; the burst ends after a short pause. A held key repeats, so it never counts as 2. */
    private fun onVolumePress(direction: Int) {
        if (volPresses > 0 && direction != volDirection) volMixed = true
        volPresses++
        volDirection = direction
        main.removeCallbacks(volFlush)
        main.postDelayed(volFlush, VOLUME_BURST_MS)
    }

    private fun setPlayback(s: MediaSession, playing: Boolean) {
        // The volume trigger needs the session to count as playing all the time.
        val active = playing || settings.volumeTriggerEnabled
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
                .setState(if (active) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, 0, 1f)
                .build()
        )
    }

    /**
     * Android sends media buttons to the app that played audio most recently. Play half a
     * second of silence so play/pause on the watch comes to TapNote until another app plays.
     */
    private fun claimMediaButtons() {
        val s = session ?: return
        if (RecorderBus.busy) return
        setPlayback(s, true)
        Thread {
            runCatching {
                val rate = 16000
                val samples = rate / 2
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder().setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(samples * 2)
                    .build()
                track.write(ShortArray(samples), 0, samples)
                track.play()
                Thread.sleep(600)
                track.stop()
                track.release()
            }
            main.post {
                if (!RecorderBus.busy) session?.let { setPlayback(it, false) }
                EventLog.add("MEDIA claimed play/pause for TapNote")
            }
        }.start()
    }

    private fun formatDuration(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}

/** Seconds of watch audio inspected for silence, and the peak below which it counts as silent. */
private const val SILENCE_CHECK_S = 8
private const val SILENCE_PEAK = 100

// Hidden-API names of the system's volume-changed broadcast (stable since Android 1).
private const val VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"
private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
private const val STREAM_BLUETOOTH_SCO = 6

/** Pause after the last volume press that ends a burst of presses. */
private const val VOLUME_BURST_MS = 450L

private val TOGGLE_KEYS = setOf(
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_HEADSETHOOK,
)
