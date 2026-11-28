package com.titliapp.videosdk

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import org.json.JSONObject

/**
 * An incoming call invitation, parsed from a push (FCM data message) or a Titli Chat `call.invite` event.
 *
 * Titli Chat and the Video SDK share one push format, so one `FirebaseMessagingService` routes both:
 * ```
 * { "titli_chat": "1", "kind": "call_invite", "cid": "...", "seq": "42", "sender": "u_1",
 *   "title": "Asha", "body": "Incoming video call", "invitation_id": "inv_...",
 *   "data": "{\"type\":\"video\",\"call_id\":\"6a1f...\"}" }
 * ```
 * Put the Video SDK `call_id` and `type` in the `call.invite` `data`. On Answer: accept the invitation in chat
 * (`call.accept`), ask YOUR backend for a token for [callId], then show `TitliCallScreen(url, token)`.
 */
data class TitliIncomingCall(
    /** Chat invitation id (`invitation_id`), for `call.accept` / `call.reject`. */
    val invitationId: String,
    /** Video SDK call id from the invite `data` (`call_id`). */
    val callId: String?,
    val isVideo: Boolean = true,
    /** Who is calling (push `title`, or the chat event's inviter). */
    val callerName: String,
    val callerId: String? = null,
    /** Chat conversation id and sequence, for routing back to the chat. */
    val cid: String? = null,
    val seq: String? = null,
    /** The rest of the invite `data`. */
    val data: Map<String, String> = emptyMap(),
) {
    /** Stable notification id for this invitation. */
    val notificationId: Int get() = 0x7171 xor invitationId.hashCode()

    fun toIntentExtras(intent: Intent): Intent = intent
        .putExtra(EXTRA_INVITATION_ID, invitationId)
        .putExtra(EXTRA_CALL_ID, callId)
        .putExtra(EXTRA_IS_VIDEO, isVideo)
        .putExtra(EXTRA_CALLER_NAME, callerName)
        .putExtra(EXTRA_CALLER_ID, callerId)
        .putExtra(EXTRA_CID, cid)
        .putExtra(EXTRA_SEQ, seq)
        .putExtra(EXTRA_DATA, JSONObject(data as Map<*, *>).toString())

    companion object {
        /** Intent actions delivered to the activity you pass to [TitliIncomingCallNotifier.show]. */
        const val ACTION_INCOMING = "com.titliapp.videosdk.action.INCOMING_CALL"
        const val ACTION_ANSWER = "com.titliapp.videosdk.action.ANSWER_CALL"
        const val ACTION_DECLINE = "com.titliapp.videosdk.action.DECLINE_CALL"

        private const val EXTRA_INVITATION_ID = "titli_invitation_id"
        private const val EXTRA_CALL_ID = "titli_call_id"
        private const val EXTRA_IS_VIDEO = "titli_is_video"
        private const val EXTRA_CALLER_NAME = "titli_caller_name"
        private const val EXTRA_CALLER_ID = "titli_caller_id"
        private const val EXTRA_CID = "titli_cid"
        private const val EXTRA_SEQ = "titli_seq"
        private const val EXTRA_DATA = "titli_data"

        /**
         * Parses an FCM data payload (`RemoteMessage.data`). Returns null when it is not a Titli call invite (for
         * example a chat message push), so you can fall through to your other handlers.
         */
        @JvmStatic
        fun fromPush(payload: Map<String, String>): TitliIncomingCall? {
            if (payload["titli_chat"] == null || payload["kind"] != "call_invite") return null
            val inv = payload["invitation_id"]?.takeIf { it.isNotEmpty() } ?: return null
            val data = parseData(payload["data"])
            return TitliIncomingCall(
                invitationId = inv,
                callId = data["call_id"] ?: payload["call_id"],
                isVideo = (data["type"] ?: payload["call_type"] ?: "video") != "audio",
                callerName = payload["title"] ?: payload["sender"] ?: "Incoming call",
                callerId = payload["sender"],
                cid = payload["cid"],
                seq = payload["seq"],
                data = data,
            )
        }

        /** Parses a chat `call.invite` event's data (`{invitation_id, inviter, invitees, data, expires_at}`). */
        @JvmStatic
        fun fromChatEvent(event: JSONObject, callerName: String? = null): TitliIncomingCall? {
            val inv = event.optString("invitation_id").takeIf { it.isNotEmpty() } ?: return null
            val inviterObj = event.optJSONObject("inviter")
            val inviter = inviterObj?.optString("id") ?: event.optString("inviter").takeIf { it.isNotEmpty() }
            val data = parseData(event.opt("data")?.toString())
            return TitliIncomingCall(
                invitationId = inv,
                callId = data["call_id"],
                isVideo = (data["type"] ?: "video") != "audio",
                callerName = callerName ?: inviterObj?.optString("name")?.takeIf { it.isNotEmpty() } ?: inviter ?: "Incoming call",
                callerId = inviter,
                cid = event.optString("cid").takeIf { it.isNotEmpty() },
                data = data,
            )
        }

        /** Reads the invitation back from an intent built by [TitliIncomingCallNotifier]. */
        @JvmStatic
        fun fromIntent(intent: Intent?): TitliIncomingCall? {
            val inv = intent?.getStringExtra(EXTRA_INVITATION_ID) ?: return null
            return TitliIncomingCall(
                invitationId = inv,
                callId = intent.getStringExtra(EXTRA_CALL_ID),
                isVideo = intent.getBooleanExtra(EXTRA_IS_VIDEO, true),
                callerName = intent.getStringExtra(EXTRA_CALLER_NAME) ?: "",
                callerId = intent.getStringExtra(EXTRA_CALLER_ID),
                cid = intent.getStringExtra(EXTRA_CID),
                seq = intent.getStringExtra(EXTRA_SEQ),
                data = parseData(intent.getStringExtra(EXTRA_DATA)),
            )
        }

        private fun parseData(raw: String?): Map<String, String> {
            if (raw.isNullOrBlank()) return emptyMap()
            return runCatching {
                val o = JSONObject(raw)
                o.keys().asSequence().associateWith { o.opt(it)?.toString() ?: "" }
            }.getOrDefault(emptyMap())
        }
    }
}

