package com.titliapp.videosdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

// Gifts: your user sends a gift to the Titli host they are in a call with, or whose live they are watching.
//
// The SDK never talks to the gifts API: that needs your API key, which lives on YOUR server. Your server lists the
// gifts (GET /v1/gifts) and sends one (POST /v1/live-hosts/calls/{call_id}/gifts or
// POST /v1/live-streams/{stream_ref}/gifts). The app gets the list from your backend, shows it, and asks your backend
// to send. This file holds the models, the per-call controller (`call.gifts`) and the typed errors.

private fun JSONObject.str(vararg keys: String): String? {
    for (k in keys) {
        if (!has(k) || isNull(k)) continue
        val v = opt(k)
        if (v is String) { if (v.isNotBlank()) return v } else if (v is Number || v is Boolean) return v.toString()
    }
    return null
}

private fun JSONObject.num(vararg keys: String): Double? {
    for (k in keys) {
        if (!has(k) || isNull(k)) continue
        when (val v = opt(k)) {
            is Number -> if (v.toDouble().isFinite()) return v.toDouble()
            is String -> v.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { return it }
        }
    }
    return null
}

/**
 * One gift your user can send, with YOUR price for it.
 *
 * Build it from the list your server relays from `GET /v1/gifts` ([TitliGiftCatalog.parse]). Your server should pass
 * on only what the user needs: `gift_id`, `name`, `icon_url`, `animation_url`, `category`, `price`, `currency`,
 * `hidden`. Any other key is ignored here.
 */
data class TitliGift(
    val giftId: String,
    val name: String,
    val iconUrl: String?,
    val animationUrl: String?,
    val category: String?,
    /** What you charge your user for one of this gift, in major units of [currency]. */
    val price: Double,
    /** `INR` or `USD`. */
    val currency: String,
    /** True for a gift you hid in the console; hidden gifts are never offered by the SDK. */
    val hidden: Boolean = false,
) {
    /** The price as text: `₹150`, `₹12.5`, `$1.62`, `$0.010811`. */
    val formattedPrice: String get() = formatGiftPrice(price, currency)

    companion object {
        /** One item of the gift list (snake_case as the API sends it; camelCase is accepted too). Null without an id. */
        @JvmStatic
        @JvmOverloads
        fun fromJson(o: JSONObject, defaultCurrency: String? = null): TitliGift? {
            val id = o.str("gift_id", "giftId") ?: return null
            return TitliGift(
                giftId = id,
                name = o.str("name") ?: "",
                iconUrl = o.str("icon_url", "iconUrl"),
                animationUrl = o.str("animation_url", "animationUrl"),
                category = o.str("category"),
                price = (o.num("price") ?: 0.0).coerceAtLeast(0.0),
                currency = (o.str("currency") ?: defaultCurrency ?: "INR").uppercase(),
                hidden = o.optBoolean("hidden", false),
            )
        }
    }
}

/**
 * `₹150`, `₹12.5`, `$1.62`, `$2.00`, `$0.010811`; other currencies as `12 EUR`.
 *
 * USD shows up to 6 decimals when the amount needs them, and never fewer than 2. INR shows up to 4 decimals with
 * trailing zeros dropped. Other currencies show up to 2.
 */
fun formatGiftPrice(price: Double, currency: String): String {
    val cur = currency.uppercase()
    val n = try {
        val max = when (cur) { "USD" -> 6; "INR" -> 4; else -> 2 }
        var d = BigDecimal.valueOf(if (price.isFinite()) price else 0.0).setScale(max, RoundingMode.HALF_UP).stripTrailingZeros()
        if (d.signum() == 0) d = BigDecimal.ZERO
        if (cur == "USD") {
            if (d.scale() < 2) d = d.setScale(2)
        } else if (d.scale() < 0) {
            d = d.setScale(0)
        }
        d.toPlainString()
    } catch (_: Exception) {
        if (cur == "USD") "0.00" else "0"
    }
    return when (cur) {
        "INR" -> "₹$n"
        "USD" -> "\$$n"
        else -> "$n $cur"
    }
}

/**
 * The gift list for one account: whether gifts are on, a [version] that changes whenever the list or a price changes
 * (reload the list when the `gifts.version` of a call-create or stream-join answer differs), and the gifts.
 */
