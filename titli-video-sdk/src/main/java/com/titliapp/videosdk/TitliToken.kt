package com.titliapp.videosdk

import android.util.Base64
import org.json.JSONObject

/**
 * What the SDK reads from the join token (a LiveKit JWT minted by the Titli API). The signature is not checked here;
 * the media server does that. Used to pick the quality cap and to detect audio-only calls.
 */
data class TitliTokenInfo(
    val identity: String,
    val name: String?,
    val role: String?,
    val maxQuality: TitliVideoQuality,
    val canPublishCamera: Boolean,
    /** Expiry in epoch seconds, or null. */
    val expiresAt: Long?,
    /** LiveKit grant `video.canPublish` (false for a live-stream viewer token). */
    val canPublish: Boolean = true,
    /** LiveKit grant `video.canPublishData`. */
    val canPublishData: Boolean = true,
) {
    companion object {
        /** Parses [token]; throws [TitliException] with [TitliError.InvalidToken] when it is not a JWT. */
        fun parse(token: String): TitliTokenInfo {
            val parts = token.trim().split('.')
            if (parts.size != 3) throw TitliException(TitliError.InvalidToken)
            val payload = try {
                JSONObject(String(Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP), Charsets.UTF_8))
            } catch (e: Exception) {
                throw TitliException(TitliError.InvalidToken, e)
            }
            val meta = payload.optString("metadata").takeIf { it.isNotBlank() }?.let {
                try { JSONObject(it) } catch (_: Exception) { null }
            }
            val grant = payload.optJSONObject("video")
            val sources = grant?.optJSONArray("canPublishSources")
            val camera = if (sources == null) {
                grant?.optBoolean("canPublish", true) ?: true
            } else {
                (0 until sources.length()).any { sources.optString(it).equals("camera", ignoreCase = true) }
            }
            return TitliTokenInfo(
                identity = payload.optString("sub"),
                name = payload.optString("name").takeIf { it.isNotBlank() },
                role = meta?.optString("role")?.takeIf { it.isNotBlank() },
                maxQuality = TitliVideoQuality.fromLabel(meta?.optString("max_video_resolution")) ?: TitliVideoQuality.HIGH,
                canPublishCamera = camera,
                expiresAt = if (payload.has("exp")) payload.optLong("exp") else null,
                canPublish = grant?.optBoolean("canPublish", true) ?: true,
                canPublishData = grant?.optBoolean("canPublishData", true) ?: true,
            )
        }

        /**
         * True when [token] is a subscribe-only viewer token (`video.canPublish == false`), as minted by
         * `POST /v1/live-streams/:ref/join`. False for anything that is not a JWT.
         */
        @JvmStatic
        fun isViewerToken(token: String): Boolean = try {
            !parse(token).canPublish
        } catch (_: Exception) {
            false
        }
    }

    val isExpired: Boolean get() = expiresAt != null && expiresAt * 1000 < System.currentTimeMillis()
}
