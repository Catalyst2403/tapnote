package com.tapnote.call

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import com.tapnote.trigger.EventLog

/**
 * Experimental "call mode" for the watch mic. The Halo only opens its microphone during a
 * phone call, so TapNote places a self-managed call (like a VoIP app) while recording.
 * The watch sees an active call and, hopefully, accepts the call audio link.
 */
object CallBridge {
    private const val ACCOUNT_ID = "tapnote-recorder"

    @Volatile var connection: TapNoteConnection? = null
        internal set

    /** Called when the watch (or system) ends the call: treated as Stop. */
    @Volatile var onRemoteEnd: (() -> Unit)? = null

    /** Set by AudioRouter while it waits for the watch, to learn that the call went away. */
    @Volatile var setupListener: (() -> Unit)? = null

    /** Set by AudioRouter while it waits for the user to tap Answer on the watch. */
    @Volatile var answerListener: (() -> Unit)? = null

    val answered get() = connection?.state == Connection.STATE_ACTIVE

    fun handle(ctx: Context) =
        PhoneAccountHandle(ComponentName(ctx, TapNoteConnectionService::class.java), ACCOUNT_ID)

    private fun register(ctx: Context) {
        val tm = ctx.getSystemService(TelecomManager::class.java)
        tm.registerPhoneAccount(
            PhoneAccount.builder(handle(ctx), "TapNote")
                .setCapabilities(PhoneAccount.CAPABILITY_SELF_MANAGED)
                .setSupportedUriSchemes(listOf(PhoneAccount.SCHEME_SIP))
                .build()
        )
    }

    /** Places the call. Returns false if Android refused. */
    fun start(ctx: Context): Boolean = runCatching {
        register(ctx)
        val tm = ctx.getSystemService(TelecomManager::class.java)
        val h = handle(ctx)
        if (!tm.isOutgoingCallPermitted(h)) {
            EventLog.add("CALL not permitted right now (another call active?)")
            return false
        }
        tm.placeCall(
            Uri.fromParts(PhoneAccount.SCHEME_SIP, "tapnote-recording", null),
            Bundle().apply { putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, h) },
        )
        EventLog.add("CALL placed")
        true
    }.getOrElse {
        EventLog.add("CALL placeCall failed: ${it.javaClass.simpleName}: ${it.message?.take(120)}")
        false
    }

    /**
     * Rings the watch with an incoming TapNote call. The Halo opens its mic when the user
     * answers a call on the watch itself, which phone-initiated audio never achieved.
     */
    fun startIncoming(ctx: Context): Boolean = runCatching {
        register(ctx)
        val tm = ctx.getSystemService(TelecomManager::class.java)
        val h = handle(ctx)
        if (!tm.isIncomingCallPermitted(h)) {
            EventLog.add("CALL incoming not permitted right now (another call active?)")
            return false
        }
        tm.addNewIncomingCall(h, Bundle().apply {
            putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                Uri.fromParts(PhoneAccount.SCHEME_SIP, "tapnote-recording", null))
        })
        EventLog.add("CALL ringing the watch")
        true
    }.getOrElse {
        EventLog.add("CALL addNewIncomingCall failed: ${it.javaClass.simpleName}: ${it.message?.take(120)}")
        false
    }

    /** Answers TapNote's ringing call from the phone side (auto-answer). */
    fun answerLocally(): Boolean {
        val c = connection ?: return false
        if (c.state != Connection.STATE_RINGING) return false
        EventLog.add("CALL auto-answering from the phone")
        c.autoAnswered = true
        c.onAnswer()
        return true
    }

    fun routeToBluetooth() {
        connection?.routeToWatch("retry")
    }

    /** Ends the call from our side (recording stopped). */
    fun end() {
        val c = connection ?: return
        connection = null
        c.setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        c.destroy()
        EventLog.add("CALL ended by TapNote")
        setupListener?.invoke()
    }
}

class TapNoteConnectionService : ConnectionService() {
    override fun onCreateOutgoingConnection(account: PhoneAccountHandle?, request: ConnectionRequest): Connection {
        val c = TapNoteConnection()
        c.connectionProperties = Connection.PROPERTY_SELF_MANAGED
        c.audioModeIsVoip = true
        c.setAddress(request.address, TelecomManager.PRESENTATION_ALLOWED)
        c.setCallerDisplayName("TapNote recording", TelecomManager.PRESENTATION_ALLOWED)
        // Go through "dialing" first, like a real outgoing call: the watch sees call setup
        // and then an answered call, which is when it switches its microphone on.
        c.setDialing()
        CallBridge.connection = c
        EventLog.add("CALL dialing")
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (CallBridge.connection === c) {
                c.setActive()
                EventLog.add("CALL active")
                c.ensureOnWatch("call connected")
            }
        }, DIAL_MS)
        return c
    }

    override fun onCreateIncomingConnection(account: PhoneAccountHandle?, request: ConnectionRequest): Connection {
        val c = TapNoteConnection()
        c.connectionProperties = Connection.PROPERTY_SELF_MANAGED
        c.audioModeIsVoip = true
        c.setAddress(Uri.fromParts(PhoneAccount.SCHEME_SIP, "tapnote-recording", null), TelecomManager.PRESENTATION_ALLOWED)
        c.setCallerDisplayName("TapNote: answer to record", TelecomManager.PRESENTATION_ALLOWED)
        c.setRinging()
        CallBridge.connection = c
        EventLog.add("CALL ringing (waiting for Answer on the watch)")
        return c
    }

    override fun onCreateIncomingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        EventLog.add("CALL incoming creation failed (Telecom refused)")
    }

    override fun onCreateOutgoingConnectionFailed(account: PhoneAccountHandle?, request: ConnectionRequest?) {
        EventLog.add("CALL creation failed (Telecom refused)")
    }
}