data class TitliGiftCatalog(
    val enabled: Boolean,
    val version: String?,
    val currency: String?,
    val gifts: List<TitliGift>,
    /** The most gifts in one send (`max_count` of the list). 99 when the list does not say. */
    val maxCount: Int = TitliGifts.MAX_COUNT,
    /**
     * True for the short `{ enabled, version }` object of a call-create or stream-join answer: it has no list.
     * `call.gifts.setCatalog` treats it like [TitliGifts.applyBrief] and keeps the list it already has.
     */
    val isBrief: Boolean = false,
) {
    /** The gifts to offer: everything that is not hidden. */
    val visibleGifts: List<TitliGift> get() = gifts.filter { !it.hidden }

    companion object {
        /**
         * Parses the JSON your server relays from `GET /v1/gifts`: `{ enabled, version, currency, max_count,
         * gifts: [...] }` (`data` is accepted for the list). A missing `enabled` means off. The short
         * `{ enabled, version }` from a call-create or stream-join answer parses too ([isBrief] is then true; give it
         * to [TitliGifts.applyBrief]). Null when [json] is not a JSON object.
         */
        @JvmStatic
        fun parse(json: String): TitliGiftCatalog? = try {
            fromJson(JSONObject(json))
        } catch (_: Exception) {
            null
        }

        @JvmStatic
        fun fromJson(o: JSONObject): TitliGiftCatalog {
            val currency = o.str("currency")?.uppercase()
            val arr: JSONArray? = o.optJSONArray("gifts") ?: o.optJSONArray("data")
            val list = ArrayList<TitliGift>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val g = arr.optJSONObject(i) ?: continue
                    TitliGift.fromJson(g, currency)?.let { list += it }
                }
            }
            val enabled = o.has("enabled") && !o.isNull("enabled") && o.optBoolean("enabled", false)
            val max = (o.num("max_count", "maxCount") ?: o.optJSONObject("limits")?.num("max_count", "maxCount"))
                ?.toInt()?.takeIf { it >= 1 } ?: TitliGifts.MAX_COUNT
            return TitliGiftCatalog(enabled, o.str("version"), currency ?: list.firstOrNull()?.currency, list, max, isBrief = arr == null)
        }
    }
}

/**
 * One send, as handed to your [TitliGiftSender]. Post [toJson] to YOUR backend, which adds the call id or stream ref
 * and calls the gifts API with your API key. Pass [clientRequestId] through unchanged: it is what makes a retry safe.
 */
data class TitliGiftRequest(
    val gift: TitliGift,
    val giftId: String,
    val count: Int,
    /** Unique ID of this send (a UUID). A retry of the same send carries the same ID and is never charged twice. */
    val clientRequestId: String,
    /** The price of one gift as the user saw it. Your server sends it as `expected_price`. */
    val expectedPrice: Double,
) {
    /** `{ "gift_id", "count", "client_request_id", "expected_price" }`. */
    fun toJson(): JSONObject = JSONObject()
        .put("gift_id", giftId)
        .put("count", count)
        .put("client_request_id", clientRequestId)
        .put("expected_price", expectedPrice)
}

/** Why a gift was not sent. [wire] is the API's `error.code`. */
enum class TitliGiftErrorCode(val wire: String) {
    /** Your account cannot pay for this gift right now. Nothing was sent. */
    INSUFFICIENT_BALANCE("insufficient_balance"),
    /** Gifts are switched off. Hide the gift button. */
    GIFTS_DISABLED("gifts_disabled"),
    /** This gift is no longer offered. Reload the gift list. */
    GIFT_UNAVAILABLE("gift_unavailable"),
    /** The price is not the one the user saw. Reload the list, show the new price ([TitliGiftException.price]). */
    GIFT_PRICE_CHANGED("gift_price_changed"),
    /** Server-side settings only: a price set below the Gift list price of the gift. A send never answers it. */
    GIFT_PRICE_BELOW_COST("gift_price_below_cost"),
    /** The host cannot receive the gift (the call or live is over, or she left). Nothing was charged. */
    GIFT_HOST_UNAVAILABLE("gift_host_unavailable"),
    /** The same `client_request_id` was used for a different gift. */
    GIFT_IDEMPOTENCY_CONFLICT("gift_idempotency_conflict"),
    /** The call is not connected yet or is over, or the user is not watching this live. */
    GIFT_NOT_IN_SESSION("gift_not_in_session"),
    /** Too many sends; wait a moment and send again (the same `client_request_id`). */
    RATE_LIMITED("rate_limited"),
    /**
     * The gift could not be delivered right now (HTTP 503, `partner_unavailable`). With
     * [TitliGiftException.refunded] the answer is final; without it, send again with the same `client_request_id`.
     */
    PARTNER_UNAVAILABLE("partner_unavailable"),
    /** A bad count, gift or `client_request_id`. */
    INVALID_REQUEST("invalid_request"),
    /** Anything else: no answer from your backend, a network failure, an unrecognised code. */
    UNKNOWN("unknown");

