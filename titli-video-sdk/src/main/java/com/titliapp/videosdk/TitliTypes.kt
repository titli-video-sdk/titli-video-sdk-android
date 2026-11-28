package com.titliapp.videosdk

import io.livekit.android.room.track.VideoTrack

/** Where a call is in its life. */
enum class TitliCallState { CONNECTING, CONNECTED, RECONNECTING, ENDED }

/** Why a call ended. */
enum class TitliCallEndReason {
    /** This device called [TitliCall.leave]. */
    HUNG_UP,

    /**
     * The server closed the call: your backend called `POST /v1/calls/{id}/end`, the account balance reached zero,
     * the call hit its maximum duration, or an operator ended it (kill switch / forced end). Billing is final when this
     * arrives. The exact reason is in the `call.ended` webhook and `GET /v1/calls/{id}` (`end_reason`).
     */
    ENDED_BY_SERVER,

    /** Your backend removed this participant (`POST /v1/calls/{id}/participants/{end_user_id}/remove`). */
    REMOVED,

    /** The same `end_user_id` joined the call from another device. */
    JOINED_ELSEWHERE,

    /** The network dropped and could not be restored. */
    CONNECTION_LOST,

    /** The first connection attempt failed (bad or expired token, no network). */
    FAILED_TO_CONNECT,
}

/**
 * Video quality. The server caps it per account (`max_video_resolution` in the token); [AUTO] uses that cap and any other
 * value is lowered to it.
 */
enum class TitliVideoQuality(val label: String, val height: Int) {
    AUTO("auto", 0),
    LOW("360p", 360),
    MEDIUM("540p", 540),
    HIGH("720p", 720),
    FULL("1080p", 1080);

    companion object {
        /** Parses "360p" | "540p" | "720p" | "1080p"; anything else is null. */
        fun fromLabel(label: String?): TitliVideoQuality? = entries.firstOrNull { it != AUTO && it.label.equals(label, ignoreCase = true) }
    }
}

/** Microphone or camera, for [TitliError.PermissionDenied]. */
enum class TitliMediaKind { MICROPHONE, CAMERA }

/** Errors reported by [TitliCall.join] (thrown as [TitliException]) and through [TitliCallEvent.Error]. */
sealed class TitliError(val message: String) {
    object InvalidToken : TitliError("The call token is not valid.")
    object TokenExpired : TitliError("The call token has expired. Ask your server for a new one.")
    class PermissionDenied(val kind: TitliMediaKind) : TitliError("${kind.name.lowercase()} permission was not granted.")
    class ConnectionFailed(message: String) : TitliError(message)
    object AudioOnly : TitliError("This is an audio call; the camera cannot be turned on.")
    class MediaFailed(message: String) : TitliError(message)

    override fun toString(): String = "TitliError.${this::class.simpleName}($message)"
}

class TitliException(val error: TitliError, cause: Throwable? = null) : Exception(error.message, cause)

/** A person in the call other than this device. */
data class TitliParticipant(
    /** The `end_user_id` your backend used when it minted this participant's token. */
    val identity: String,
    val name: String,
    /** True when the token was minted with `role: "host"`. */
    val isHost: Boolean,
    val isMicrophoneEnabled: Boolean,
    val isCameraEnabled: Boolean,
    /** The remote camera track, or null when the camera is off or the call is audio-only. Render with `TitliVideoView`. */
    val videoTrack: VideoTrack?,
)

/** Everything that can happen during a call. Collect [TitliCall.events] or use a [TitliCallListener]. */
sealed class TitliCallEvent {
    data class ParticipantJoined(val participant: TitliParticipant) : TitliCallEvent()
    data class ParticipantLeft(val participant: TitliParticipant) : TitliCallEvent()
    data class ConnectionStateChanged(val state: TitliCallState) : TitliCallEvent()
    object Reconnecting : TitliCallEvent()
    object Reconnected : TitliCallEvent()
    data class CallEnded(val reason: TitliCallEndReason, val serverReason: String?) : TitliCallEvent()
    data class Error(val error: TitliError) : TitliCallEvent()
}

/** Java-friendly listener. Every method has an empty default. Called on the main thread. */
interface TitliCallListener {
    fun onParticipantJoined(participant: TitliParticipant) {}
    fun onParticipantLeft(participant: TitliParticipant) {}
    fun onConnectionStateChanged(state: TitliCallState) {}
    fun onReconnecting() {}
    fun onReconnected() {}
    fun onCallEnded(reason: TitliCallEndReason, serverReason: String?) {}
    fun onError(error: TitliError) {}
    /** Viewer mode: chat, gift, host away/back, viewers, ended, kicked. 1:1 calls: gift only (the gift your user sent). */
    fun onLiveEvent(event: TitliLiveEvent) {}
}

/** Options for [TitliCall.join]. */
data class TitliCallOptions(
    /** Join without camera. Forced on when the token only allows the microphone (audio calls). */
    val audioOnly: Boolean = false,
    val startWithMicrophone: Boolean = true,
    val startWithCamera: Boolean = true,
    val frontCamera: Boolean = true,
    /** Loudspeaker (true) or earpiece (false). Null = loudspeaker for video calls, earpiece for audio calls. */
    val speakerOn: Boolean? = null,
    val quality: TitliVideoQuality = TitliVideoQuality.AUTO,
    /** Keep the call alive in the background with an ongoing notification ([TitliCallService]). */
    val foregroundService: Boolean = true,
    /** Title of the ongoing-call notification, for example the other person's name. */
    val notificationTitle: String? = null,
    /**
     * [TitliCallMode.VIEWER] joins a live stream subscribe-only: no permission needed, nothing published, no self
     * view, no foreground service. [TitliCallMode.CALL] forces call mode. Null (default): viewer when the token
     * cannot publish (`video.canPublish == false`), else call.
     */
    val mode: TitliCallMode? = null,
    /** The gift list from YOUR backend (`TitliGiftCatalog.parse(json)`), set on `call.gifts` at join. Null = none yet. */
    val giftCatalog: TitliGiftCatalog? = null,
    /** Your backend call that sends one gift, set as `call.gifts.sendHandler` at join. Null = no gift button. */
    val onSendGift: TitliGiftSender? = null,
    /**
     * Called after a send failed because the gift is gone or its price changed: fetch the gift list again from your
     * backend and call `call.gifts.setCatalog`. Set as `call.gifts.onGiftsReloadNeeded` at join.
     */
    val onGiftsReloadNeeded: ((TitliGiftException) -> Unit)? = null,
)
