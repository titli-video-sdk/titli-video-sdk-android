package com.titliapp.videosdk.sample

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import android.widget.Toast
import com.titliapp.videosdk.TitliIncomingCall
import com.titliapp.videosdk.TitliIncomingCallNotifier
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.titliapp.videosdk.TitliCall
import com.titliapp.videosdk.TitliCallOptions
import com.titliapp.videosdk.TitliCallType
import com.titliapp.videosdk.TitliVideo
import com.titliapp.videosdk.TitliVideoException
import com.titliapp.videosdk.TitliGiftCatalog
import com.titliapp.videosdk.TitliGiftException
import com.titliapp.videosdk.TitliGiftRequest
import com.titliapp.videosdk.TitliGiftSender
import com.titliapp.videosdk.TitliLiveEvent
import com.titliapp.videosdk.ui.TitliCallScreen
import com.titliapp.videosdk.ui.TitliTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private data class Session(val url: String, val token: String, val audioOnly: Boolean, val mic: Boolean, val title: String?, val giftsEndpoint: String? = null)

/** A call started or joined in Quick mode. */
private class QuickSession(val call: TitliCall, val title: String?)

/**
 * Titli Video SDK sample.
 *
 * Quick mode (default): enter the App Key (console → Projects → Quick mode) and a user id. "Start call" creates a
 * call and copies its id; on the other phone paste it and "Join call". "Call a host" starts a Live Hosts call whose
 * gift button works without any backend.
 *
 * Secure mode (production hardening, optional):
 * 1. Your server creates the call and mints a token (`POST /v1/calls`, `POST /v1/calls/{id}/tokens`).
 * 2. This app fetches `{ token, livekit_url }` from your server's endpoint, or you paste them.
 * 3. It shows the prebuilt [TitliCallScreen].
 * 4. Optional gifts: give a gifts endpoint on YOUR server. `GET` returns the gift list (relayed from `GET /v1/gifts`,
 *    without `cost` and `you_keep`); `POST { gift_id, count, client_request_id, expected_price }` sends one for the
 *    current call. With it the call screen shows the gift button.
 *
 * Automation (Quick mode): `adb shell am start -n com.titliapp.videosdk.sample/.MainActivity -e app_key tak_… -e user_id user-42 [-e user_name Asha] [-e api_base https://…] [-e call_id …]`
 * fills the form (and the call id to join).
 * Automation (Secure mode): `adb shell am start -n com.titliapp.videosdk.sample/.MainActivity -e url wss://… -e token eyJ… [--ez audioOnly true] [--ez mic false] [-e title Asha] [-e gifts https://your-server/gifts]`
 */
class MainActivity : ComponentActivity() {
    private var session by mutableStateOf<Session?>(null)
    private var quick by mutableStateOf<QuickSession?>(null)
    private var prefill by mutableStateOf(QuickForm())

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        session = fromIntent(intent)
        quickFromIntent(intent)?.let { prefill = it }
        handleIncoming(intent)
        setContent { App() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        fromIntent(intent)?.let { session = it }
        quickFromIntent(intent)?.let { prefill = it }
        handleIncoming(intent)
    }

    private fun quickFromIntent(i: Intent?): QuickForm? {
        val key = i?.getStringExtra("app_key") ?: return null
        return QuickForm(
            appKey = key,
            userId = i.getStringExtra("user_id") ?: "",
            userName = i.getStringExtra("user_name") ?: "",
            apiBase = i.getStringExtra("api_base") ?: TitliVideo.DEFAULT_API_BASE,
            callId = i.getStringExtra("call_id") ?: "",
        )
    }

