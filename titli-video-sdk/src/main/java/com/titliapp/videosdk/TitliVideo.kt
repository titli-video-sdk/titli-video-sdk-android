package com.titliapp.videosdk

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

/** Audio or video, for Quick-mode calls. */
enum class TitliCallType(val wire: String) { AUDIO("audio"), VIDEO("video") }

/** The role a call token is minted for: `USER` (the payer side, default) or `HOST`. */
enum class TitliCallRole(val wire: String) { USER("user"), HOST("host") }

/**
 * What the project allows (`GET /v1/client/config`). The typed fields are read from [raw], which holds the whole answer.
 */
data class TitliClientConfig(
    val appId: String?,
    val projectName: String?,
    val livekitUrl: String?,
    val audio: Boolean,
    val video: Boolean,
    val maxParticipants: Int?,
    /** Longest Quick-mode call, in seconds, or null when not capped. */
    val maxCallSeconds: Int?,
    /** Minutes one user may use per day, or null when not capped. */
    val userDailyMinutes: Int?,
    /** Minutes this user has left today, or null when not capped. */
    val userMinutesLeftToday: Int?,
    val liveHosts: Boolean,
    val liveStreams: Boolean,
    val gifts: Boolean,
    val chat: Boolean,
    val userId: String?,
    val raw: JSONObject,
) {
    companion object {
        @JvmStatic
        fun fromJson(o: JSONObject): TitliClientConfig {
            val p = o.optJSONObject("project")
            val f = o.optJSONObject("features")
            val q = o.optJSONObject("quick")
            val pr = o.optJSONObject("products")
            fun JSONObject?.int(k: String): Int? = this?.takeIf { it.has(k) && !it.isNull(k) }?.optDouble(k)?.takeIf { it.isFinite() }?.toInt()
            fun JSONObject?.str(k: String): String? = this?.takeIf { it.has(k) && !it.isNull(k) }?.optString(k)?.takeIf { it.isNotBlank() }
            return TitliClientConfig(
                appId = p.str("app_id"),
                projectName = p.str("name"),
                livekitUrl = o.str("livekit_url"),
                audio = f?.optBoolean("audio", true) ?: true,
                video = f?.optBoolean("video", true) ?: true,
                maxParticipants = f.int("max_participants"),
                maxCallSeconds = q.int("max_call_seconds"),
                userDailyMinutes = q.int("user_daily_minutes"),
                userMinutesLeftToday = q.int("user_minutes_left_today"),
                liveHosts = pr?.optBoolean("live_hosts", false) ?: false,
                liveStreams = pr?.optBoolean("live_streams", false) ?: false,
                gifts = pr?.optBoolean("gifts", false) ?: false,
                chat = pr?.optBoolean("chat", false) ?: false,
                userId = o.str("user_id"),
                raw = o,
            )
        }
    }
}

/**
 * Quick mode: make calls with only the App Key (`tak_…`, console → Projects → Quick mode). No backend needed.
 *
 * ```kotlin
 * TitliVideo.init(context, appKey = "tak_…", userId = "user-42", userName = "Asha")
 * val call = TitliVideo.startCall(type = TitliCallType.VIDEO)   // share call.callId with the other person
 * // the other person:
 * val call = TitliVideo.joinCall(callId)
 * setContent { TitliCallScreen(call = call, onClose = { finish() }) }
 * ```
 *
 * The App Key is publishable, not a secret: it reaches only the client routes (`/v1/client/...`), it is bound to your package name
 * and signing certificate (a deterrent, not a lock: a determined attacker can copy both), and it is fenced by the
 * project's Quick-mode spend and usage caps. For strict control use Secure mode: your backend mints tokens with its
 * API key and the app joins with [TitliCall.join]. Both modes work side by side.
 *
 * Every function throws [TitliVideoException]; show its `userMessage` to your user.
 */
