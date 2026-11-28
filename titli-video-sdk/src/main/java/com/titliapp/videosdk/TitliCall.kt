package com.titliapp.videosdk

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.LiveKit
import io.livekit.android.RoomOptions
import io.livekit.android.events.DisconnectReason
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import io.livekit.android.room.participant.RemoteParticipant
import io.livekit.android.room.participant.VideoTrackPublishDefaults
import io.livekit.android.room.track.CameraPosition
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.LocalVideoTrackOptions
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoCaptureParameter
import io.livekit.android.room.track.VideoEncoding
import io.livekit.android.room.track.VideoTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * One call on this device. Create it with [TitliCall.join].
 *
 * Durations shown here are for display only. Billing is measured on the Titli servers from the media server's own
 * join and leave events; nothing the app reports changes the bill.
 */
class TitliCall private constructor(
    private val appContext: Context,
    /** The underlying LiveKit room, for advanced use. */
    val room: Room,
    val options: TitliCallOptions,
    val tokenInfo: TitliTokenInfo,
) {
    companion object {
        private const val TAG = "TitliVideoSDK"
        const val VERSION: String = BuildConfig.SDK_VERSION

        /**
         * Joins the call. [url] (`livekit_url`) and [token] come from YOUR backend, which gets them from
         * `POST /v1/calls/{call_id}/tokens`. Never put your API key in the app.
         *
         * Ask for RECORD_AUDIO (and CAMERA for video) before calling this, or use the prebuilt
         * `TitliCallScreen(url, token, options)` which asks for you. Missing permissions do not fail the join: the
         * microphone/camera stay off and [TitliCallEvent.Error] with [TitliError.PermissionDenied] is reported.
         *
         * Viewer mode (Live Streamers Pool): pass a viewer token from `POST /v1/live-streams/:ref/join`. It is detected
         * from the token (`video.canPublish == false`) or forced with `options.mode = TitliCallMode.VIEWER`. Nothing is
         * published, no permission is needed, no foreground service runs, and live events arrive through
         * [TitliCall.liveEvents] and [TitliCallListener.onLiveEvent].
         *
         * Gifts: [TitliCall.gifts] holds the gift list from your backend and your send handler (see [TitliGifts]).
         *
         * @throws TitliException with [TitliError.InvalidToken], [TitliError.TokenExpired] or
         * [TitliError.ConnectionFailed].
         */
        @JvmStatic
        @JvmOverloads
        suspend fun join(
            context: Context,
            url: String,
            token: String,
            options: TitliCallOptions = TitliCallOptions(),
            listener: TitliCallListener? = null,
        ): TitliCall = withContext(Dispatchers.Main.immediate) {
            val info = TitliTokenInfo.parse(token)
            if (info.isExpired) throw TitliException(TitliError.TokenExpired)
            val viewer = options.mode == TitliCallMode.VIEWER || (options.mode == null && !info.canPublish)
            if (viewer) return@withContext joinViewer(context, url, token, options, listener, info)
            val audioOnly = options.audioOnly || !info.canPublishCamera
            val requested = options.quality
            val effective = effectiveQuality(requested, info.maxQuality)
            val position = if (options.frontCamera) CameraPosition.FRONT else CameraPosition.BACK
            val room = LiveKit.create(
                appContext = context.applicationContext,
                options = RoomOptions(
                    adaptiveStream = true,
                    dynacast = true,
                    videoTrackCaptureDefaults = captureOptions(effective, position),
                    videoTrackPublishDefaults = publishDefaults(effective),
                ),
            )
            val speaker = options.speakerOn ?: !audioOnly
            room.audioSwitchHandler?.preferredDeviceList = preferredDevices(speaker)
            val call = TitliCall(context.applicationContext, room, options.copy(audioOnly = audioOnly), info)
            call._quality.value = effective
            call._requestedQuality = requested
            call._speakerOn.value = speaker
            listener?.let { call.addListener(it) }
            call.listen()
            try {
                room.connect(url.trim(), token.trim())
            } catch (e: Throwable) {
                call.finish(TitliCallEndReason.FAILED_TO_CONNECT, null)
                call.release()
                val err = TitliError.ConnectionFailed(e.message ?: "Could not connect")
                throw TitliException(err, e)
            }
            call.setState(TitliCallState.CONNECTED)
            call.applySpeaker()
            call.startLocalMedia()
            call.refreshParticipants(emitDiff = true)
            if (options.foregroundService) TitliCallService.start(context.applicationContext, call)
            call
        }

        private suspend fun joinViewer(
            context: Context,
            url: String,
            token: String,
            options: TitliCallOptions,
            listener: TitliCallListener?,
            info: TitliTokenInfo,
        ): TitliCall {
            val room = LiveKit.create(
                appContext = context.applicationContext,
                options = RoomOptions(adaptiveStream = true, dynacast = true),
            )
            val speaker = options.speakerOn ?: true
            room.audioSwitchHandler?.preferredDeviceList = preferredDevices(speaker)
            val call = TitliCall(
                context.applicationContext,
                room,
                options.copy(audioOnly = false, startWithMicrophone = false, startWithCamera = false, foregroundService = false, mode = TitliCallMode.VIEWER),
                info,
            )
            call._speakerOn.value = speaker
            listener?.let { call.addListener(it) }
            call.listen()
            try {
                room.connect(url.trim(), token.trim())
            } catch (e: Throwable) {
                call.finish(TitliCallEndReason.FAILED_TO_CONNECT, null)
                call.release()
                throw TitliException(TitliError.ConnectionFailed(e.message ?: "Could not connect"), e)
            }
            call.setState(TitliCallState.CONNECTED)
            call.applySpeaker()
            call.refreshParticipants(emitDiff = true)
            return call
        }

        internal fun effectiveQuality(requested: TitliVideoQuality, max: TitliVideoQuality): TitliVideoQuality =
            if (requested == TitliVideoQuality.AUTO || requested.height > max.height) max else requested

        private fun captureOptions(q: TitliVideoQuality, position: CameraPosition): LocalVideoTrackOptions {
            val (w, h) = when (q) {
                TitliVideoQuality.LOW -> 640 to 360
                TitliVideoQuality.MEDIUM -> 960 to 540
                TitliVideoQuality.FULL -> 1920 to 1080
                else -> 1280 to 720
            }
            return LocalVideoTrackOptions(position = position, captureParams = VideoCaptureParameter(w, h, 30))
        }

        private fun publishDefaults(q: TitliVideoQuality): VideoTrackPublishDefaults {
            val bitrate = when (q) {
                TitliVideoQuality.LOW -> 500_000
                TitliVideoQuality.MEDIUM -> 900_000
                TitliVideoQuality.FULL -> 3_000_000
                else -> 1_700_000
            }
            return VideoTrackPublishDefaults(videoEncoding = VideoEncoding(bitrate, 30), simulcast = true)
        }

        private fun preferredDevices(speaker: Boolean): List<Class<out AudioDevice>> = if (speaker) {
            listOf(AudioDevice.BluetoothHeadset::class.java, AudioDevice.WiredHeadset::class.java, AudioDevice.Speakerphone::class.java, AudioDevice.Earpiece::class.java)
        } else {
            listOf(AudioDevice.BluetoothHeadset::class.java, AudioDevice.WiredHeadset::class.java, AudioDevice.Earpiece::class.java, AudioDevice.Speakerphone::class.java)
        }

        private fun roleOf(metadata: String?): String? = try {
            metadata?.takeIf { it.isNotBlank() }?.let { JSONObject(it).optString("role").takeIf { r -> r.isNotBlank() } }
        } catch (_: Exception) {
            null
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<TitliCallListener>()

    private val _state = MutableStateFlow(TitliCallState.CONNECTING)
    private val _participants = MutableStateFlow<List<TitliParticipant>>(emptyList())
    private val _mic = MutableStateFlow(false)
    private val _camera = MutableStateFlow(false)
    private val _speakerOn = MutableStateFlow(true)
    private val _quality = MutableStateFlow(TitliVideoQuality.HIGH)
    private var _requestedQuality = TitliVideoQuality.AUTO
    private val _localVideo = MutableStateFlow<VideoTrack?>(null)
    private val _duration = MutableStateFlow(0L)
    private val _endReason = MutableStateFlow<TitliCallEndReason?>(null)
    private val _serverReason = MutableStateFlow<String?>(null)
    private val _events = MutableSharedFlow<TitliCallEvent>(extraBufferCapacity = 64)

    val state: StateFlow<TitliCallState> = _state.asStateFlow()
    /** The other people in the call. */
    val participants: StateFlow<List<TitliParticipant>> = _participants.asStateFlow()
    val isMicrophoneEnabled: StateFlow<Boolean> = _mic.asStateFlow()
    val isCameraEnabled: StateFlow<Boolean> = _camera.asStateFlow()
    val isSpeakerOn: StateFlow<Boolean> = _speakerOn.asStateFlow()
    /** True for audio calls (the token allows only the microphone) or when joined with `audioOnly`. */
    val isAudioOnly: Boolean get() = options.audioOnly
    /** The quality in use: the requested one, capped by [maxQuality]. */
    val quality: StateFlow<TitliVideoQuality> = _quality.asStateFlow()
    /** The server's cap for this account, from the token. */
    val maxQuality: TitliVideoQuality get() = tokenInfo.maxQuality
    /** This device's `end_user_id`. */
    val identity: String get() = tokenInfo.identity
    /** Self view. */
    val localVideoTrack: StateFlow<VideoTrack?> = _localVideo.asStateFlow()
    /** Seconds since another participant first joined. Display only. */
    val duration: StateFlow<Long> = _duration.asStateFlow()
    val endReason: StateFlow<TitliCallEndReason?> = _endReason.asStateFlow()
    /** The server's `end_reason` when it publishes one in the room metadata, else null. */
    val serverReason: StateFlow<String?> = _serverReason.asStateFlow()
    val events: SharedFlow<TitliCallEvent> = _events.asSharedFlow()

    /** True in viewer mode (live stream, subscribe-only): nothing is published and no permission is needed. */
    val isViewer: Boolean get() = options.mode == TitliCallMode.VIEWER

    /**
     * Quick mode: the call id (`TitliVideo.startCall`, `joinCall`, `liveHosts.startCall`) or the stream ref
     * (`liveStreams.watch`). Share it with the other person to let them `joinCall(callId)`. Null for a call joined
     * with [join] and a token from your backend.
     */
    var callId: String? = null
        internal set

    private val _liveEvents = MutableSharedFlow<TitliLiveEvent>(extraBufferCapacity = 64)
    private val _liveHost = MutableStateFlow<TitliParticipant?>(null)
    private val _liveViewers = MutableStateFlow<Int?>(null)
    private val _liveHostAway = MutableStateFlow(false)
    private val _liveChat = MutableStateFlow<List<TitliLiveEvent.Chat>>(emptyList())
    private val _liveEnd = MutableStateFlow<TitliLiveEvent?>(null)
    private var forcedReason: TitliCallEndReason? = null

    /**
     * Viewer mode: every live event (chat, gift, host away/back, viewers, ended, kicked). In a 1:1 call only
     * [TitliLiveEvent.Gift] arrives: the gift this device's user sent, so the app can play its animation.
     */
    val liveEvents: SharedFlow<TitliLiveEvent> = _liveEvents.asSharedFlow()
    /** Viewer mode: the relayed host (`ls_host`) with her video track, or null until she is in the room. */
    val liveHost: StateFlow<TitliParticipant?> = _liveHost.asStateFlow()
    /** Viewer mode: viewer count from the last `viewers` event, or null. */
    val liveViewers: StateFlow<Int?> = _liveViewers.asStateFlow()
    /** Viewer mode: true between `host_away` and `host_back`. */
    val liveHostAway: StateFlow<Boolean> = _liveHostAway.asStateFlow()
    /** Viewer mode: the most recent chat lines, oldest first (at most 50). */
    val liveChat: StateFlow<List<TitliLiveEvent.Chat>> = _liveChat.asStateFlow()
    /** Viewer mode: the [TitliLiveEvent.Ended] or [TitliLiveEvent.Kicked] that ended the live, or null. */
    val liveEnd: StateFlow<TitliLiveEvent?> = _liveEnd.asStateFlow()

    /**
     * Gifts for this call or live: the gift list from your backend, your send handler, and [TitliGifts.send].
     * Filled from [TitliCallOptions.giftCatalog] and [TitliCallOptions.onSendGift] when they are set.
     */
    val gifts: TitliGifts = TitliGifts().also { g ->
        options.giftCatalog?.let { g.setCatalog(it) }
        options.onSendGift?.let { g.sendHandler = it }
        options.onGiftsReloadNeeded?.let { g.onGiftsReloadNeeded = it }
    }

    private var connectedAtMs: Long? = null
    private var ticker: Job? = null
    private var leaving = false
    private var released = false
    private var position = if (options.frontCamera) CameraPosition.FRONT else CameraPosition.BACK

    fun addListener(listener: TitliCallListener) { listeners += listener }
    fun removeListener(listener: TitliCallListener) { listeners -= listener }

    private fun emit(event: TitliCallEvent) {
        _events.tryEmit(event)
        val dispatch = Runnable {
            for (l in listeners) {
                when (event) {
                    is TitliCallEvent.ParticipantJoined -> l.onParticipantJoined(event.participant)
                    is TitliCallEvent.ParticipantLeft -> l.onParticipantLeft(event.participant)
                    is TitliCallEvent.ConnectionStateChanged -> l.onConnectionStateChanged(event.state)
                    TitliCallEvent.Reconnecting -> l.onReconnecting()
                    TitliCallEvent.Reconnected -> l.onReconnected()
                    is TitliCallEvent.CallEnded -> l.onCallEnded(event.reason, event.serverReason)
                    is TitliCallEvent.Error -> l.onError(event.error)
                }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) dispatch.run() else main.post(dispatch)
    }

    private fun setState(s: TitliCallState) {
        if (_state.value == s || _state.value == TitliCallState.ENDED) return
        _state.value = s
        emit(TitliCallEvent.ConnectionStateChanged(s))
    }

    private fun listen() {
        scope.launch {
            room.events.events.collect { e ->
                when (e) {
                    is RoomEvent.Reconnecting -> { setState(TitliCallState.RECONNECTING); emit(TitliCallEvent.Reconnecting) }
                    is RoomEvent.Reconnected -> { setState(TitliCallState.CONNECTED); emit(TitliCallEvent.Reconnected) }
                    is RoomEvent.ParticipantConnected,
                    is RoomEvent.ParticipantDisconnected,
                    is RoomEvent.TrackSubscribed,
                    is RoomEvent.TrackUnsubscribed,
                    is RoomEvent.TrackMuted,
                    is RoomEvent.TrackUnmuted,
                    is RoomEvent.TrackPublished,
                    is RoomEvent.TrackUnpublished,
                    is RoomEvent.ParticipantMetadataChanged,
                    is RoomEvent.ParticipantNameChanged -> refreshParticipants(emitDiff = true)
                    is RoomEvent.RoomMetadataChanged -> readServerReason()
                    is RoomEvent.Disconnected -> {
                        readServerReason()
                        finish(mapReason(e.reason), _serverReason.value)
                    }
                    is RoomEvent.DataReceived -> if (e.topic == TitliLive.TOPIC) onLiveData(e.data)
                    else -> Unit
                }
            }
        }
    }

    private fun onLiveData(data: ByteArray) {
        if (_state.value == TitliCallState.ENDED) return
        val parsed = TitliLiveEvent.parse(data) ?: return
        // A 1:1 call carries only the gift the user sent; every other live event belongs to viewer mode.
        if (!isViewer && parsed !is TitliLiveEvent.Gift) return
        val ev: TitliLiveEvent = if (parsed is TitliLiveEvent.Gift) fillGift(parsed) else parsed
        when (ev) {
            is TitliLiveEvent.Chat -> _liveChat.value = (_liveChat.value + ev).takeLast(50)
            is TitliLiveEvent.Viewers -> _liveViewers.value = ev.viewers
            TitliLiveEvent.HostAway -> _liveHostAway.value = true
            TitliLiveEvent.HostBack -> _liveHostAway.value = false
            is TitliLiveEvent.Ended, is TitliLiveEvent.Kicked -> {
                if (_liveEnd.value != null) return
                _liveEnd.value = ev
                val reason = if (ev is TitliLiveEvent.Kicked) TitliCallEndReason.REMOVED else TitliCallEndReason.ENDED_BY_SERVER
                scope.launch {
                    delay(3000)
                    leaveWith(reason)
                }
            }
            // In a 1:1 call the gift event is always this device's user's: a send that was pending is confirmed.
            is TitliLiveEvent.Gift -> if (!isViewer) gifts.onOwnGiftEvent(ev.gift.giftId)
        }
        _liveEvents.tryEmit(ev)
        val dispatch = Runnable { for (l in listeners) l.onLiveEvent(ev) }
        if (Looper.myLooper() == Looper.getMainLooper()) dispatch.run() else main.post(dispatch)
    }

    /** Stream gifts carry no animation: what a gift event lacks is taken from the gift list set on [gifts]. */
    private fun fillGift(e: TitliLiveEvent.Gift): TitliLiveEvent.Gift {
        val g = e.gift
        if (g.animationUrl != null && g.iconUrl != null && g.name.isNotEmpty()) return e
        val known = gifts.find(g.giftId) ?: return e
        return e.copy(
            gift = g.copy(
                name = g.name.ifEmpty { known.name },
                iconUrl = g.iconUrl ?: known.iconUrl,
                animationUrl = g.animationUrl ?: known.animationUrl,
            ),
        )
    }

    private suspend fun leaveWith(reason: TitliCallEndReason) {
        if (_state.value == TitliCallState.ENDED) return
        forcedReason = reason
        room.disconnect()
        finish(reason, _serverReason.value)
    }

    /** Viewer mode: the relayed host (`ls_host`), falling back to any participant with video. */
    private fun findLiveHost(): TitliParticipant? {
        val all = room.remoteParticipants.values
        val p = all.firstOrNull { it.identity?.value == TitliLive.HOST_IDENTITY }
            ?: all.firstOrNull { it.videoTrackPublications.isNotEmpty() }
            ?: return null
        val base = toParticipant(p)
        if (base.videoTrack != null) return base.copy(isHost = true)
        val track = p.videoTrackPublications
            .firstOrNull { (pub, t) -> pub.subscribed && !pub.muted && t is VideoTrack }
            ?.second as? VideoTrack
        return base.copy(isHost = true, isCameraEnabled = track != null, videoTrack = track)
    }

    private fun readServerReason() {
        val m = room.metadata ?: return
        try {
            JSONObject(m).optString("end_reason").takeIf { it.isNotBlank() }?.let { _serverReason.value = it }
        } catch (_: Exception) { }
    }

    private fun mapReason(r: DisconnectReason?): TitliCallEndReason {
        forcedReason?.let { return it }
        if (leaving) return TitliCallEndReason.HUNG_UP
        return when (r) {
            DisconnectReason.CLIENT_INITIATED -> TitliCallEndReason.HUNG_UP
            DisconnectReason.ROOM_DELETED, DisconnectReason.SERVER_SHUTDOWN, DisconnectReason.ROOM_CLOSED -> TitliCallEndReason.ENDED_BY_SERVER
            DisconnectReason.PARTICIPANT_REMOVED -> TitliCallEndReason.REMOVED
            DisconnectReason.DUPLICATE_IDENTITY -> TitliCallEndReason.JOINED_ELSEWHERE
            DisconnectReason.JOIN_FAILURE -> TitliCallEndReason.FAILED_TO_CONNECT
            else -> TitliCallEndReason.CONNECTION_LOST
        }
    }

    private fun toParticipant(p: RemoteParticipant): TitliParticipant {
        val camPub = p.getTrackPublication(Track.Source.CAMERA)
        val track = camPub?.takeIf { it.subscribed && !it.muted }?.track as? VideoTrack
        return TitliParticipant(
            identity = p.identity?.value ?: "",
            name = p.name?.takeIf { it.isNotBlank() } ?: p.identity?.value ?: "",
            isHost = roleOf(p.metadata) == "host",
            isMicrophoneEnabled = p.isMicrophoneEnabled,
            isCameraEnabled = track != null,
            videoTrack = track,
        )
    }

    private fun refreshParticipants(emitDiff: Boolean) {
        val before = _participants.value
        val now = room.remoteParticipants.values.map(::toParticipant)
        _participants.value = now
        if (isViewer) _liveHost.value = findLiveHost()
        refreshLocal()
        if (emitDiff) {
            val oldIds = before.map { it.identity }.toSet()
            val newIds = now.map { it.identity }.toSet()
            now.filter { it.identity !in oldIds }.forEach { emit(TitliCallEvent.ParticipantJoined(it)) }
            before.filter { it.identity !in newIds }.forEach { emit(TitliCallEvent.ParticipantLeft(it)) }
        }
        if (now.isNotEmpty() && connectedAtMs == null) {
            connectedAtMs = System.currentTimeMillis()
            ticker = scope.launch {
                while (isActive) {
                    connectedAtMs?.let { _duration.value = (System.currentTimeMillis() - it) / 1000 }
                    delay(500)
                }
            }
        }
    }

    private fun refreshLocal() {
        val lp = room.localParticipant
        _mic.value = lp.isMicrophoneEnabled
        _camera.value = lp.isCameraEnabled
        _localVideo.value = lp.getTrackPublication(Track.Source.CAMERA)?.track as? VideoTrack
    }

    private fun hasPermission(p: String) = ContextCompat.checkSelfPermission(appContext, p) == PackageManager.PERMISSION_GRANTED

    private suspend fun startLocalMedia() {
        if (options.startWithMicrophone) setMicrophoneEnabled(true)
        if (!isAudioOnly && options.startWithCamera) setCameraEnabled(true)
    }

    private fun finish(reason: TitliCallEndReason, serverReason: String?) {
        if (_state.value == TitliCallState.ENDED) return
        ticker?.cancel()
        connectedAtMs?.let { _duration.value = (System.currentTimeMillis() - it) / 1000 }
        _endReason.value = reason
        gifts.markEnded()
        _state.value = TitliCallState.ENDED
        emit(TitliCallEvent.ConnectionStateChanged(TitliCallState.ENDED))
        emit(TitliCallEvent.CallEnded(reason, serverReason))
        TitliCallService.stop(appContext)
    }

    /** Turns the microphone on or off. Reports [TitliError.PermissionDenied] when RECORD_AUDIO is missing. */
    suspend fun setMicrophoneEnabled(enabled: Boolean) {
        if (isViewer) return // viewers never publish
        if (enabled && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
            emit(TitliCallEvent.Error(TitliError.PermissionDenied(TitliMediaKind.MICROPHONE)))
            return
        }
        try {
            room.localParticipant.setMicrophoneEnabled(enabled)
        } catch (e: Throwable) {
            Log.w(TAG, "microphone", e)
            emit(TitliCallEvent.Error(TitliError.MediaFailed(e.message ?: "Microphone failed")))
        }
        refreshLocal()
    }

    suspend fun toggleMicrophone() = setMicrophoneEnabled(!_mic.value)

    /** Turns the camera on or off. Audio-only calls report [TitliError.AudioOnly]. */
    suspend fun setCameraEnabled(enabled: Boolean) {
        if (isViewer) return // viewers never publish
        if (enabled && isAudioOnly) {
            emit(TitliCallEvent.Error(TitliError.AudioOnly))
            return
        }
        if (enabled && !hasPermission(Manifest.permission.CAMERA)) {
            emit(TitliCallEvent.Error(TitliError.PermissionDenied(TitliMediaKind.CAMERA)))
            return
        }
        try {
            room.videoTrackCaptureDefaults = captureOptions(_quality.value, position)
            room.localParticipant.setCameraEnabled(enabled)
        } catch (e: Throwable) {
            Log.w(TAG, "camera", e)
            emit(TitliCallEvent.Error(TitliError.MediaFailed(e.message ?: "Camera failed")))
        }
        refreshLocal()
        TitliCallService.update(appContext, this)
    }

    suspend fun toggleCamera() = setCameraEnabled(!_camera.value)

    /** Switches between the front and back camera. */
    fun switchCamera() {
        val track = _localVideo.value as? LocalVideoTrack ?: return
        position = if (position == CameraPosition.FRONT) CameraPosition.BACK else CameraPosition.FRONT
        try {
            track.switchCamera(position = position)
        } catch (e: Throwable) {
            emit(TitliCallEvent.Error(TitliError.MediaFailed(e.message ?: "Could not switch camera")))
        }
    }

    /** True when the front camera is in use (the self view is mirrored). */
    val isFrontCamera: Boolean get() = position == CameraPosition.FRONT

    /** Loudspeaker (true) or earpiece (false). A connected headset or Bluetooth device still wins. */
    fun setSpeakerOn(on: Boolean) {
        _speakerOn.value = on
        applySpeaker()
    }

    fun toggleSpeaker() = setSpeakerOn(!_speakerOn.value)

    private fun applySpeaker() {
        val h = room.audioSwitchHandler ?: return
        val on = _speakerOn.value
        h.preferredDeviceList = preferredDevices(on)
        val devices = h.availableAudioDevices
        val external = devices.firstOrNull { it is AudioDevice.BluetoothHeadset || it is AudioDevice.WiredHeadset }
        val target = external ?: devices.firstOrNull { if (on) it is AudioDevice.Speakerphone else it is AudioDevice.Earpiece }
        target?.let { h.selectDevice(it) }
    }

    /**
     * Sets the video quality. The value is capped by [maxQuality] (the server's limit for your account).
     * When the camera is on it is restarted at the new quality.
     */
    suspend fun setQuality(quality: TitliVideoQuality) {
        _requestedQuality = quality
        val eff = effectiveQuality(quality, maxQuality)
        if (eff == _quality.value) return
        _quality.value = eff
        room.videoTrackCaptureDefaults = captureOptions(eff, position)
        room.videoTrackPublishDefaults = publishDefaults(eff)
        if (_camera.value) {
            try {
                room.localParticipant.setCameraEnabled(false)
                room.localParticipant.setCameraEnabled(true)
            } catch (e: Throwable) {
                emit(TitliCallEvent.Error(TitliError.MediaFailed(e.message ?: "Could not change quality")))
            }
            refreshLocal()
        }
    }

    /**
     * Leaves the call. Your backend should also call `POST /v1/calls/{id}/end` when the call is over for everyone; the
     * server ends it by itself 30 s after the last participant leaves.
     */
    suspend fun leave() {
        if (_state.value == TitliCallState.ENDED) return
        leaving = true
        room.disconnect()
        finish(TitliCallEndReason.HUNG_UP, null)
    }

    /** Leaves (if needed) and frees the media engine. Call when the call UI is gone. */
    fun release() {
        if (released) return
        released = true
        if (_state.value != TitliCallState.ENDED) {
            leaving = true
            room.disconnect()
            finish(TitliCallEndReason.HUNG_UP, null)
        }
        TitliCallService.stop(appContext)
        scope.cancel()
        room.release()
    }

    internal fun durationSeconds(): Long = _duration.value
    internal val notificationTitle: String get() = options.notificationTitle ?: _participants.value.firstOrNull()?.name ?: "Call"
}