    companion object {
        /** The earlier name of [PARTNER_UNAVAILABLE]; the same value. */
        @Deprecated("Use PARTNER_UNAVAILABLE.", ReplaceWith("TitliGiftErrorCode.PARTNER_UNAVAILABLE"))
        val SERVICE_UNAVAILABLE: TitliGiftErrorCode get() = PARTNER_UNAVAILABLE

        /**
         * Maps an `error.code` (or the upper-case `error.error_code`, or `error.legacy_code`) to a typed value. Older
         * names map to the current ones (`balance_zero`, `not_viewer`, `idempotency_conflict`,
         * `service_unavailable`).
         */
        @JvmStatic
        fun from(code: String?): TitliGiftErrorCode = when (code?.trim()?.lowercase()) {
            // `balance_zero` is a legacy name the server no longer sends as `error.code`; kept as a harmless alias.
            "insufficient_balance", "balance_zero", "vendor_balance_insufficient" -> INSUFFICIENT_BALANCE
            "gifts_disabled" -> GIFTS_DISABLED
            "gift_unavailable" -> GIFT_UNAVAILABLE
            "gift_price_changed" -> GIFT_PRICE_CHANGED
            "gift_price_below_cost" -> GIFT_PRICE_BELOW_COST
            "gift_host_unavailable" -> GIFT_HOST_UNAVAILABLE
            "gift_idempotency_conflict", "idempotency_conflict" -> GIFT_IDEMPOTENCY_CONFLICT
            "gift_not_in_session", "not_viewer" -> GIFT_NOT_IN_SESSION
            "rate_limited" -> RATE_LIMITED
            "partner_unavailable", "service_unavailable" -> PARTNER_UNAVAILABLE
            "invalid_request", "invalid_client_request_id" -> INVALID_REQUEST
            else -> UNKNOWN
        }
    }
}

/**
 * A gift that was not sent. Throw it from your [TitliGiftSender] (build it with [fromJson] from the error your backend
 * relays); [TitliGifts.send] rethrows it with [request] filled in.
 */