private const val DIAL_MS = 1500L

class TapNoteConnection : Connection() {
    private var watch: android.bluetooth.BluetoothDevice? = null
    private var btEndpoint: android.telecom.CallEndpoint? = null
    private var lastRequest = 0L
    private var requests = 0
    private var route = -1
    /** Answered by TapNote, not the watch: the watch drops its ring audio, so reclaim it fast. */
    var autoAnswered = false

    @Deprecated("Deprecated in Java")
    override fun onCallAudioStateChanged(state: CallAudioState) {
        state.supportedBluetoothDevices.firstOrNull()?.let { watch = it }
        if (state.route != route) EventLog.add("CALL audio route=${CallAudioState.audioRouteToString(state.route)}")
        route = state.route
    }

    /** Asks for the watch only if the call isn't already there (re-routing makes the Halo drop audio). */
    fun ensureOnWatch(why: String) {
        if (route != CallAudioState.ROUTE_BLUETOOTH) routeToWatch(why)
    }

    override fun onShowIncomingCallUi() {
        EventLog.add("CALL waiting for Answer (watch or notification)")
    }

    override fun onAnswer() {
        EventLog.add("CALL answered")
        setActive()
        CallBridge.answerListener?.invoke()
        // Answering on the watch normally moves audio there by itself; nudge once if not.
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (CallBridge.connection === this && route != CallAudioState.ROUTE_BLUETOOTH) routeToWatch("not on watch after answer")
        }, 3000) // reclaiming sooner makes the Halo drop its audio again
    }

    override fun onAnswer(videoState: Int) = onAnswer()

    override fun onAvailableCallEndpointsChanged(endpoints: List<android.telecom.CallEndpoint>) {
        btEndpoint = endpoints.firstOrNull { it.endpointType == android.telecom.CallEndpoint.TYPE_BLUETOOTH }
        EventLog.add("CALL endpoints: ${endpoints.joinToString { it.endpointName.toString() }}")
    }

    override fun onCallEndpointChanged(endpoint: android.telecom.CallEndpoint) {
        EventLog.add("CALL endpoint now ${endpoint.endpointName}")
    }

    /**
     * Ask Telecom to use the watch, naming it explicitly. Rate-limited: Telecom may fall back
     * to the earpiece while the watch negotiates, and fighting it aborts the watch's audio.
     */
    fun routeToWatch(why: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (state != STATE_ACTIVE || requests >= 4 || now - lastRequest < 2500) return
        lastRequest = now
        requests++
        val ep = btEndpoint
        if (android.os.Build.VERSION.SDK_INT >= 34 && ep != null) {
            requestCallEndpointChange(ep, java.util.concurrent.Executors.newSingleThreadExecutor(),
                object : android.os.OutcomeReceiver<Void, android.telecom.CallEndpointException> {
                    override fun onResult(r: Void?) { EventLog.add("CALL switched to ${ep.endpointName}") }
                    override fun onError(e: android.telecom.CallEndpointException) { EventLog.add("CALL switch failed: ${e.code}") }
                })
            EventLog.add("CALL requesting watch endpoint ($why)")
        } else {
            val d = watch
            @Suppress("DEPRECATION")
            if (d != null) requestBluetoothAudio(d) else setAudioRoute(CallAudioState.ROUTE_BLUETOOTH)
            EventLog.add("CALL requesting Bluetooth audio ($why, device=${d != null})")
        }
    }

    override fun onDisconnect() = remoteEnd("disconnect")
    override fun onAbort() = remoteEnd("abort")
    override fun onReject() = remoteEnd("reject")

    private fun remoteEnd(why: String) {
        EventLog.add("CALL ended by watch/system ($why)")
        setDisconnected(DisconnectCause(DisconnectCause.REMOTE))
        destroy()
        if (CallBridge.connection === this) {
            CallBridge.connection = null
            CallBridge.setupListener?.invoke()
            CallBridge.onRemoteEnd?.invoke()
        }
    }
}
