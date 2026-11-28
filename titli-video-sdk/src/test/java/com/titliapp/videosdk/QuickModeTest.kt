package com.titliapp.videosdk

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** A scripted HTTP layer: records every request and answers from a queue (the last answer repeats). */
private class FakeTransport : QuickTransport {
    data class Req(val method: String, val url: String, val headers: Map<String, String>, val body: String?) {
        val json: JSONObject get() = JSONObject(body ?: "{}")
    }

    val requests = ArrayList<Req>()
    val answers = ArrayDeque<() -> QuickHttpResponse>()

    fun answer(status: Int, body: String = "{}", headers: Map<String, String> = emptyMap()) = apply { answers.add { QuickHttpResponse(status, body, headers) } }
    fun fail(e: IOException = IOException("no route")) = apply { answers.add { throw e } }

    override fun execute(method: String, url: String, headers: Map<String, String>, body: String?): QuickHttpResponse {
        requests.add(Req(method, url, headers, body))
        val next = if (answers.size > 1) answers.removeFirst() else answers.firstOrNull() ?: { QuickHttpResponse(200, "{}") }
        return next()
    }
}

class QuickModeTest {
    private val http = FakeTransport()
    private val sleeps = ArrayList<Long>()
    private val identity = QuickIdentity(
        appKey = "tak_test_123",
        userId = "user-42",
        userName = "Asha",
        app = "com.example.app",
        appCert = "AB:CD:EF",
        deviceId = "dev-1",
        sdk = "android/0.2.0",
    )
    private val client = TitliQuickClient(identity, "https://api.example.test/", http, sleeper = { sleeps.add(it) }, io = Dispatchers.Unconfined)

    private fun t(block: suspend () -> Unit) = runBlocking { block() }

    @After fun tearDown() = TitliVideo.installForTest(null)

    // ---------------------------------------------------------------- headers