class TitliGiftException @JvmOverloads constructor(
    val code: TitliGiftErrorCode,
    /** The code exactly as received, or null. */
    val rawCode: String? = code.wire,
    message: String = "The gift could not be sent.",
    /** A neutral sentence you can show your user as is (`error.user_message`), or null. */
    val userMessage: String? = null,
    /** A short code that is safe to show and to read out to support (`error.user_code`), or null. */
    val userCode: String? = null,
    /** HTTP status of the answer, when known. */
    val status: Int? = null,
    /** [TitliGiftErrorCode.GIFT_PRICE_CHANGED]: the current price of one gift. */
    val price: Double? = null,
    /**
     * True when the answer says the send was undone and nothing stays charged (`"refunded": true`). Such an answer is
     * final: give your user their money back, and use a new `client_request_id` for the next gift.
     */
    val refunded: Boolean = false,
    /** The send this error belongs to; `request.clientRequestId` is the ID to reuse for a retry. */
    val request: TitliGiftRequest? = null,
    cause: Throwable? = null,
    /** `error.legacy_code`: the older name of this answer, when the server sent one. */
    val legacyCode: String? = null,
    /** The same sentence as [userMessage] in Hindi (`error.user_message_hi`), or null. See [userMessageFor]. */
    val userMessageHi: String? = null,
) : Exception(message, cause) {
    /**
     * The sentence to show your user for a language code or tag (`hi`, `hi-IN`, `en`, …; default: the device's
     * language): [userMessageHi] for Hindi when there is one, else [userMessage]. Null when your backend relayed
     * neither.
     */
    @JvmOverloads
    fun userMessageFor(language: String? = java.util.Locale.getDefault().language): String? {
        val l = language.orEmpty().lowercase(java.util.Locale.ROOT)
        val hindi = l == "hi" || l.startsWith("hi-") || l.startsWith("hi_")
        return (if (hindi) userMessageHi?.takeIf { it.isNotBlank() } else null) ?: userMessage?.takeIf { it.isNotBlank() }
    }

    /**
     * True when the outcome is not known, so the same send must be repeated with the SAME `client_request_id`: no
     * usable answer arrived ([TitliGiftErrorCode.UNKNOWN]), the send was throttled (429), or the server answered
     * 5xx / `partner_unavailable`. Always false when [refunded] is true: that answer is final. After a final error a
     * new send needs a new ID. While this is true the gift may still be delivered: keep your user's payment.
     */
    val retryable: Boolean
        get() = !refunded && (
            code == TitliGiftErrorCode.UNKNOWN || code == TitliGiftErrorCode.RATE_LIMITED ||
                code == TitliGiftErrorCode.PARTNER_UNAVAILABLE || (status ?: 0) >= 500 || status == 429
            )

    /** The `client_request_id` of the failed send, or null. */
    val clientRequestId: String? get() = request?.clientRequestId

    internal fun withRequest(r: TitliGiftRequest): TitliGiftException =
        if (request === r) this else TitliGiftException(code, rawCode, message ?: "The gift could not be sent.", userMessage, userCode, status, price, refunded, r, cause ?: this, legacyCode, userMessageHi)

    override fun toString(): String = "TitliGiftException(${rawCode ?: code.wire}: $message)"

    companion object {
        /**
         * Builds the error from the JSON your backend relays: either the API's `{ "error": { code, message,
         * user_message, user_code, price, refunded, legacy_code, … } }` or just the inner object. Never throws.
         */
        @JvmStatic
        @JvmOverloads
        fun fromJson(body: String?, status: Int? = null): TitliGiftException {
            val o = try {
                if (body.isNullOrBlank()) null else JSONObject(body)
            } catch (_: Exception) {
                null
            }
            return if (o == null) TitliGiftException(TitliGiftErrorCode.UNKNOWN, null, status = status) else fromJson(o, status)
        }

        @JvmStatic
        @JvmOverloads
        fun fromJson(body: JSONObject, status: Int? = null): TitliGiftException {
            val e = body.optJSONObject("error") ?: body
            val raw = e.str("code") ?: e.str("error_code", "errorCode")
            var code = TitliGiftErrorCode.from(e.str("code"))
            if (code == TitliGiftErrorCode.UNKNOWN) code = TitliGiftErrorCode.from(e.str("error_code", "errorCode"))
            val legacy = e.str("legacy_code", "legacyCode")
            if (code == TitliGiftErrorCode.UNKNOWN) code = TitliGiftErrorCode.from(legacy)
            return TitliGiftException(
                code = code,
                rawCode = raw,
                message = e.str("message") ?: "The gift could not be sent.",
                userMessage = e.str("user_message", "userMessage"),
                userCode = e.str("user_code", "userCode"),
                status = status ?: e.num("status")?.toInt(),
                price = e.num("price") ?: body.num("price"),
                refunded = e.optBoolean("refunded", false) || body.optBoolean("refunded", false),
                legacyCode = legacy,
                userMessageHi = e.str("user_message_hi", "userMessageHi"),
            )
        }
    }
}

/**
 * Your code that sends one gift: call YOUR backend with [TitliGiftRequest.toJson] and return whatever you like (it
 * becomes the result of [TitliGifts.send]). Throw [TitliGiftException] (see [TitliGiftException.fromJson]) when your
 * backend answers with an error; any other exception is reported as [TitliGiftErrorCode.UNKNOWN].
 *
 * Return your backend's JSON answer (a `String`, `JSONObject` or `Map` with `status`) so the SDK can see a send that
 * is still `"status": "pending"` (HTTP 202) and keep its `client_request_id` for a repeat.
 */
fun interface TitliGiftSender {
    suspend fun send(request: TitliGiftRequest): Any?
}

/**
 * Gifts for one call or live: `call.gifts`.
 *
 * ```kotlin
 * call.gifts.setCatalog(catalogJsonFromYourBackend)
 * call.gifts.sendHandler = TitliGiftSender { req -> myBackend.sendGift(callId, req.toJson()) }
 * call.gifts.send(call.gifts.gifts.value.first(), count = 1)
 * ```
 */
