package com.titliapp.videosdk

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Quick mode (App Key) wire layer: the headers every request carries, the retry rule and the error mapping. Pure JVM
// (org.json + a transport seam), so it is unit tested without a device. The public surface is `TitliVideo`.

/**
 * An error from Quick mode (and from every `TitliVideo` call). Show [userMessage] (or [userMessageFor]) to your user
 * as is; log [message], which is meant for developers.
 */
class TitliVideoException @JvmOverloads constructor(
    /**
     * The API's `error.error_code`, for example `APP_KEY_INVALID`, `QUICK_MODE_OFF`, `APP_NOT_ALLOWED`,
     * `QUICK_DAILY_CAP_REACHED`, `END_USER_DAILY_LIMIT`, `FORBIDDEN`, `RATE_LIMITED`. Raised by the SDK itself:
     * [NETWORK_ERROR], [NOT_INITIALIZED], [INVALID_USER_ID], [INVALID_RESPONSE].
     */
    val errorCode: String,
    /** A short code that is safe to show and to read out to support (`error.user_code`, for example `AK-401`). */
    val userCode: String? = null,
    /** A neutral sentence you can show your user as is (`error.user_message`). */
    val userMessage: String? = null,
    /** The same sentence in Hindi (`error.user_message_hi`). */
    val userMessageHi: String? = null,
    /** Developer text. */
    message: String = errorCode,
    /** HTTP status of the answer; null when no answer arrived. */
    val httpStatus: Int? = null,
    /** The API's `error.code` (lower case), when one arrived. */
    val code: String? = null,
    /** `error.docs_url`, when one arrived. */
    val docsUrl: String? = null,
    /** `Retry-After` of a 429 answer, in seconds. */
    val retryAfterSeconds: Long? = null,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** [userMessageHi] for Hindi (`hi`, `hi-IN`) when there is one, else [userMessage]. */
    @JvmOverloads
    fun userMessageFor(language: String? = java.util.Locale.getDefault().language): String? {
        val l = language.orEmpty().lowercase(java.util.Locale.ROOT)
        val hindi = l == "hi" || l.startsWith("hi-") || l.startsWith("hi_")
        return (if (hindi) userMessageHi?.takeIf { it.isNotBlank() } else null) ?: userMessage?.takeIf { it.isNotBlank() }
    }

    override fun toString(): String = "TitliVideoException($errorCode${userCode?.let { " $it" } ?: ""}, HTTP ${httpStatus ?: "-"}: $message)"

    companion object {
        const val APP_KEY_INVALID = "APP_KEY_INVALID"
        const val QUICK_MODE_OFF = "QUICK_MODE_OFF"
        const val APP_NOT_ALLOWED = "APP_NOT_ALLOWED"
        const val QUICK_DAILY_CAP_REACHED = "QUICK_DAILY_CAP_REACHED"
        const val END_USER_DAILY_LIMIT = "END_USER_DAILY_LIMIT"
        const val FORBIDDEN = "FORBIDDEN"
        const val RATE_LIMITED = "RATE_LIMITED"
        /** No answer arrived (no network, timeout, TLS). */
        const val NETWORK_ERROR = "NETWORK_ERROR"
        /** `TitliVideo.init` was not called. */
        const val NOT_INITIALIZED = "NOT_INITIALIZED"
        /** The user id does not match `^[A-Za-z0-9_.:@-]{1,128}$`. */
        const val INVALID_USER_ID = "INVALID_USER_ID"
        /** The answer could not be read. */
        const val INVALID_RESPONSE = "INVALID_RESPONSE"

        /** Builds the error from an API answer `{ "error": { code, message, error_code, user_code, … } }`. Never throws. */
        @JvmStatic
        @JvmOverloads
        fun fromResponse(status: Int, body: String?, retryAfterSeconds: Long? = null): TitliVideoException {
            val root = try {
                if (body.isNullOrBlank()) null else JSONObject(body)
            } catch (_: Exception) {
                null
            }
            val e = root?.optJSONObject("error") ?: root
            fun s(k: String): String? = e?.takeIf { it.has(k) && !it.isNull(k) }?.optString(k)?.takeIf { it.isNotBlank() }
            val code = s("code")
            val errorCode = s("error_code") ?: code?.uppercase(java.util.Locale.ROOT) ?: "HTTP_$status"
            return TitliVideoException(
                errorCode = errorCode,
                userCode = s("user_code"),
                userMessage = s("user_message"),
                userMessageHi = s("user_message_hi"),
                message = s("message") ?: "The request failed (HTTP $status).",
                httpStatus = status,
                code = code,
                docsUrl = s("docs_url"),
                retryAfterSeconds = retryAfterSeconds,
            )
        }

        internal fun notInitialized() = TitliVideoException(
            NOT_INITIALIZED,
            message = "Call TitliVideo.init(context, appKey = \"tak_…\", userId = …) first.",
        )

        internal fun network(e: Throwable) = TitliVideoException(
            NETWORK_ERROR,
            userMessage = "Could not reach the server. Check your internet connection and try again.",
            message = "No answer from the server: ${e.message ?: e.javaClass.simpleName}",
            cause = e,
        )
    }
}

/** The user id rule of `X-Titli-User`. */
internal val QUICK_USER_ID = Regex("^[A-Za-z0-9_.:@-]{1,128}$")

internal fun checkUserId(userId: String): String {
    if (!QUICK_USER_ID.matches(userId)) {
        throw TitliVideoException(TitliVideoException.INVALID_USER_ID, message = "userId must be 1 to 128 characters of letters, digits and _ . : @ -")
    }
    return userId
}