    /**
     * Incoming-call hook. In a real app your FirebaseMessagingService does:
     * `TitliIncomingCall.fromPush(message.data)?.let { TitliIncomingCallNotifier.show(this, it, MainActivity::class.java) }`
     * Here `--ez simulateIncoming true` rings with a demo invite.
     */
    private fun handleIncoming(i: Intent?) {
        if (i?.getBooleanExtra("simulateIncoming", false) == true) {
            val demo = TitliIncomingCall(invitationId = "inv_demo", callId = "demo_call", isVideo = true, callerName = i.getStringExtra("title") ?: "Asha")
            TitliIncomingCallNotifier.show(this, demo, MainActivity::class.java)
            return
        }
        val invite = TitliIncomingCall.fromIntent(i) ?: return
        TitliIncomingCallNotifier.cancel(this, invite)
        val msg = when (i?.action) {
            TitliIncomingCall.ACTION_DECLINE -> "Declined. Send chat call.reject for ${invite.invitationId}."
            TitliIncomingCall.ACTION_ANSWER -> "Answered. Send chat call.accept, then ask your server for a token for call ${invite.callId}."
            else -> "Incoming call from ${invite.callerName}."
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun fromIntent(i: Intent?): Session? {
        val url = i?.getStringExtra("url") ?: return null
        val token = i.getStringExtra("token") ?: return null
        return Session(url, token, i.getBooleanExtra("audioOnly", false), i.getBooleanExtra("mic", true), i.getStringExtra("title"), i.getStringExtra("gifts"))
    }

    @Composable
    private fun App() {
        val dark = isSystemInDarkTheme()
        MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = Brand, onPrimary = Color.White) else lightColorScheme(primary = Brand, onPrimary = Color.White)) {
            val s = session
            val q = quick
            if (q != null) {
                BackHandler { /* hang up with the red button */ }
                // Quick mode: the call is already connected. Gifts in a Live Hosts call need no handler.
                TitliCallScreen(
                    call = q.call,
                    title = q.title,
                    theme = TitliTheme(brandColor = Brand),
                    onClose = { quick = null },
                )
            } else if (s == null) {
                Home(prefill = prefill, onJoin = { session = it }, onQuickCall = { call, title -> quick = QuickSession(call, title) })
            } else {
                BackHandler { /* hang up with the red button */ }
                // Gifts (optional): the list comes from YOUR server; sending goes through YOUR server too.
                // `giftsReload` goes up when a send says the list is out of date, which fetches it again.
                var giftsReload by remember { mutableStateOf(0) }
                val gifts by produceState<TitliGiftCatalog?>(null, s.giftsEndpoint, giftsReload) {
                    val fresh = s.giftsEndpoint?.let { runCatching { fetchGifts(it) }.getOrNull() }
                    if (fresh != null || giftsReload == 0) value = fresh
                }
                TitliCallScreen(
                    url = s.url,
                    token = s.token,
                    title = s.title,
                    options = TitliCallOptions(audioOnly = s.audioOnly, startWithMicrophone = s.mic),
                    theme = TitliTheme(brandColor = Brand),
                    onClose = { session = null },
                    onLiveEvent = { e -> if (e is TitliLiveEvent.Gift) { /* play e.gift.animationUrl e.gift.count times */ } },
                    giftCatalog = gifts,
                    onSendGift = s.giftsEndpoint?.let { endpoint -> TitliGiftSender { request -> postGift(endpoint, request) } },
                    onGiftsReloadNeeded = { giftsReload++ },
                )
            }
        }
    }
}

private val Brand = Color(0xFF6D4AFF)

private data class QuickForm(
    val appKey: String = "",
    val userId: String = "",
    val userName: String = "",
    val apiBase: String = TitliVideo.DEFAULT_API_BASE,
    val callId: String = "",
)

