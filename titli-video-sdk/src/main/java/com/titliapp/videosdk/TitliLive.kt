package com.titliapp.videosdk

import org.json.JSONObject

/** `CALL` (1:1 call, publishes microphone and camera) or `VIEWER` (live stream, subscribe-only). */
enum class TitliCallMode { CALL, VIEWER }

/** Viewer mode (Live Streamers Pool) constants. */
object TitliLive {
    /** LiveKit data topic carrying live events. */
    const val TOPIC: String = "titli.live"

    /** Identity of the relayed host in a live room (`ls_<id>`). */
    const val HOST_IDENTITY: String = "ls_host"
}

/**
 * Who sent a chat line or a gift. [role] is `host`, `viewer` or `partner` (your own users), or null.
 * [endUserId] is present only for your own end users.
 */
data class TitliLiveSender(val name: String, val role: String?, val endUserId: String? = null)

/** The gift of a [TitliLiveEvent.Gift]: play [animationUrl] (or show [iconUrl]) [count] times. */
data class TitliLiveGift(
    val giftId: String,
    val name: String,
    val iconUrl: String?,
    val count: Int,
    @Deprecated("Removed: it is not read from any message and is always 0. Do not use.")
    val coins: Int = 0,
    /** The gift's animation, when the message or the gift list set on `call.gifts` has one. */
    val animationUrl: String? = null,
)

/**
 * One event from a live (LiveKit data, topic `titli.live`, JSON). Collect [TitliCall.liveEvents] or override
 * [TitliCallListener.onLiveEvent]. Unknown types and malformed messages are dropped by [parse], never thrown.
 * In a 1:1 call only [Gift] arrives (a gift your user sent to the host), so the app can play its animation.
 */
sealed class TitliLiveEvent(
    /** The wire type: `chat`, `gift`, `host_away`, `host_back`, `viewers`, `ended` or `kicked`. */
    val type: String,
) {
    /** A chat line. [at] is as sent by the server (ISO string or epoch), or null. */
    data class Chat(val id: String, val at: String?, val from: TitliLiveSender, val text: String) : TitliLiveEvent("chat")

    /**
     * Someone sent the host a gift ("name sent N x Gift"). In a 1:1 call it is the gift this device's user sent
     * (`from.role == "partner"`, no name).
     */
    data class Gift(val id: String?, val at: String?, val from: TitliLiveSender, val gift: TitliLiveGift) : TitliLiveEvent("gift")

    /** The host stepped away. Cleared by [HostBack]. */
    object HostAway : TitliLiveEvent("host_away")

    object HostBack : TitliLiveEvent("host_back")

    /** The live's viewer count. */
    data class Viewers(val viewers: Int) : TitliLiveEvent("viewers")

    /** The live ended. The SDK shows the end message and leaves a moment later. */
    data class Ended(val reason: String?) : TitliLiveEvent("ended")

    /** This viewer was removed from the live. The SDK leaves a moment later. */
    data class Kicked(val reason: String?) : TitliLiveEvent("kicked")

    companion object {
        /** Parses one data message (UTF-8 JSON). Returns null for malformed JSON or an unknown type. */
        @JvmStatic
        fun parse(data: ByteArray): TitliLiveEvent? = parse(String(data, Charsets.UTF_8))

        @JvmStatic
        fun parse(json: String): TitliLiveEvent? {
            val o = try {
                JSONObject(json)
            } catch (_: Exception) {
                return null
            }
            return try {
                when (o.optString("type")) {
                    "chat" -> {
                        val text = o.optString("text")
                        if (text.isEmpty()) null else Chat(o.optString("id"), atOf(o), senderOf(o.opt("from")), text)
                    }
                    "gift" -> {
                        val g = o.optJSONObject("gift") ?: return null
                        Gift(
                            id = if (o.isNull("id")) null else o.optString("id"),
                            at = atOf(o),
                            from = senderOf(o.opt("from")),
                            gift = TitliLiveGift(
                                giftId = textOf(g, "gift_id", "giftId") ?: "",
                                name = textOf(g, "name") ?: "",
                                iconUrl = textOf(g, "icon_url", "iconUrl"),
                                count = g.optInt("count", 1).coerceAtLeast(1),
                                animationUrl = textOf(g, "animation_url", "animationUrl"),
                            ),
                        )
                    }
                    "host_away" -> HostAway
                    "host_back" -> HostBack
                    "viewers" -> Viewers(o.optInt("count", o.optInt("viewers", 0)).coerceAtLeast(0))
                    "ended" -> Ended(reasonOf(o))
                    "kicked" -> Kicked(reasonOf(o))
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun atOf(o: JSONObject): String? = if (o.has("at") && !o.isNull("at")) o.opt("at")?.toString() else null

        private fun reasonOf(o: JSONObject): String? = if (o.isNull("reason")) null else o.optString("reason").takeIf { it.isNotEmpty() }

        private fun senderOf(v: Any?): TitliLiveSender = when (v) {
            is String -> TitliLiveSender(v, null)
            is JSONObject -> TitliLiveSender(
                if (v.isNull("name")) "" else v.optString("name"),
                if (v.isNull("role")) null else v.optString("role").takeIf { it.isNotEmpty() },
                textOf(v, "end_user_id", "endUserId"),
            )
            else -> TitliLiveSender("", null)
        }

        /** The first of [keys] that holds a non-blank string (or a number), else null. */
        private fun textOf(o: JSONObject, vararg keys: String): String? {
            for (k in keys) {
                if (!o.has(k) || o.isNull(k)) continue
                val s = o.opt(k)?.toString()
                if (!s.isNullOrBlank()) return s
            }
            return null
        }
    }
}