/** Who is calling: the App Key, the app's own user and this install. */
internal data class QuickIdentity(
    val appKey: String,
    val userId: String,
    val userName: String?,
    /** Package name (`X-Titli-App`). */
    val app: String?,
    /** SHA-256 of the signing certificate, hex upper case with colons (`X-Titli-App-Cert`). */
    val appCert: String?,
    val deviceId: String,
    /** `android/<version>`. */
    val sdk: String,
    val platform: String = "android",
)

internal class QuickHttpResponse(val status: Int, val body: String, headers: Map<String, String> = emptyMap()) {
    val headers: Map<String, String> = headers.mapKeys { it.key.lowercase(java.util.Locale.ROOT) }
}

/** One HTTP exchange. Throws [IOException] when no answer arrives. Called on an IO thread. */
internal fun interface QuickTransport {
    fun execute(method: String, url: String, headers: Map<String, String>, body: String?): QuickHttpResponse
}

/** The default transport: `HttpURLConnection`, no extra dependency. */
internal class HttpUrlConnectionTransport(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) : QuickTransport {
    override fun execute(method: String, url: String, headers: Map<String, String>, body: String?): QuickHttpResponse {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = conn.responseCode
            val stream = if (status in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            val out = HashMap<String, String>()
            for ((k, v) in conn.headerFields) if (k != null && !v.isNullOrEmpty()) out[k] = v.first()
            return QuickHttpResponse(status, text, out)
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * The Quick-mode HTTP client. Every request carries the `X-Titli-*` headers and never an `Authorization` header.
 * Retry rule (API spec): 4xx is final except 429, which waits `Retry-After` (at most [MAX_RETRY_AFTER_S] s);
 * 5xx backs off 1 s, 2 s, 4 s. A request that got no answer is repeated only for GET.
 */
internal class TitliQuickClient(
    @Volatile var identity: QuickIdentity,
    apiBase: String,
    private val transport: QuickTransport = HttpUrlConnectionTransport(),
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    val apiBase: String = apiBase.trim().trimEnd('/')

    companion object {
        const val MAX_RETRIES = 3
        const val MAX_RETRY_AFTER_S = 30L

        fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }

    /** The headers of every request (without `Content-Type`). */
    fun headers(): Map<String, String> {
        val id = identity
        val h = LinkedHashMap<String, String>()
        h["Accept"] = "application/json"
        h["X-Titli-App-Key"] = id.appKey
        h["X-Titli-User"] = id.userId
        h["X-Titli-Platform"] = id.platform
        id.app?.takeIf { it.isNotBlank() }?.let { h["X-Titli-App"] = it }
        id.appCert?.takeIf { it.isNotBlank() }?.let { h["X-Titli-App-Cert"] = it }
        h["X-Titli-Device"] = id.deviceId
        h["X-Titli-SDK"] = id.sdk
        return h
    }

    fun url(path: String, query: Map<String, Any?> = emptyMap()): String {
        val q = query.entries.filter { it.value != null && it.value.toString().isNotEmpty() }
            .joinToString("&") { "${encode(it.key)}=${encode(it.value.toString())}" }
        return apiBase + path + if (q.isEmpty()) "" else "?$q"
    }

    /** Sends one request with the retry rule and returns the last answer, whatever its status. */
    suspend fun raw(method: String, path: String, body: JSONObject? = null, query: Map<String, Any?> = emptyMap()): QuickHttpResponse {
        val headers = headers().toMutableMap()
        val text = body?.toString()
        if (text != null) headers["Content-Type"] = "application/json; charset=utf-8"
        val url = url(path, query)
        var attempt = 0
        while (true) {
            val res = try {
                withContext(io) { transport.execute(method, url, headers, text) }
            } catch (e: IOException) {
                if (method == "GET" && attempt < MAX_RETRIES) {
                    sleeper(1000L shl attempt)
                    attempt++
                    continue
                }
                throw TitliVideoException.network(e)
            }
            if (attempt < MAX_RETRIES) {
                if (res.status >= 500) {
                    sleeper(1000L shl attempt)
                    attempt++
                    continue
                }
                if (res.status == 429) {
                    val wait = retryAfter(res) ?: 1L
                    if (wait <= MAX_RETRY_AFTER_S) {
                        sleeper(wait * 1000)
                        attempt++
                        continue
                    }
                }
            }
            return res
        }
    }

    /** [raw], then a JSON object for 2xx or [TitliVideoException] for anything else. */
    suspend fun request(method: String, path: String, body: JSONObject? = null, query: Map<String, Any?> = emptyMap()): JSONObject {
        val res = raw(method, path, body, query)
        if (res.status !in 200..299) throw TitliVideoException.fromResponse(res.status, res.body, retryAfter(res))
        if (res.body.isBlank()) return JSONObject()
        return try {
            JSONObject(res.body)
        } catch (e: Exception) {
            throw TitliVideoException(TitliVideoException.INVALID_RESPONSE, message = "The server answer is not JSON (HTTP ${res.status}).", httpStatus = res.status, cause = e)
        }
    }

    suspend fun get(path: String, query: Map<String, Any?> = emptyMap()) = request("GET", path, null, query)
    suspend fun post(path: String, body: JSONObject = JSONObject()) = request("POST", path, body)

    /** [body] with `key` set to this user when the caller did not set it. */
    fun withUser(body: JSONObject = JSONObject(), key: String = "end_user_id"): JSONObject {
        if (!body.has(key) || body.isNull(key)) body.put(key, identity.userId)
        return body
    }

    private fun retryAfter(res: QuickHttpResponse): Long? = res.headers["retry-after"]?.trim()?.toLongOrNull()?.coerceAtLeast(0)
}