/**
 * Rings for an [TitliIncomingCall]: a high-priority call-style notification with Answer / Decline and a full-screen
 * intent (shown over the lock screen when the app holds `USE_FULL_SCREEN_INTENT`; otherwise a heads-up notification).
 *
 * All three actions open [activity] with action [TitliIncomingCall.ACTION_INCOMING], [TitliIncomingCall.ACTION_ANSWER]
 * or [TitliIncomingCall.ACTION_DECLINE]; read the invite with [TitliIncomingCall.fromIntent] and call [cancel].
 *
 * Add to YOUR app manifest if you want full-screen ringing on the lock screen (Google Play allows it for calling apps):
 * `<uses-permission android:name="android.permission.USE_FULL_SCREEN_INTENT" />`
 */
object TitliIncomingCallNotifier {
    const val CHANNEL_ID = "titli_video_sdk_incoming"

    @JvmStatic
    @JvmOverloads
    fun show(context: Context, invite: TitliIncomingCall, activity: Class<out Activity>, timeoutMs: Long = 30_000L) {
        ensureChannel(context)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        fun pi(action: String, req: Int) = PendingIntent.getActivity(
            context, invite.notificationId + req,
            invite.toIntentExtras(Intent(context, activity).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)),
            flags,
        )
        val incoming = pi(TitliIncomingCall.ACTION_INCOMING, 0)
        val caller = Person.Builder().setName(invite.callerName).setImportant(true).build()
        val answer = pi(TitliIncomingCall.ACTION_ANSWER, 1)
        val decline = pi(TitliIncomingCall.ACTION_DECLINE, 2)
        val b = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.titli_ic_call)
            .setContentTitle(invite.callerName)
            .setContentText(context.getString(if (invite.isVideo) R.string.titli_incoming_video else R.string.titli_incoming_audio))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setTimeoutAfter(timeoutMs)
            .setContentIntent(incoming)
        // Android 12+ rejects CallStyle unless the full-screen intent is allowed (Android 14: the user/Play grants
        // USE_FULL_SCREEN_INTENT). Without it we post a heads-up notification with Answer / Decline buttons.
        val n = if (canUseFullScreen(context)) {
            b.setFullScreenIntent(incoming, true)
                .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, decline, answer).setIsVideo(invite.isVideo))
                .build()
        } else {
            b.addAction(R.drawable.titli_ic_call_end, context.getString(R.string.titli_decline), decline)
                .addAction(R.drawable.titli_ic_call, context.getString(R.string.titli_answer), answer)
                .build()
        }
        try {
            NotificationManagerCompat.from(context).notify(invite.notificationId, n)
        } catch (e: SecurityException) {
            android.util.Log.w("TitliVideoSDK", "Incoming-call notification needs POST_NOTIFICATIONS", e)
        }
    }

    /** True when this app may show a full-screen incoming-call UI over the lock screen. */
    @JvmStatic
    fun canUseFullScreen(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 34) return context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        return context.packageManager.checkPermission("android.permission.USE_FULL_SCREEN_INTENT", context.packageName) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Stops ringing (answered, declined, or the chat said `call.cancelled` / `call.timeout`). */
    @JvmStatic
    fun cancel(context: Context, invite: TitliIncomingCall) {
        NotificationManagerCompat.from(context).cancel(invite.notificationId)
    }

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.titli_incoming_channel), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                enableVibration(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            },
        )
    }
}