object TitliVideo {
    /** The production API. DEV: `https://dev-api-videosdk.titliapp.com`. */
    const val DEFAULT_API_BASE: String = "https://api-videosdk.titliapp.com"

    internal const val PREFS = "titli_quick"
    internal const val PREF_DEVICE_ID = "device_id"

    @Volatile private var appContext: Context? = null
    @Volatile internal var client: TitliQuickClient? = null
    internal val bg: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }

    /**
     * Sets the App Key and the signed-in user. Call it once (for example in `Application.onCreate`) and again with
     * [setUser] when the user changes. Fills `X-Titli-App` (package name) and `X-Titli-App-Cert` (SHA-256 of the
     * signing certificate) from the app itself.
     *
     * @param userId your own user id: 1 to 128 of letters, digits and `_ . : @ -`.
     * @param userName shown to the other person (sent with the call token).
     * @param apiBase the API, default [DEFAULT_API_BASE].
     * @param deviceId a stable id for this install; by default a random UUID kept in SharedPreferences.
     */
    @JvmStatic
    @JvmOverloads
    fun init(
        context: Context,
        appKey: String,
        userId: String,
        userName: String? = null,
        apiBase: String = DEFAULT_API_BASE,
        deviceId: String? = null,
    ) {
        require(appKey.isNotBlank()) { "appKey is required (tak_…, console → Projects → Quick mode)" }
        checkUserId(userId)
        val ctx = context.applicationContext ?: context
        appContext = ctx
        val identity = QuickIdentity(
            appKey = appKey.trim(),
            userId = userId,
            userName = userName?.takeIf { it.isNotBlank() },
            app = ctx.packageName,
            appCert = TitliAppInfo.signingCertSha256(ctx),
            deviceId = deviceId?.takeIf { it.isNotBlank() } ?: TitliAppInfo.deviceId(ctx),
            sdk = "android/${BuildConfig.SDK_VERSION}",
        )
        client = TitliQuickClient(identity, apiBase)
    }

    /** True after [init]. */
    @JvmStatic
    val isInitialized: Boolean get() = client != null

    /** The signed-in user, or null before [init]. */
    @JvmStatic
    val userId: String? get() = client?.identity?.userId

    @JvmStatic
    val userName: String? get() = client?.identity?.userName

    /** The App Key set with [init], or null. */
    @JvmStatic
    val appKey: String? get() = client?.identity?.appKey

    @JvmStatic
    val apiBase: String? get() = client?.apiBase

    /** This install's device id (`X-Titli-Device`), or null before [init]. */
    @JvmStatic
    val deviceId: String? get() = client?.identity?.deviceId

    /** Switches the signed-in user (sign-in, sign-out, account switch). Calls already connected are not changed. */
    @JvmStatic
    @JvmOverloads
    fun setUser(userId: String, userName: String? = null) {
        val c = requireClient()
        checkUserId(userId)
        c.identity = c.identity.copy(userId = userId, userName = userName?.takeIf { it.isNotBlank() })
    }

    /** What the project allows and how many Quick-mode minutes this user has left today. */
    @JvmStatic
    suspend fun config(): TitliClientConfig = TitliClientConfig.fromJson(requireClient().get("/v1/client/config"))

    /**
     * Creates a call and joins it as the caller (role `user`, the payer). Returns the connected call; share
     * [TitliCall.callId] with the other person (your push, your chat, or Titli Chat calls) so they can [joinCall].
     * Ask for RECORD_AUDIO (and CAMERA for video) first, as with [TitliCall.join].
     */
    @JvmStatic
    @JvmOverloads
    suspend fun startCall(
        type: TitliCallType = TitliCallType.VIDEO,
        options: TitliCallOptions = TitliCallOptions(),
        listener: TitliCallListener? = null,
        maxDurationSeconds: Int? = null,
        metadata: JSONObject? = null,
    ): TitliCall {
        val created = calls.create(type, maxDurationSeconds, metadata)
        val id = created.optString("id").ifBlank { created.optString("call_id") }
        if (id.isBlank()) throw TitliVideoException(TitliVideoException.INVALID_RESPONSE, message = "The call was created but its id is missing.")
        return joinCall(id, TitliCallRole.USER, options, listener)
    }

    /** Joins an existing call (for example one whose `callId` someone shared with this user). */
    @JvmStatic
    @JvmOverloads
    suspend fun joinCall(
        callId: String,
        role: TitliCallRole = TitliCallRole.USER,
        options: TitliCallOptions = TitliCallOptions(),
        listener: TitliCallListener? = null,
    ): TitliCall {
        val t = calls.token(callId, role)
        val call = connect(t, options, listener)
        call.callId = callId
        return call
    }

    /** 1:1 calls between your own users. */
    @JvmStatic
    val calls: Calls = Calls()

    /** Calls with Titli hosts. */
    @JvmStatic
    val liveHosts: LiveHosts = LiveHosts()

    /** Watching live streams. */
    @JvmStatic
    val liveStreams: LiveStreams = LiveStreams()

    /** The gift list and this user's gift history. */
    @JvmStatic
    val gifts: Gifts = Gifts()

    class Calls internal constructor() {
        /** `POST /v1/client/calls`: creates a call paid by this user. Answer: the call (`id`, `room`, `type`, …). */
        @JvmOverloads
        suspend fun create(type: TitliCallType = TitliCallType.VIDEO, maxDurationSeconds: Int? = null, metadata: JSONObject? = null): JSONObject {
            val c = requireClient()
            val body = JSONObject().put("type", type.wire).put("payer_end_user_id", c.identity.userId)
            maxDurationSeconds?.let { body.put("max_duration_seconds", it) }
            metadata?.let { body.put("metadata", it) }
            return c.post("/v1/client/calls", body)
        }

        /** `POST /v1/client/calls/{id}/tokens` for this user. Answer: `{ token, livekit_url, call_id, identity, role, … }`. */
        @JvmOverloads
        suspend fun token(callId: String, role: TitliCallRole = TitliCallRole.USER, ttlSeconds: Int? = null): JSONObject {
            val c = requireClient()
            val body = c.withUser().put("role", role.wire)
            c.identity.userName?.let { body.put("name", it) }
            ttlSeconds?.let { body.put("ttl_seconds", it) }
            return c.post("/v1/client/calls/${seg(callId)}/tokens", body)
        }

        suspend fun get(callId: String): JSONObject = requireClient().get("/v1/client/calls/${seg(callId)}")

        /** Ends the call for everyone (the creator or a participant). */
        suspend fun end(callId: String): JSONObject = requireClient().post("/v1/client/calls/${seg(callId)}/end")

        /** Calls this user took part in, newest first: `{ data: [...], next_before }`. */
        @JvmOverloads
        suspend fun list(status: String? = null, limit: Int? = null, before: String? = null): JSONObject =
            requireClient().get("/v1/client/calls", mapOf("status" to status, "limit" to limit, "before" to before))

        /** The creator only. */
        suspend fun removeParticipant(callId: String, endUserId: String): JSONObject =
            requireClient().post("/v1/client/calls/${seg(callId)}/participants/${seg(endUserId)}/remove")

        /** The creator only. */
        suspend fun muteParticipant(callId: String, endUserId: String): JSONObject =
            requireClient().post("/v1/client/calls/${seg(callId)}/participants/${seg(endUserId)}/mute")
    }

    class LiveHosts internal constructor() {
        /** Hosts to call. [q] searches; [params] adds any other query parameter of `GET /v1/live-hosts/hosts`. */
        @JvmOverloads
        suspend fun hosts(q: String? = null, params: Map<String, Any?> = emptyMap()): JSONObject =
            requireClient().get("/v1/client/live-hosts/hosts", params + ("q" to q))

        suspend fun host(hostRef: String): JSONObject = requireClient().get("/v1/client/live-hosts/hosts/${seg(hostRef)}")

        @JvmOverloads
        suspend fun directHosts(q: String? = null, params: Map<String, Any?> = emptyMap()): JSONObject =
            requireClient().get("/v1/client/live-hosts/direct-hosts", params + ("q" to q))

        /**
         * `POST /v1/client/live-hosts/calls` only (no connect). Answer: `{ call_id, token, livekit_url, gifts, … }`.
         * @param listing `auto` (default) or `direct`.
         */
        @JvmOverloads
        suspend fun create(hostRef: String? = null, type: TitliCallType = TitliCallType.VIDEO, listing: String = "auto", maxCostPerMinute: Double? = null): JSONObject {
            val c = requireClient()
            val body = c.withUser().put("type", type.wire).put("listing", listing)
            hostRef?.let { body.put("host_ref", it) }
            c.identity.userName?.let { body.put("end_user_name", it.take(40)) }
            maxCostPerMinute?.let { body.put("max_cost_per_minute", it) }
            return c.post("/v1/client/live-hosts/calls", body)
        }

        /**
         * Creates a call with a host (any free host when [hostRef] is null) and connects. The gift button of the call
         * screen works without a send handler: the gift list and the sends go through Quick mode.
         */
        @JvmOverloads
        suspend fun startCall(
            hostRef: String? = null,
            type: TitliCallType = TitliCallType.VIDEO,
            listing: String = "auto",
            options: TitliCallOptions = TitliCallOptions(),
            listener: TitliCallListener? = null,
        ): TitliCall {
            val c = requireClient()
            val r = create(hostRef, type, listing)
            val id = r.optString("call_id").ifBlank { r.optString("id") }
            val brief = r.optJSONObject("gifts")
            val catalog = if (options.giftCatalog == null && brief?.optBoolean("enabled", false) == true) quickCatalog(c, "/v1/client/gifts") else null
            val path = "/v1/client/live-hosts/calls/${seg(id)}/gifts"
            val call = connect(r, withQuickGifts(c, options, catalog, path), listener)
            call.callId = id
            wireGiftReload(c, call, options, "/v1/client/gifts")
            return call
        }

        suspend fun get(callId: String): JSONObject = requireClient().get("/v1/client/live-hosts/calls/${seg(callId)}")

        suspend fun end(callId: String): JSONObject = requireClient().post("/v1/client/live-hosts/calls/${seg(callId)}/end")

        @JvmOverloads
        suspend fun list(params: Map<String, Any?> = emptyMap()): JSONObject = requireClient().get("/v1/client/live-hosts/calls", params)

        /**
         * Sends [count] of a gift to the host of the call. A new [clientRequestId] (UUID) is made when it is null; pass
         * the same one to repeat a send whose outcome you do not know. [expectedPrice] is the price of one gift you showed.
         */
        @JvmOverloads
        suspend fun sendGift(callId: String, giftId: String, count: Int = 1, clientRequestId: String? = null, expectedPrice: Double? = null): JSONObject =
            requireClient().post("/v1/client/live-hosts/calls/${seg(callId)}/gifts", giftBody(giftId, count, clientRequestId, expectedPrice))
    }

    class LiveStreams internal constructor() {
        /** Lives on now: `{ data: [...], paused, type }`. [type]: `audio`, `video` or null for all. */
        @JvmOverloads
        suspend fun list(type: String? = null, limit: Int? = null): JSONObject =
            requireClient().get("/v1/client/live-streams", mapOf("type" to type, "limit" to limit))

        /** The gift list for lives. */
        suspend fun gifts(): JSONObject = requireClient().get("/v1/client/live-streams/gifts")

        /** `POST /v1/client/live-streams/{ref}/join` only (no connect). Answer: `{ viewer_id, token, livekit_url, gifts, … }`. */
        @JvmOverloads
        suspend fun join(ref: String, name: String? = null): JSONObject {
            val c = requireClient()
            val body = c.withUser()
            (name ?: c.identity.userName)?.let { body.put("name", it) }
            return c.post("/v1/client/live-streams/${seg(ref)}/join", body)
        }

        /**
         * Joins the live as a viewer and connects (subscribe-only, no permission needed). `callId` of the result is
         * [ref]. The gift button works without a send handler.
         */
        @JvmOverloads
        suspend fun watch(
            ref: String,
            options: TitliCallOptions = TitliCallOptions(),
            listener: TitliCallListener? = null,
            name: String? = null,
        ): TitliCall {
            val c = requireClient()
            val r = join(ref, name)
            val brief = r.optJSONObject("gifts")
            val catalog = if (options.giftCatalog == null && brief?.optBoolean("enabled", false) == true) quickCatalog(c, "/v1/client/live-streams/gifts") else null
            val opts = withQuickGifts(c, options, catalog, "/v1/client/live-streams/${seg(ref)}/gifts").let { if (it.mode == null) it.copy(mode = TitliCallMode.VIEWER) else it }
            val call = connect(r, opts, listener)
            call.callId = ref
            wireGiftReload(c, call, options, "/v1/client/live-streams/gifts")
            return call
        }

        /** A fresh viewer token: `{ token, livekit_url, expires_at, … }`. */
        suspend fun token(ref: String): JSONObject {
            val c = requireClient()
            return c.post("/v1/client/live-streams/${seg(ref)}/token", c.withUser())
        }

        suspend fun leave(ref: String): JSONObject {
            val c = requireClient()
            return c.post("/v1/client/live-streams/${seg(ref)}/leave", c.withUser())
        }

        /** Recent comments; [after] continues from an earlier answer. */
        @JvmOverloads
        suspend fun comments(ref: String, after: String? = null): JSONObject =
            requireClient().get("/v1/client/live-streams/${seg(ref)}/comments", mapOf("after" to after))

        @JvmOverloads
        suspend fun comment(ref: String, text: String, clientId: String? = null): JSONObject {
            val c = requireClient()
            val body = c.withUser().put("text", text)
            clientId?.let { body.put("client_id", it) }
            return c.post("/v1/client/live-streams/${seg(ref)}/comments", body)
        }

        @JvmOverloads
        suspend fun sendGift(ref: String, giftId: String, count: Int = 1, clientRequestId: String? = null, expectedPrice: Double? = null): JSONObject {
            val c = requireClient()
            return c.post("/v1/client/live-streams/${seg(ref)}/gifts", c.withUser(giftBody(giftId, count, clientRequestId, expectedPrice)))
        }

        @JvmOverloads
        suspend fun report(ref: String, reason: String, details: String? = null): JSONObject {
            val c = requireClient()
            val body = c.withUser().put("reason", reason)
            details?.let { body.put("details", it) }
            return c.post("/v1/client/live-streams/${seg(ref)}/report", body)
        }
    }

    class Gifts internal constructor() {
        /** The gift list (`{ enabled, currency, version, gifts: [...] }`). */
        suspend fun list(): JSONObject = requireClient().get("/v1/client/gifts")

        /** [list] as a [TitliGiftCatalog], ready for `call.gifts.setCatalog`. */
        suspend fun catalog(): TitliGiftCatalog = TitliGiftCatalog.fromJson(list())

        /** This user's gift sends, newest first. [params]: `limit`, `before`, … as in `GET /v1/gifts/sends`. */
        @JvmOverloads
        suspend fun history(params: Map<String, Any?> = emptyMap()): JSONObject = requireClient().get("/v1/client/gifts/sends", params)

        /** One of this user's gift sends. */
        suspend fun get(id: String): JSONObject = requireClient().get("/v1/client/gifts/sends/${seg(id)}")
    }

    // ------------------------------------------------------------------ internals

    internal fun requireClient(): TitliQuickClient = client ?: throw TitliVideoException.notInitialized()

    /** Tests: install a client without a Context. */
    internal fun installForTest(c: TitliQuickClient?) {
        client = c
    }

    private fun seg(s: String): String = TitliQuickClient.encode(s)

    internal fun giftBody(giftId: String, count: Int, clientRequestId: String?, expectedPrice: Double?): JSONObject {
        val b = JSONObject().put("gift_id", giftId).put("count", count)
            .put("client_request_id", clientRequestId ?: TitliGifts.newClientRequestId())
        expectedPrice?.let { b.put("expected_price", it) }
        return b
    }

    private suspend fun connect(t: JSONObject, options: TitliCallOptions, listener: TitliCallListener?): TitliCall {
        val ctx = appContext ?: throw TitliVideoException.notInitialized()
        val url = t.optString("livekit_url")
        val token = t.optString("token")
        if (url.isBlank() || token.isBlank()) {
            throw TitliVideoException(TitliVideoException.INVALID_RESPONSE, message = "The answer has no token or livekit_url.")
        }
        return TitliCall.join(ctx, url, token, options, listener)
    }

    private suspend fun quickCatalog(c: TitliQuickClient, path: String): TitliGiftCatalog? = try {
        TitliGiftCatalog.fromJson(c.get(path))
    } catch (e: TitliVideoException) {
        null // the call still connects; the gift button stays hidden
    }

    /** The options with the Quick-mode gift list and send handler, unless the app set its own. */
    internal fun withQuickGifts(c: TitliQuickClient, options: TitliCallOptions, catalog: TitliGiftCatalog?, sendPath: String): TitliCallOptions =
        options.copy(
            giftCatalog = options.giftCatalog ?: catalog,
            onSendGift = options.onSendGift ?: quickGiftSender(c, sendPath),
        )

    /**
     * Sends a gift through Quick mode. The answer is returned as it came (so a `pending` 202 keeps its id); an error
     * answer becomes a [TitliGiftException]; no answer is reported as an unknown outcome by [TitliGifts.send].
     */
    internal fun quickGiftSender(c: TitliQuickClient, path: String): TitliGiftSender = TitliGiftSender { req ->
        val res = try {
            c.raw("POST", path, c.withUser(req.toJson()))
        } catch (e: TitliVideoException) {
            throw java.io.IOException(e.message, e)
        }
        if (res.status !in 200..299) throw TitliGiftException.fromJson(res.body, res.status)
        res.body
    }

    /** After a send says the gift list is out of date, fetch it again through Quick mode (then the app's own callback). */
    private fun wireGiftReload(c: TitliQuickClient, call: TitliCall, options: TitliCallOptions, path: String) {
        if (options.giftCatalog != null || options.onSendGift != null) return // the app manages its own gift list
        val appCallback = options.onGiftsReloadNeeded
        call.gifts.onGiftsReloadNeeded = { err ->
            bg.launch { quickCatalog(c, path)?.let { call.gifts.setCatalog(it) } }
            appCallback?.invoke(err)
        }
    }
}

/** Package name, signing certificate and the per-install device id. */
internal object TitliAppInfo {
    /** SHA-256 of the app's signing certificate, hex upper case with colons, or null when it cannot be read. */
    @SuppressLint("PackageManagerGetSignatures")
    fun signingCertSha256(context: Context): String? = try {
        val pm = context.packageManager
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        sigs?.firstOrNull()?.let { sha256Hex(it.toByteArray()) }
    } catch (_: Exception) {
        null
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(":") { "%02X".format(it) }

    /** A random UUID made once per install and kept in SharedPreferences (shared with the Titli Chat SDK). */
    @Synchronized
    fun deviceId(context: Context): String {
        val prefs = context.getSharedPreferences(TitliVideo.PREFS, Context.MODE_PRIVATE)
        prefs.getString(TitliVideo.PREF_DEVICE_ID, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(TitliVideo.PREF_DEVICE_ID, id).apply()
        return id
    }
}