@Composable
private fun Home(prefill: QuickForm, onJoin: (Session) -> Unit, onQuickCall: (TitliCall, String?) -> Unit) {
    val dark = isSystemInDarkTheme()
    val bg = if (dark) Color(0xFF0A0B1F) else Color(0xFFF7F6FC)
    val card = if (dark) Color(0xFF11132F) else Color.White
    val ink = if (dark) Color(0xFFEEF0FF) else Color(0xFF0F1033)
    val muted = if (dark) Color(0xFFA6A9C8) else Color(0xFF565978)
    var endpoint by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("Asha") }
    var giftsEndpoint by remember { mutableStateOf("") }
    var audio by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var quickMode by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    Column(
        Modifier
            .fillMaxSize()
            .background(bg)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFFFF4D7E), Color(0xFFFF9A3C), Color(0xFF7C5CFF), Color(0xFF3B82F6)))),
            )
            Spacer(Modifier.size(12.dp))
            Column {
                Text("Titli Video SDK", color = ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text("Android sample · v${TitliCall.VERSION}", color = muted, fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = quickMode, onClick = { quickMode = true }, label = { Text("Quick mode (App Key)") })
            FilterChip(selected = !quickMode, onClick = { quickMode = false }, label = { Text("Secure mode (token)") })
        }
        Spacer(Modifier.height(12.dp))
        if (quickMode) {
            QuickCard(prefill, card, ink, muted, onQuickCall)
        } else Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(card)
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("1. Get a token from your server", color = ink, fontWeight = FontWeight.SemiBold)
            Text("Your server calls POST /v1/calls and POST /v1/calls/{id}/tokens with its API key and returns { token, livekit_url }. Never put the API key in the app.", color = muted, fontSize = 13.sp)
            Field(endpoint, { endpoint = it }, "Token endpoint URL (https://your-server/titli-token)")
            Text("or paste them", color = muted, fontSize = 12.sp)
            Field(url, { url = it }, "livekit_url (wss://…)")
            Field(token, { token = it }, "token (eyJ…)", mono = true)
            Spacer(Modifier.height(4.dp))
            Text("2. Choose the call type", color = ink, fontWeight = FontWeight.SemiBold)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(selected = !audio, onClick = { audio = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Video") }
                SegmentedButton(selected = audio, onClick = { audio = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Audio") }
            }
            Field(name, { name = it }, "Other person's name (shown on the call screen)")
            Field(giftsEndpoint, { giftsEndpoint = it }, "Gifts endpoint on your server (optional)")
            error?.let { Text(it, color = Color(0xFFE5484D), fontSize = 13.sp) }
            Button(
                enabled = !busy,
                onClick = {
                    error = null
                    if (endpoint.isNotBlank()) {
                        busy = true
                        scope.launch {
                            try {
                                val (u, t) = fetchToken(endpoint.trim(), audio)
                                onJoin(Session(u, t, audio, true, name.ifBlank { null }, giftsEndpoint.trim().ifBlank { null }))
                            } catch (e: Exception) {
                                error = "Token endpoint failed: ${e.message}"
                            } finally {
                                busy = false
                            }
                        }
                    } else if (url.isNotBlank() && token.isNotBlank()) {
                        onJoin(Session(url.trim(), token.trim(), audio, true, name.ifBlank { null }, giftsEndpoint.trim().ifBlank { null }))
                    } else {
                        error = "Enter a token endpoint, or paste livekit_url and token."
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Brand),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) { Text(if (busy) "Getting token…" else "3. Join call", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        }
        Spacer(Modifier.height(16.dp))
        Text("Billing is measured on Titli's servers from the media server's own join and leave events.", color = muted, fontSize = 12.sp)
    }
}

/**
 * Quick mode: only the App Key and your user id. `TitliVideo.init` is called with what is typed, then
 * `startCall` / `joinCall` / `liveHosts.startCall` return a connected call.
 */
@Composable
private fun QuickCard(prefill: QuickForm, card: Color, ink: Color, muted: Color, onQuickCall: (TitliCall, String?) -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var appKey by remember(prefill) { mutableStateOf(prefill.appKey) }
    var userId by remember(prefill) { mutableStateOf(prefill.userId.ifEmpty { "user-" + (1000..9999).random() }) }
    var userName by remember(prefill) { mutableStateOf(prefill.userName) }
    var apiBase by remember(prefill) { mutableStateOf(prefill.apiBase) }
    var callId by remember(prefill) { mutableStateOf(prefill.callId) }
    var audio by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<(suspend () -> Unit)?>(null) }

    // Ask for the microphone (and camera) first; a missing permission does not fail the call, it only keeps it off.
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = pending
        pending = null
        if (action != null) scope.launch { action() }
    }

    fun go(action: suspend () -> Unit) {
        error = null
        if (appKey.isBlank() || userId.isBlank()) {
            error = "Enter the App Key and a user id."
            return
        }
        busy = true
        pending = {
            try {
                TitliVideo.init(context, appKey = appKey.trim(), userId = userId.trim(), userName = userName.trim().ifEmpty { null }, apiBase = apiBase.trim().ifEmpty { TitliVideo.DEFAULT_API_BASE })
                action()
            } catch (e: TitliVideoException) {
                error = e.userMessageFor() ?: e.message
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong."
            } finally {
                busy = false
            }
        }
        permissions.launch(if (audio) arrayOf(Manifest.permission.RECORD_AUDIO) else arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA))
    }

    val type = if (audio) TitliCallType.AUDIO else TitliCallType.VIDEO
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(card)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("1. Your App Key", color = ink, fontWeight = FontWeight.SemiBold)
        Text("Console → Projects → Quick mode. The App Key is publishable: it only works from this app's package and signing certificate, within your Quick-mode caps. No backend needed.", color = muted, fontSize = 13.sp)
        Field(appKey, { appKey = it }, "App Key (tak_…)", mono = true)
        Field(userId, { userId = it }, "Your user id (user-42)")
        Field(userName, { userName = it }, "Your name (optional)")
        Field(apiBase, { apiBase = it }, "API base")
        Text("2. Choose the call type", color = ink, fontWeight = FontWeight.SemiBold)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            SegmentedButton(selected = !audio, onClick = { audio = false }, shape = SegmentedButtonDefaults.itemShape(0, 2)) { Text("Video") }
            SegmentedButton(selected = audio, onClick = { audio = true }, shape = SegmentedButtonDefaults.itemShape(1, 2)) { Text("Audio") }
        }
        error?.let { Text(it, color = Color(0xFFE5484D), fontSize = 13.sp) }
        Button(
            enabled = !busy,
            onClick = {
                go {
                    val call = TitliVideo.startCall(type = type)
                    call.callId?.let { clipboard.setText(AnnotatedString(it)) }
                    Toast.makeText(context, "Call id copied: ${call.callId}. Send it to the other person.", Toast.LENGTH_LONG).show()
                    onQuickCall(call, null)
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = Brand),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) { Text(if (busy) "Connecting…" else "3. Start call", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
        Field(callId, { callId = it }, "Call id to join")
        OutlinedButton(
            enabled = !busy && callId.isNotBlank(),
            onClick = { go { onQuickCall(TitliVideo.joinCall(callId.trim()), null) } },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Join call") }
        OutlinedButton(
            enabled = !busy,
            onClick = { go { onQuickCall(TitliVideo.liveHosts.startCall(type = type), null) } },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Call a host (Live Hosts, with gifts)") }
    }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, mono: Boolean = false) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 13.sp) },
        singleLine = !mono,
        maxLines = if (mono) 3 else 1,
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Brand),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** GETs `{ token, livekit_url }` from your server. Adapt to your own API (auth header, POST body, …). */
private suspend fun fetchToken(endpoint: String, audio: Boolean): Pair<String, String> = withContext(Dispatchers.IO) {
    val sep = if (endpoint.contains('?')) '&' else '?'
    val conn = URL("$endpoint${sep}type=${if (audio) "audio" else "video"}").openConnection() as HttpURLConnection
    conn.connectTimeout = 10_000
    conn.readTimeout = 10_000
    try {
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (code !in 200..299) error("HTTP $code")
        val j = JSONObject(body)
        j.getString("livekit_url") to j.getString("token")
    } finally {
        conn.disconnect()
    }
}

/** GETs the gift list from your server (what it relays from `GET /v1/gifts`, without `cost` and `you_keep`). */
private suspend fun fetchGifts(endpoint: String): TitliGiftCatalog? = withContext(Dispatchers.IO) {
    val conn = URL(endpoint).openConnection() as HttpURLConnection
    conn.connectTimeout = 10_000
    conn.readTimeout = 10_000
    try {
        if (conn.responseCode !in 200..299) null else TitliGiftCatalog.parse(conn.inputStream.bufferedReader().readText())
    } finally {
        conn.disconnect()
    }
}

/**
 * POSTs one gift to your server, which adds the call id and calls the gifts API with your API key. An error answer
 * (`{ "error": { code, user_message, … } }`) becomes a [TitliGiftException]; the gift sheet shows its `userMessage`.
 * The answer is returned as it came, so the SDK sees `"status": "pending"` (HTTP 202) and keeps the
 * `client_request_id` for a repeat. A timeout or a dropped connection throws an `IOException`: the SDK reports it as
 * an unknown outcome and the next send of the same gift reuses the ID.
 */
private suspend fun postGift(endpoint: String, request: TitliGiftRequest): String = withContext(Dispatchers.IO) {
    val conn = URL(endpoint).openConnection() as HttpURLConnection
    conn.connectTimeout = 10_000
    conn.readTimeout = 15_000
    conn.requestMethod = "POST"
    conn.doOutput = true
    conn.setRequestProperty("Content-Type", "application/json")
    try {
        conn.outputStream.use { it.write(request.toJson().toString().toByteArray()) }
        val code = conn.responseCode
        val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText().orEmpty()
        if (code !in 200..299) throw TitliGiftException.fromJson(body, code)
        body
    } finally {
        conn.disconnect()
    }
}