    @Test fun `every request carries the Quick-mode headers and never Authorization`() = t {
        http.answer(200, """{"ok":true}""")
        client.post("/v1/client/calls", JSONObject().put("type", "video"))
        val r = http.requests.single()
        assertEquals("POST", r.method)
        assertEquals("https://api.example.test/v1/client/calls", r.url)
        assertEquals("tak_test_123", r.headers["X-Titli-App-Key"])
        assertEquals("user-42", r.headers["X-Titli-User"])
        assertEquals("android", r.headers["X-Titli-Platform"])
        assertEquals("com.example.app", r.headers["X-Titli-App"])
        assertEquals("AB:CD:EF", r.headers["X-Titli-App-Cert"])
        assertEquals("dev-1", r.headers["X-Titli-Device"])
        assertEquals("android/0.2.0", r.headers["X-Titli-SDK"])
        assertTrue(r.headers["Content-Type"]!!.startsWith("application/json"))
        assertFalse(r.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
        assertFalse("X-Titli-Attest is reserved: send nothing", r.headers.containsKey("X-Titli-Attest"))
    }

    @Test fun `GET has no body or Content-Type, and missing cert is not sent`() = t {
        client.identity = identity.copy(appCert = null)
        client.get("/v1/client/calls", mapOf("status" to "ended", "limit" to 5, "before" to null))
        val r = http.requests.single()
        assertNull(r.body)
        assertNull(r.headers["Content-Type"])
        assertNull(r.headers["X-Titli-App-Cert"])
        assertEquals("https://api.example.test/v1/client/calls?status=ended&limit=5", r.url)
    }

    @Test fun `setUser changes X-Titli-User and rejects a bad id`() = t {
        TitliVideo.installForTest(client)
        TitliVideo.setUser("user_7", "Ravi")
        TitliVideo.calls.get("c1")
        assertEquals("user_7", http.requests.last().headers["X-Titli-User"])
        assertEquals("Ravi", TitliVideo.userName)
        try {
            TitliVideo.setUser("bad id with spaces")
            fail("expected INVALID_USER_ID")
        } catch (e: TitliVideoException) {
            assertEquals(TitliVideoException.INVALID_USER_ID, e.errorCode)
        }
        assertEquals("user_7", TitliVideo.userId)
    }

    // ---------------------------------------------------------------- end_user_id defaulting

    @Test fun `call token defaults end_user_id to the user and sends role and name`() = t {
        TitliVideo.installForTest(client)
        http.answer(201, """{"token":"eyJ.a.b","livekit_url":"wss://x"}""")
        TitliVideo.calls.token("call/1")
        val r = http.requests.single()
        assertEquals("https://api.example.test/v1/client/calls/call%2F1/tokens", r.url)
        assertEquals("user-42", r.json.getString("end_user_id"))
        assertEquals("user", r.json.getString("role"))
        assertEquals("Asha", r.json.getString("name"))
        TitliVideo.calls.token("c2", TitliCallRole.HOST)
        assertEquals("host", http.requests.last().json.getString("role"))
    }

    @Test fun `call create makes the user the payer`() = t {
        TitliVideo.installForTest(client)
        TitliVideo.calls.create(TitliCallType.AUDIO, maxDurationSeconds = 120)
        val b = http.requests.single().json
        assertEquals("audio", b.getString("type"))
        assertEquals("user-42", b.getString("payer_end_user_id"))
        assertEquals(120, b.getInt("max_duration_seconds"))
    }

    @Test fun `live routes fill end_user_id and gift sends get a client_request_id`() = t {
        TitliVideo.installForTest(client)
        TitliVideo.liveStreams.comment("ls_1", "hi")
        assertEquals("user-42", http.requests.last().json.getString("end_user_id"))
        assertEquals("hi", http.requests.last().json.getString("text"))
        TitliVideo.liveStreams.join("ls_1")
        assertEquals("Asha", http.requests.last().json.getString("name"))
        TitliVideo.liveHosts.create(type = TitliCallType.VIDEO)
        assertEquals("user-42", http.requests.last().json.getString("end_user_id"))
        assertEquals("auto", http.requests.last().json.getString("listing"))
        assertFalse(http.requests.last().json.has("host_ref"))
        TitliVideo.liveHosts.sendGift("c1", "rose", 2)
        val g = http.requests.last()
        assertEquals("https://api.example.test/v1/client/live-hosts/calls/c1/gifts", g.url)
        assertEquals("rose", g.json.getString("gift_id"))
        assertEquals(2, g.json.getInt("count"))
        assertTrue(g.json.getString("client_request_id").isNotBlank())
        TitliVideo.liveHosts.hosts(q = "asha")
        assertEquals("https://api.example.test/v1/client/live-hosts/hosts?q=asha", http.requests.last().url)
    }

    @Test fun `withUser keeps an explicit id`() {
        val b = client.withUser(JSONObject().put("end_user_id", "other"))
        assertEquals("other", b.getString("end_user_id"))
        assertEquals("user-42", client.withUser(JSONObject(), "user_id").getString("user_id"))
    }

    // ---------------------------------------------------------------- errors

    @Test fun `error envelope maps to TitliVideoException`() = t {
        http.answer(
            401,
            """{"error":{"code":"app_key_invalid","message":"The App Key is not valid.","error_code":"APP_KEY_INVALID","user_code":"AK-401","user_message":"This app cannot connect right now.","user_message_hi":"यह ऐप अभी कनेक्ट नहीं हो सकता।","docs_url":"https://docs/x"}}""",
        )
        try {
            client.get("/v1/client/config")
            fail("expected an error")
        } catch (e: TitliVideoException) {
            assertEquals("APP_KEY_INVALID", e.errorCode)
            assertEquals("AK-401", e.userCode)
            assertEquals("This app cannot connect right now.", e.userMessage)
            assertEquals("यह ऐप अभी कनेक्ट नहीं हो सकता।", e.userMessageFor("hi-IN"))
            assertEquals("This app cannot connect right now.", e.userMessageFor("en"))
            assertEquals("The App Key is not valid.", e.message)
            assertEquals(401, e.httpStatus)
            assertEquals("app_key_invalid", e.code)
            assertEquals("https://docs/x", e.docsUrl)
        }
        assertEquals("4xx is never retried", 1, http.requests.size)
    }

    @Test fun `new Quick-mode codes are kept as sent`() {
        for ((status, code) in listOf(403 to "QUICK_MODE_OFF", 403 to "APP_NOT_ALLOWED", 402 to "QUICK_DAILY_CAP_REACHED", 429 to "END_USER_DAILY_LIMIT", 403 to "FORBIDDEN")) {
            val e = TitliVideoException.fromResponse(status, """{"error":{"code":"x","error_code":"$code","message":"m"}}""")
            assertEquals(code, e.errorCode)
            assertEquals(status, e.httpStatus)
        }
        val noBody = TitliVideoException.fromResponse(500, "<html>")
        assertEquals("HTTP_500", noBody.errorCode)
        assertEquals(500, noBody.httpStatus)
        val onlyCode = TitliVideoException.fromResponse(403, """{"error":{"code":"forbidden","message":"no"}}""")
        assertEquals("FORBIDDEN", onlyCode.errorCode)
    }

    @Test fun `5xx backs off 1 s, 2 s, 4 s then reports the error`() = t {
        http.answer(503, """{"error":{"code":"media_unavailable","message":"busy"}}""")
        try {
            client.post("/v1/client/calls")
            fail("expected an error")
        } catch (e: TitliVideoException) {
            assertEquals(503, e.httpStatus)
            assertEquals("MEDIA_UNAVAILABLE", e.errorCode)
        }
        assertEquals(4, http.requests.size)
        assertEquals(listOf(1000L, 2000L, 4000L), sleeps)
    }

    @Test fun `5xx then success returns the answer`() = t {
        http.answer(502, "").answer(200, """{"id":"c1"}""")
        assertEquals("c1", client.post("/v1/client/calls").getString("id"))
        assertEquals(listOf(1000L), sleeps)
    }

    @Test fun `429 waits Retry-After, a long Retry-After is not waited`() = t {
        http.answer(429, """{"error":{"code":"rate_limited","error_code":"RATE_LIMITED"}}""", mapOf("Retry-After" to "2")).answer(200, "{}")
        client.get("/v1/client/gifts")
        assertEquals(listOf(2000L), sleeps)

        http.requests.clear(); sleeps.clear(); http.answers.clear()
        http.answer(429, """{"error":{"code":"rate_limited","error_code":"RATE_LIMITED","user_code":"RL-429"}}""", mapOf("Retry-After" to "120"))
        try {
            client.get("/v1/client/gifts")
            fail("expected RATE_LIMITED")
        } catch (e: TitliVideoException) {
            assertEquals("RATE_LIMITED", e.errorCode)
            assertEquals(120L, e.retryAfterSeconds)
        }
        assertEquals(1, http.requests.size)
        assertTrue(sleeps.isEmpty())
    }

    @Test fun `no answer on POST is not repeated and maps to NETWORK_ERROR`() = t {
        http.fail()
        try {
            client.post("/v1/client/calls")
            fail("expected NETWORK_ERROR")
        } catch (e: TitliVideoException) {
            assertEquals(TitliVideoException.NETWORK_ERROR, e.errorCode)
            assertNull(e.httpStatus)
            assertNotNull(e.userMessage)
        }
        assertEquals(1, http.requests.size)
    }

    @Test fun `no answer on GET is repeated`() = t {
        http.fail().answer(200, """{"user_id":"user-42"}""")
        assertEquals("user-42", client.get("/v1/client/config").getString("user_id"))
        assertEquals(2, http.requests.size)
    }

    @Test fun `calls before init throw NOT_INITIALIZED`() = t {
        TitliVideo.installForTest(null)
        assertFalse(TitliVideo.isInitialized)
        try {
            TitliVideo.calls.list()
            fail("expected NOT_INITIALIZED")
        } catch (e: TitliVideoException) {
            assertEquals(TitliVideoException.NOT_INITIALIZED, e.errorCode)
        }
    }

    // ---------------------------------------------------------------- gifts without a vendor handler

    @Test fun `Quick-mode gift sender posts the request and maps gift errors`() = t {
        val sender = TitliVideo.quickGiftSender(client, "/v1/client/live-streams/ls_1/gifts")
        val gift = TitliGift.fromJson(JSONObject().put("gift_id", "rose").put("name", "Rose").put("price", 10), "INR")!!
        val req = TitliGiftRequest(gift, "rose", 1, "req-1", 10.0)

        http.answer(201, """{"status":"sent","id":"g1"}""")
        val ok = sender.send(req)
        val sent = http.requests.single()
        assertEquals("https://api.example.test/v1/client/live-streams/ls_1/gifts", sent.url)
        assertEquals("user-42", sent.json.getString("end_user_id"))
        assertEquals("req-1", sent.json.getString("client_request_id"))
        assertEquals(10.0, sent.json.getDouble("expected_price"), 0.0)
        assertTrue((ok as String).contains("g1"))

        http.answers.clear()
        http.answer(409, """{"error":{"code":"gift_price_changed","message":"m","user_message":"The price changed.","price":12}}""")
        try {
            sender.send(req)
            fail("expected TitliGiftException")
        } catch (e: TitliGiftException) {
            assertEquals(TitliGiftErrorCode.GIFT_PRICE_CHANGED, e.code)
            assertEquals(409, e.status)
            assertEquals(12.0, e.price!!, 0.0)
        }
    }

    @Test fun `withQuickGifts keeps the app's own handler`() {
        val mine = TitliGiftSender { "mine" }
        val o = TitliVideo.withQuickGifts(client, TitliCallOptions(onSendGift = mine), null, "/x")
        assertTrue(o.onSendGift === mine)
        val q = TitliVideo.withQuickGifts(client, TitliCallOptions(), null, "/x")
        assertNotNull(q.onSendGift)
    }

    // ---------------------------------------------------------------- misc

    @Test fun `config parses the answer`() {
        val c = TitliClientConfig.fromJson(
            JSONObject(
                """{"project":{"app_id":"app_1","name":"Demo"},"livekit_url":"wss://lk","features":{"audio":true,"video":false,"max_participants":2},
                   "quick":{"max_call_seconds":900,"user_daily_minutes":30,"user_minutes_left_today":12},
                   "products":{"live_hosts":true,"live_streams":false,"gifts":true,"chat":true},"user_id":"user-42"}""",
            ),
        )
        assertEquals("app_1", c.appId)
        assertFalse(c.video)
        assertEquals(900, c.maxCallSeconds)
        assertEquals(12, c.userMinutesLeftToday)
        assertTrue(c.liveHosts && c.gifts && c.chat)
        assertFalse(c.liveStreams)
        assertEquals("user-42", c.userId)
    }

    @Test fun `certificate digest is upper-case hex with colons`() {
        val hex = TitliAppInfo.sha256Hex("abc".toByteArray())
        assertEquals("BA:78:16:BF:8F:01:CF:EA:41:41:40:DE:5D:AE:22:23:B0:03:61:A3:96:17:7A:9C:B4:10:FF:61:F2:00:15:AD", hex)
    }
}