class TitliGifts internal constructor() {
    companion object {
        /** The most gifts in one send when the gift list does not carry `max_count`. See [maxCount]. */
        const val MAX_COUNT: Int = 99
        private val CLIENT_REQUEST_ID = Regex("^[A-Za-z0-9_.:-]{1,64}$")

        /** A new unique `client_request_id` (a UUID). */
        @JvmStatic
        fun newClientRequestId(): String = UUID.randomUUID().toString()

        /** True when what a [TitliGiftSender] returned says `"status": "pending"` (a `String`, `JSONObject` or `Map`). */
        @JvmStatic
        fun isPendingResult(result: Any?): Boolean {
            val status: String? = try {
                when (result) {
                    is JSONObject -> result.str("status")
                    is Map<*, *> -> result["status"]?.toString()
                    is String -> if (result.trimStart().startsWith("{")) JSONObject(result).str("status") else null
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
            return status?.trim()?.lowercase() == "pending"
        }
    }

    // A send outlives the screen that started it (the user's payment is at stake), so this scope belongs to the
    // controller and is never cancelled: a running send ends by itself when your handler returns.
    private val scope: CoroutineScope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private val _catalog = MutableStateFlow<TitliGiftCatalog?>(null)
    private val _gifts = MutableStateFlow<List<TitliGift>>(emptyList())
    private val _enabled = MutableStateFlow(false)
    private val _canSend = MutableStateFlow(false)
    private val _sending = MutableStateFlow(false)
    private val _needsReload = MutableStateFlow(false)
    @Volatile private var handler: TitliGiftSender? = null
    @Volatile private var ended = false
    @Volatile private var kept: TitliGiftRequest? = null
    private val inFlight = AtomicInteger(0)
    private val launching = AtomicBoolean(false)

    /** The list set with [setCatalog], or null. */
    val catalog: StateFlow<TitliGiftCatalog?> = _catalog.asStateFlow()
    /** The gifts to offer (hidden ones left out), with your prices. Empty while gifts are off. */
    val gifts: StateFlow<List<TitliGift>> = _gifts.asStateFlow()
    /** True when the list says gifts are on and it has at least one gift. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    /**
     * True when [enabled], a [sendHandler] is set and the call or live has not ended: the prebuilt gift button is
     * shown only then.
     */
    val canSend: StateFlow<Boolean> = _canSend.asStateFlow()
    /** True while a send is on its way. */
    val sending: StateFlow<Boolean> = _sending.asStateFlow()
    /**
     * True when the list should be fetched again from your backend: a send failed because the gift is gone or its
     * price changed, or [applyBrief] saw another version. [setCatalog] with a full list clears it.
     */
    val needsReload: StateFlow<Boolean> = _needsReload.asStateFlow()

    /** The list's version, or null. */
    val version: String? get() = _catalog.value?.version
    /** The list's currency, or null. */
    val currency: String? get() = _catalog.value?.currency
    /** The most gifts in one send: `max_count` of the list, else 99. */
    val maxCount: Int get() = _catalog.value?.maxCount?.takeIf { it >= 1 } ?: MAX_COUNT
    /** True once the call or live has ended: [send] then refuses with [TitliGiftErrorCode.GIFT_NOT_IN_SESSION]. */
    val sessionEnded: Boolean get() = ended

    /** The last send handed to the handler, or null. */
    @Volatile var lastRequest: TitliGiftRequest? = null
        private set
    /** The error of the last send, or null when it succeeded. */
    @Volatile var lastError: TitliGiftException? = null
        private set

    /**
     * The send whose outcome is not known yet: it was answered `pending` (202), or it failed with a
     * [TitliGiftException.retryable] error. The next [send] of the same gift and count reuses its
     * `client_request_id`. Null otherwise. See [clearPending].
     */
    val pendingRequest: TitliGiftRequest? get() = kept

    /** Your backend call. Null (default) keeps gifts off in the prebuilt screen. */
    var sendHandler: TitliGiftSender?
        get() = handler
        set(value) {
            handler = value
            refresh()
        }

    /**
     * Called after a send failed with [TitliGiftErrorCode.GIFT_PRICE_CHANGED] or [TitliGiftErrorCode.GIFT_UNAVAILABLE]
     * ([needsReload] is then true): fetch the list again from your backend and call [setCatalog]. The error carries
     * the code, the gift (`error.request?.giftId`) and, for a changed price, the new `price`.
     */
    @Volatile var onGiftsReloadNeeded: ((TitliGiftException) -> Unit)? = null

    private fun refresh() {
        val c = _catalog.value
        val list = if (c != null && c.enabled) c.visibleGifts.distinctBy { it.giftId } else emptyList()
        _gifts.value = list
        _enabled.value = list.isNotEmpty()
        _canSend.value = list.isNotEmpty() && handler != null && !ended
    }

    /** The call or live is over: nothing can be sent any more. */
    internal fun markEnded() {
        if (ended) return
        ended = true
        refresh()
    }

    /** A `gift` event of this device's user arrived: a kept send of that gift is confirmed, so its ID is done. */
    internal fun onOwnGiftEvent(giftId: String) {
        val k = kept ?: return
        if (k.giftId == giftId) kept = null
    }

    /**
     * Sets (or with null clears) the gift list. Call it again whenever your backend has a newer version. The short
     * `{ enabled, version }` object ([TitliGiftCatalog.isBrief]) never replaces a list: it is handled by [applyBrief].
     */
    fun setCatalog(catalog: TitliGiftCatalog?) {
        if (catalog != null && catalog.isBrief) {
            applyBrief(catalog)
            return
        }
        _catalog.value = catalog
        _needsReload.value = false
        refresh()
    }

    /** Same, from the JSON your backend relays. JSON that cannot be read clears the list. */
    fun setCatalog(json: String) = setCatalog(TitliGiftCatalog.parse(json))

    /**
     * True when [brief] (the `gifts: { enabled, version }` of a call-create or stream-join answer) names another
     * version than the list held here, or no list is held: fetch the list again. Changes nothing.
     */
    fun isStale(brief: TitliGiftCatalog?): Boolean = isStale(brief?.version)

    /** Same, for a version string. A null [version] is never stale. */
    fun isStale(version: String?): Boolean = version != null && version != this.version

    /**
     * Takes the short `{ enabled, version }` object: switches gifts on or off as it says and, when its version is not
     * the one of the list held here, sets [needsReload]. The list itself is kept. Returns true when the list should
     * be fetched again from your backend.
     */
    fun applyBrief(brief: TitliGiftCatalog): Boolean {
        val c = _catalog.value
        val stale = if (c == null) brief.enabled else isStale(brief.version)
        if (c != null && c.enabled != brief.enabled) {
            _catalog.value = c.copy(enabled = brief.enabled)
            refresh()
        }
        if (stale) _needsReload.value = true
        return stale
    }

    /** Same, from JSON (`{ "enabled": true, "version": "…" }`). JSON that cannot be read changes nothing. */
    fun applyBrief(json: String): Boolean {
        val b = TitliGiftCatalog.parse(json) ?: return false
        return applyBrief(b)
    }

    /** The gift with this id in the current list (hidden ones included), or null. */
    fun find(giftId: String): TitliGift? = _catalog.value?.gifts?.firstOrNull { it.giftId == giftId }

    /**
     * Forgets [pendingRequest], so the next send of that gift gets a new `client_request_id`. Call it when you learn
     * the outcome of a pending send another way (your backend saw `gift.sent` or `gift.failed`).
     */
    fun clearPending() {
        kept = null
    }

    /** After `gift_price_changed`: the list shows the new price, so the user confirms it with the next tap. */
    private fun applyNewPrice(giftId: String, price: Double) {
        val c = _catalog.value ?: return
        if (!price.isFinite() || price <= 0.0) return
        _catalog.value = c.copy(gifts = c.gifts.map { if (it.giftId == giftId) it.copy(price = price) else it })
        refresh()
    }

    private fun dropKept(id: String) {
        if (kept?.clientRequestId == id) kept = null
    }

    /**
     * Sends [count] of [gift] through your [sendHandler] and returns what the handler returned.
     *
     * Every send gets a new `client_request_id`, except: when you pass [clientRequestId], or when the previous send of
     * the same gift and count has no known outcome yet ([pendingRequest]: it was answered `pending`, or it failed with
     * a [TitliGiftException.retryable] error, or it was cancelled). Then the same ID is used again, so a send that did
     * reach the server is answered from its record and never charged twice. An error with `refunded == true` is
     * final: the next send gets a new ID.
     *
     * After the call or live has ended nothing is sent: [TitliGiftErrorCode.GIFT_NOT_IN_SESSION], without calling
     * your handler.
     *
     * The send runs in the caller's coroutine and is cancelled with it; use [launchSend] from UI code so that a send
     * is not stopped when the screen goes away.
     *
     * @throws TitliGiftException for every failure; `request` is set once your handler was called.
     */
    suspend fun send(gift: TitliGift, count: Int = 1, clientRequestId: String? = null): Any? {
        if (ended) throw TitliGiftException(TitliGiftErrorCode.GIFT_NOT_IN_SESSION, message = "The call or live has ended, so a gift cannot be sent.")
        val h = handler ?: throw TitliGiftException(TitliGiftErrorCode.GIFTS_DISABLED, message = "No sendHandler is set. Set call.gifts.sendHandler (your backend call) before sending a gift.")
        if (!_enabled.value) throw TitliGiftException(TitliGiftErrorCode.GIFTS_DISABLED, message = "Gifts are off: no gift list was set, it says enabled=false, or it is empty. Call call.gifts.setCatalog(...) first.")
        val max = maxCount
        if (count < 1 || count > max) throw TitliGiftException(TitliGiftErrorCode.INVALID_REQUEST, message = "count must be a whole number from 1 to $max")
        if (clientRequestId != null && !CLIENT_REQUEST_ID.matches(clientRequestId)) {
            throw TitliGiftException(TitliGiftErrorCode.INVALID_REQUEST, message = "clientRequestId may hold letters, digits, _ . : - and at most 64 characters")
        }
        val id = clientRequestId
            ?: kept?.takeIf { it.giftId == gift.giftId && it.count == count }?.clientRequestId
            ?: newClientRequestId()
        val request = TitliGiftRequest(gift, gift.giftId, count, id, gift.price)
        lastRequest = request
        lastError = null
        inFlight.incrementAndGet()
        _sending.value = true
        try {
            val result = h.send(request)
            // 202 pending: the outcome is still open, a repeat must carry the same ID.
            if (isPendingResult(result)) kept = request else dropKept(id)
            return result
        } catch (e: CancellationException) {
            // The outcome is not known: a repeat of this send must reuse the ID.
            kept = request
            lastError = TitliGiftException(TitliGiftErrorCode.UNKNOWN, null, "The send was cancelled before an answer arrived.", request = request)
            throw e
        } catch (e: TitliGiftException) {
            val err = e.withRequest(request)
            lastError = err
            if (err.retryable) kept = request else dropKept(id)
            if (err.code == TitliGiftErrorCode.GIFT_UNAVAILABLE || err.code == TitliGiftErrorCode.GIFT_PRICE_CHANGED) {
                if (err.code == TitliGiftErrorCode.GIFT_PRICE_CHANGED) err.price?.let { applyNewPrice(gift.giftId, it) }
                _needsReload.value = true
                try {
                    onGiftsReloadNeeded?.invoke(err)
                } catch (_: Exception) {
                    // the app's callback must not change the outcome of the send
                }
            }
            throw err
        } catch (e: Throwable) {
            val err = TitliGiftException(TitliGiftErrorCode.UNKNOWN, null, e.message ?: "The gift could not be sent.", request = request, cause = e)
            kept = request
            lastError = err
            throw err
        } finally {
            _sending.value = inFlight.decrementAndGet() > 0 || launching.get()
        }
    }

    /**
     * [send] for UI code: starts the send in a scope that belongs to this controller, so it is not cancelled when the
     * composable or screen that started it goes away, and reports on the main thread through [onSuccess] or [onError].
     *
     * Returns false, and does nothing, while a send started here is still running: a second tap can never become a
     * second gift.
     */
    @JvmOverloads
    fun launchSend(
        gift: TitliGift,
        count: Int = 1,
        clientRequestId: String? = null,
        onSuccess: (result: Any?) -> Unit = {},
        onError: (error: TitliGiftException) -> Unit = {},
    ): Boolean {
        if (!launching.compareAndSet(false, true)) return false
        _sending.value = true
        scope.launch {
            var result: Any? = null
            var error: TitliGiftException? = null
            try {
                result = send(gift, count, clientRequestId)
            } catch (e: TitliGiftException) {
                error = e
            } finally {
                launching.set(false)
                _sending.value = inFlight.get() > 0
            }
            if (error != null) onError(error) else onSuccess(result)
        }
        return true
    }
}
