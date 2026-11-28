# Titli Video SDK for Android

Native Kotlin SDK for metered 1:1 audio and video calls, with a prebuilt Jetpack Compose call screen.
Version 0.2.0 · minSdk 24 · compileSdk 35 · Java 17 · built on the open-source [LiveKit Android SDK](https://github.com/livekit/client-sdk-android) (Apache-2.0).

Two ways to use it:

- **Quick mode** (new in 0.2.0): put your **App Key** in the app and make calls. No backend.
- **Secure mode** ([Production hardening](#production-hardening-optional-secure-mode)): your backend holds the API key
  and mints a token per call. Every existing API keeps working unchanged, and both modes can be used side by side.

Billing happens on our servers from the media server's own join and leave events.

## Quick mode: add your App Key, make a call in 5 minutes

1. Console → **Projects** → your project → **Quick mode**: switch it on, add your package name (and, recommended, the
   SHA-256 of your signing certificate), set the caps, and copy the App Key (`tak_…`).
2. [Install](#install) the SDK.
3. Initialise it once with the signed-in user, start a call, and show the call screen:

```kotlin
import com.titliapp.videosdk.TitliCallType
import com.titliapp.videosdk.TitliVideo
import com.titliapp.videosdk.TitliVideoException
import com.titliapp.videosdk.ui.TitliCallScreen

// Application.onCreate, or after sign-in. userId is YOUR user id (letters, digits, _ . : @ -, up to 128).
TitliVideo.init(context, appKey = "tak_…", userId = "user-42", userName = "Asha")

// Caller (ask for RECORD_AUDIO and CAMERA first, as for any call):
lifecycleScope.launch {
    try {
        val call = TitliVideo.startCall(type = TitliCallType.VIDEO)
        sendToTheOtherPerson(call.callId!!)          // your push, your chat, or Titli Chat calls (does it for you)
        setContent { TitliCallScreen(call = call, onClose = { finish() }) }
    } catch (e: TitliVideoException) {
        showError(e.userMessageFor() ?: "The call could not start.") // a sentence ready for your user (Hindi too)
    }
}

// The other person, with the call id:
val call = TitliVideo.joinCall(callId)               // role USER by default; joinCall(callId, TitliCallRole.HOST)
setContent { TitliCallScreen(call = call, onClose = { finish() }) }
```

`startCall` creates the call (this user pays) and joins it; `joinCall` joins an existing one. Both return the same
connected `TitliCall` as `TitliCall.join`, with `callId` set. `TitliVideo.setUser(userId, userName)` switches the
signed-in user. Options: `apiBase` (default `https://api-videosdk.titliapp.com`; for a DEV project
`https://dev-api-videosdk.titliapp.com`) and `deviceId` (default: a random UUID kept in SharedPreferences).

The SDK fills the headers itself: `X-Titli-App-Key`, `X-Titli-User`, `X-Titli-Platform: android`, `X-Titli-App`
(your package name), `X-Titli-App-Cert` (SHA-256 of the signing certificate, read through `PackageManager`),
`X-Titli-Device` and `X-Titli-SDK`. It never sends an `Authorization` header with an App Key.

### Everything else from the app

All suspend functions; they return the API's JSON answer (`org.json.JSONObject`) unless noted.

| Namespace | Functions |
|---|---|
| `TitliVideo` | `init`, `setUser`, `startCall(type, options, listener)`, `joinCall(callId, role, options, listener)`, `config()` (`TitliClientConfig`: features, Quick-mode caps, minutes left today, products) |
| `TitliVideo.calls` | `create(type)`, `token(callId, role)`, `get`, `end`, `list(status, limit, before)` (calls this user took part in), `removeParticipant`, `muteParticipant` (the creator only) |
| `TitliVideo.liveHosts` | `hosts(q)`, `host(hostRef)`, `directHosts(q)`, `startCall(hostRef, type, listing)` (create + connect, returns `TitliCall`), `create`, `get`, `end`, `list`, `sendGift(callId, giftId, count)` |
| `TitliVideo.liveStreams` | `list(type)`, `watch(ref)` (join + connect as a viewer, returns `TitliCall`), `join`, `token(ref)`, `leave(ref)`, `comments(ref)`, `comment(ref, text)`, `sendGift(ref, giftId, count)`, `report(ref, reason)`, `gifts()` |
| `TitliVideo.gifts` | `list()`, `catalog()` (`TitliGiftCatalog`), `history()`, `get(id)` |

`end_user_id` / `payer_end_user_id` are filled with the signed-in user; a gift send without `clientRequestId` gets a
new UUID. In a call from `liveHosts.startCall` or `liveStreams.watch` the gift button and sheet of `TitliCallScreen`
work **without a send handler**: the SDK loads the gift list and sends through Quick mode (pass your own
`TitliCallOptions(giftCatalog, onSendGift)` to override).

### Errors (Quick mode)

Every `TitliVideo` function throws `TitliVideoException` with `errorCode`, `userCode`, `userMessage`,
`userMessageHi`, `message` (for developers) and `httpStatus`. Show `userMessage` (or `userMessageFor()`, which picks
Hindi on a Hindi device) to your user as is.

| `errorCode` | `userCode` | HTTP | Meaning |
|---|---|---|---|
| `APP_KEY_INVALID` | `AK-401` | 401 | The key is missing, wrong, rotated away or disabled |
| `QUICK_MODE_OFF` | `QM-403` | 403 | Quick mode is off for the project, or paused |
| `APP_NOT_ALLOWED` | `AB-403` | 403 | Package name or signing certificate not on the key's allowlist |
| `QUICK_DAILY_CAP_REACHED` | `QC-402` | 402 | The project's Quick-mode daily spend cap is reached |
| `END_USER_DAILY_LIMIT` | `UM-429` | 429 | This user used today's minutes (also an `end_reason` when a call is cut) |
| `FORBIDDEN` | `FB-403` | 403 | Acting as another user, or on a call the user is not in |
| `RATE_LIMITED` | `RL-429` | 429 | Too many requests from this device or network |
| `NETWORK_ERROR` | | | No answer arrived |
| `NOT_INITIALIZED` | | | `TitliVideo.init` was not called |

The SDK never repeats a 4xx except 429 (it waits `Retry-After`, up to 30 s) and backs off 1 s, 2 s, 4 s on a 5xx.

### Is the App Key safe in the app?

The App Key is **publishable, not a secret**: anyone can read it from your APK. It can only reach the end-user
routes, never balances, reports, keys or settings. Its binding to your package name and signing certificate is a
**deterrent, not a lock**: a determined attacker can send the same headers. What limits the damage are the
Quick-mode caps you set in the console (daily spend, minutes per user per day, longest call). For strict control
(your own sign-in check before every call), use Secure mode below; you can switch at any time without changing the
call UI.

## Install

The SDK is published on [JitPack](https://jitpack.io/#titli-video-sdk/titli-video-sdk-android), built from the
tagged source in [github.com/titli-video-sdk/titli-video-sdk-android](https://github.com/titli-video-sdk/titli-video-sdk-android).

```kotlin
// settings.gradle.kts
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") // this SDK, and LiveKit's audioswitch dependency
    }
}

// app/build.gradle.kts
dependencies {
    implementation("com.github.titli-video-sdk:titli-video-sdk-android:0.2.0")
}
```

If your build cannot reach JitPack, the same AAR is in the console under **SDK downloads** as a local Maven folder:
add `maven { url = uri("vendor/titli/maven") }` and use `implementation("com.titliapp.videosdk:titli-video-sdk:0.2.0")`.

Your app module needs `compileSdk` 35 or newer, `minSdk` 24 or newer, Java 17 and `buildFeatures { compose = true }`
with the Kotlin Compose compiler plugin. The SDK is built with Kotlin 2.2.20 and brings LiveKit Android 2.30.0 and
Compose (BOM 2024.12.01: `ui`, `foundation`, `material3`) as transitive dependencies.

The SDK's manifest already declares `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO`, `CAMERA`,
`MODIFY_AUDIO_SETTINGS`, `BLUETOOTH` (up to Android 11), `BLUETOOTH_CONNECT`, `FOREGROUND_SERVICE`,
`FOREGROUND_SERVICE_MICROPHONE`, `FOREGROUND_SERVICE_CAMERA`, `POST_NOTIFICATIONS`, `WAKE_LOCK` and the
`TitliCallService` (`foregroundServiceType="microphone|camera"`). They merge into your app automatically; the camera
and microphone are declared as optional hardware features, so the app stays installable on devices without them.

## Production hardening (optional): Secure mode

1. Your **backend** holds the project API key (`key_id` + `key_secret`) from the Titli Video SDK console.
2. When a user starts a call, your backend calls `POST /v1/calls`, then `POST /v1/calls/{call_id}/tokens` once per participant.
3. Your backend sends the `token` and `livekit_url` to the app.
4. The app joins with `TitliCall.join(...)` or shows `TitliCallScreen(url, token)`.

Never put the key secret in the app. A server-minted token also works after `TitliVideo.init`.

### Quickstart (prebuilt UI)

```kotlin
import com.titliapp.videosdk.ui.TitliCallScreen
import com.titliapp.videosdk.ui.TitliTheme

// `livekitUrl` and `token` come from YOUR backend.
setContent {
    TitliCallScreen(
        url = livekitUrl,
        token = token,
        title = "Asha",                                   // the other person's name
        theme = TitliTheme(brandColor = Color(0xFF6D4AFF)),
        onEnded = { reason -> /* analytics */ },
        onClose = { finish() },
    )
}
```

The screen explains and asks for microphone (and camera) permission, joins, and shows the call. Audio-call tokens
(`type: "audio"`) automatically get the audio layout.

### Core API (build your own UI)

```kotlin
val call = TitliCall.join(
    context, livekitUrl, token,
    TitliCallOptions(audioOnly = false, quality = TitliVideoQuality.AUTO),
)

lifecycleScope.launch {
    call.events.collect { e ->
        when (e) {
            is TitliCallEvent.ParticipantJoined -> {}
            is TitliCallEvent.ParticipantLeft -> {}
            is TitliCallEvent.ConnectionStateChanged -> {}
            TitliCallEvent.Reconnecting, TitliCallEvent.Reconnected -> {}
            is TitliCallEvent.CallEnded -> {} // e.reason, e.serverReason
            is TitliCallEvent.Error -> {}     // e.error
        }
    }
}

call.toggleMicrophone()      // suspend
call.toggleCamera()          // suspend
call.switchCamera()
call.toggleSpeaker()         // loudspeaker <-> earpiece
call.setQuality(TitliVideoQuality.MEDIUM)  // capped by call.maxQuality
call.leave()                 // suspend
call.release()               // when your UI is gone
```

Render video with `TitliVideoView(call, track)` (Compose). Java callers can pass a `TitliCallListener` to `join`.

| State (`StateFlow`) | Meaning |
|---|---|
| `state` | `CONNECTING`, `CONNECTED`, `RECONNECTING`, `ENDED` |
| `participants` | Other people: `identity`, `name`, `isHost`, `isMicrophoneEnabled`, `isCameraEnabled`, `videoTrack` |
| `isMicrophoneEnabled`, `isCameraEnabled`, `isSpeakerOn` | This device |
| `quality` / `maxQuality` | Quality in use / server cap from the token (`max_video_resolution`) |
| `localVideoTrack` | Self view |
| `duration` | Seconds since the other person joined (display only) |
| `endReason`, `serverReason` | Why the call ended |

### Options

| Option | Default | |
|---|---|---|
| `audioOnly` | `false` | Forced on when the token allows only the microphone |
| `startWithMicrophone` / `startWithCamera` | `true` | |
| `frontCamera` | `true` | |
| `speakerOn` | `null` | `null` = speaker for video, earpiece for audio. Headsets win |
| `quality` | `AUTO` | `LOW` 360p, `MEDIUM` 540p, `HIGH` 720p, `FULL` 1080p; never above the server's cap |
| `foregroundService` | `true` | Ongoing notification while the call runs |
| `notificationTitle` | `null` | Defaults to the other person's name |

### End reasons

| Reason | When |
|---|---|
| `HUNG_UP` | This device called `leave()` |
| `ENDED_BY_SERVER` | Your backend ended the call, the balance reached zero, the maximum duration was hit, or an operator ended it (kill switch). The exact `end_reason` is in the `call.ended` webhook and `GET /v1/calls/{id}` |
| `REMOVED` | Your backend removed this participant |
| `JOINED_ELSEWHERE` | The same `end_user_id` joined from another device |
| `CONNECTION_LOST` | The network dropped and did not recover |
| `FAILED_TO_CONNECT` | Bad/expired token or no network |

`serverReason` (on `TitliCallEvent.CallEnded` and the `serverReason` flow) carries the server's public reason when it
wrote one into the room before closing it: `balance_zero`, `kill_switch`, `vendor_end`, `operator_end`,
`vendor_suspended`, `max_duration`, `idle`, or `call_ended` (someone rejoined a call that had already ended). It can be
null; your backend always has the exact `end_reason`. The mapping is in [SDK overview](https://videosdk.titliapp.com/sdk).

### Errors

`TitliCall.join` throws `TitliException`; read `e.error`:

| `TitliError` | How it arrives | What to do |
|---|---|---|
| `InvalidToken` | `join` throws | Pass the `token` string from `POST /v1/calls/{id}/tokens` unchanged |
| `TokenExpired` | `join` throws (checked before connecting) | Ask your server for a new token. Tokens can be used to join for 10 minutes by default (`ttl_seconds`, 30 to 3600) |
| `ConnectionFailed(message)` | `join` throws | Check the network and that `url` is the `livekit_url` you were given |
| `PermissionDenied(kind)` | `TitliCallEvent.Error`; the call stays connected with that device off | Ask for `RECORD_AUDIO` / `CAMERA`, then call `setMicrophoneEnabled(true)` / `setCameraEnabled(true)` |
| `AudioOnly` | `TitliCallEvent.Error` from `setCameraEnabled(true)` | The call is an audio call; create a `"type": "video"` call for video |
| `MediaFailed(message)` | `TitliCallEvent.Error` | The camera or microphone could not start (in use by another app, hardware error) |

```kotlin
val call = try {
    TitliCall.join(context, livekitUrl, token)
} catch (e: TitliException) {
    when (e.error) {
        TitliError.TokenExpired -> { /* fetch a new token from your server and join again */ }
        TitliError.InvalidToken -> { /* a bug on your side: log it */ }
        else -> { /* ConnectionFailed: show "check your connection" */ }
    }
    return
}
```

## Permissions and background

- Ask for `RECORD_AUDIO` (and `CAMERA` for video) before `join`, or use the prebuilt screen, which does it.
  Suggested rationale: "The other person needs to see and hear you. Your camera and microphone are only used during this call."
- `TitliCallService` keeps the call alive in the background with an ongoing notification (timer + End). On Android 14+
  the service type is `microphone` (plus `camera` while the camera is on) and only types whose permission is granted are used.
  It must be started while your app is in the foreground, which `join` does.
- Android 13+: `POST_NOTIFICATIONS` is requested by the prebuilt permission screen; without it the call still works but
  the notification is hidden.
- Swiping the app away ends the call.

## Strings and theme

All UI strings are Android resources prefixed `titli_` (`res/values/titli_strings.xml`); override any of them in your
app's `strings.xml` to change or translate them. `TitliTheme(brandColor, appearance = SYSTEM | LIGHT | DARK)`.

## ProGuard / R8

Consumer rules ship in the AAR (`consumer-rules.pro`); nothing to add.

## Incoming calls (Titli Chat)

`TitliIncomingCall.fromPush(remoteMessage.data)` (null for chat-message pushes) and
`TitliIncomingCallNotifier.show(context, invite, CallActivity::class.java)` ring with a call-style notification
(full-screen over the lock screen when your app holds `USE_FULL_SCREEN_INTENT`, otherwise heads-up with Answer /
Decline). The activity gets `ACTION_ANSWER` / `ACTION_DECLINE` / `ACTION_INCOMING`; read the invite with
`TitliIncomingCall.fromIntent(intent)`. Full example: [Chat SDK for Android docs](https://videosdk.titliapp.com/docs/chat/android). The sample rings a demo invite with
`adb shell am start -n com.titliapp.videosdk.sample/.MainActivity --ez simulateIncoming true`.

## Sample

`sample/` is a Compose app. **Quick mode** (default): enter the App Key and a user id, then Start call (the call id is
copied to the clipboard), Join call with a call id from the other phone, or Call a host (Live Hosts, gifts included).
**Secure mode**: enter your token endpoint (returns `{ token, livekit_url }`) or paste them, pick audio/video, join.

```sh
./gradlew :sample:installDebug
adb shell am start -n com.titliapp.videosdk.sample/.MainActivity -e app_key "tak_…" -e user_id user-42 [-e call_id …]
adb shell am start -n com.titliapp.videosdk.sample/.MainActivity -e url "wss://…" -e token "eyJ…" -e title Asha
```

## Live Hosts

Quick mode: `TitliVideo.liveHosts.startCall(hostRef = null, type = TitliCallType.VIDEO)` creates the call and
connects (gifts work without a handler). Secure mode: the same join works for Live Hosts calls (your users calling Titli hosts): your server calls
`POST /v1/live-hosts/calls` and returns `livekit_url` and `token`; join with `TitliCallScreen(livekitUrl, token)` or `TitliCall.join(context, livekitUrl, token, options)`.
No SDK change is needed. See [Live Hosts docs](https://videosdk.titliapp.com/docs/live-hosts). To let the user send the host a gift during the call, see [Gifts](#gifts).

## Viewer mode (Live Streamers Pool)

Watch a Titli host's live stream inside your app. The host's video and audio are relayed into a room `ls_<id>` as the participant `ls_host`. A viewer publishes nothing: no camera or microphone prompt, no local preview. The prebuilt screen shows her video full-screen with a small Titli watermark, the latest chat lines, gift toasts, a host-away banner, the viewer count, a leave button and an end message.

Quick mode: `val call = TitliVideo.liveStreams.watch(streamRef)` joins as a viewer and connects; show it with
`TitliCallScreen(call = call)`. Steps 1 and 2 below are the Secure-mode way.

### 1. Get a viewer token on your server

Your backend (never the app) asks for a viewer token for one of your users:

```sh
curl -u "$TITLI_KEY_ID:$TITLI_KEY_SECRET" -X POST \
  https://api-videosdk.titliapp.com/v1/live-streams/<stream_ref>/join \
  -H 'Content-Type: application/json' \
  -d '{"end_user_id":"user_1001","name":"Ravi"}'
# -> {"viewer_id":"…","token":"eyJ…","livekit_url":"wss://…","room":"ls_…","expires_at":"…"}
```

`stream_ref` comes from `GET /v1/live-streams`. Send `livekit_url` and `token` to the app. The token is
subscribe-only (LiveKit grant `canPublish:false`, `canPublishData:false`, `canSubscribe:true`); the SDK sees that
and joins in viewer mode. Billing runs per second on our servers while the viewer is in the room and the host is on
air. Renew with `POST /v1/live-streams/:ref/token` before `expires_at`; call `…/leave` when the user closes the live.
Comments and gifts go through your server too (`…/comments`, `…/gifts`); they come back to every viewer as live events.

### 2. Join as a viewer

```kotlin
// Prebuilt flow: no permission screen for a viewer token.
TitliCallScreen(url = livekitUrl, token = viewerToken, onClose = { finish() })

// Or the core API:
val call = TitliCall.join(context, livekitUrl, viewerToken,
    TitliCallOptions(mode = TitliCallMode.VIEWER), // optional: detected from the token
    object : TitliCallListener {
        override fun onLiveEvent(event: TitliLiveEvent) {
            if (event is TitliLiveEvent.Gift) Log.d("live", "${event.from.name} sent ${event.gift.count} x ${event.gift.name}")
        }
    })
setContent { TitliCallScreen(call, onLiveEvent = { /* … */ }, onClose = { finish() }) }
```

State and events: `call.isViewer`, `liveEvents: SharedFlow<TitliLiveEvent>`, and `StateFlow`s `liveHost`,
`liveViewers`, `liveHostAway`, `liveChat`, `liveEnd`. `TitliLiveEvent` is a sealed class (`Chat`, `Gift`,
`HostAway`, `HostBack`, `Viewers`, `Ended`, `Kicked`); `TitliCallListener.onLiveEvent` has an empty default.
Helpers: `TitliTokenInfo.isViewerToken(token)`, `TitliLiveEvent.parse(bytes)`, `TitliLive.TOPIC`.
A viewer needs no runtime permission and runs no foreground service. Texts are string resources
(`titli_live_*`); override them in your app.

### Live events

LiveKit data messages on topic `titli.live`, JSON `{type, …}`. Unknown types and malformed messages are ignored.

| type | fields | the prebuilt screen |
|---|---|---|
| `chat` | `id`, `at`, `from:{name, role}`, `text` (`role` = `host`, `viewer` or `partner`) | shows the last 5 lines |
| `gift` | `id`, `at`, `from:{name, role, endUserId}`, `gift:{giftId, name, iconUrl, animationUrl, count}` | toast "name sent N x Gift" |
| `host_away` / `host_back` | none | shows / clears the "host stepped away" banner |
| `viewers` | `viewers` (count) | viewer count in the top bar |
| `ended` | `reason` (`host_ended`, `admin_terminated`, …) | end message, then leaves after 3 s |
| `kicked` | `reason` | "removed" message, then leaves after 3 s |

In a 1:1 call only `gift` arrives (the gift your user sent, see [Gifts](#gifts)); everything else about call mode is
unchanged.

## Gifts

Your user can send a gift to the Titli host they are in a call with, or whose live they are watching.

**Quick mode:** nothing to build. In a call from `TitliVideo.liveHosts.startCall` or `TitliVideo.liveStreams.watch`
the SDK loads the gift list and sends gifts with the App Key, so the gift button of `TitliCallScreen` (and
`TitliGiftSheet`) works without a send handler. `TitliVideo.gifts.history()` lists this user's sends.

**Secure mode:** the SDK never holds your API key, so gifts are listed and sent by **your server**; the app gets the
list from your backend, shows it, and asks your backend to send. Full reference: [Gifts docs](https://videosdk.titliapp.com/docs/gifts).

### 1. Your server (Node 20+)

```js
const API = 'https://api-videosdk.titliapp.com';
const AUTH = 'Basic ' + Buffer.from(`${process.env.TITLI_KEY_ID}:${process.env.TITLI_KEY_SECRET}`).toString('base64');
const titli = async (method, path, body) => {
  const r = await fetch(API + path, { method, headers: { Authorization: AUTH, 'Content-Type': 'application/json' }, body: body && JSON.stringify(body) });
  return { status: r.status, body: await r.json().catch(() => ({})) };
};

// The gift list for the app. Pass on only what your user needs: never send `cost` or `you_keep` to the app.
app.get('/gifts', async (req, res) => {
  const { body } = await titli('GET', '/v1/gifts');
  res.json({
    enabled: body.enabled, version: body.version, currency: body.currency, max_count: body.max_count,
    gifts: (body.gifts || []).map(({ gift_id, name, icon_url, animation_url, category, price, currency, hidden }) =>
      ({ gift_id, name, icon_url, animation_url, category, price, currency, hidden })),
  });
});

// Refusals that are made before anything is debited: the gift was not sent and never will be for this request.
// gift_idempotency_conflict is NOT one of them: that ID belongs to an earlier gift, which stands. Never refund on it.
const REFUSED = new Set(['gifts_disabled', 'gift_unavailable', 'gift_price_changed', 'gift_host_unavailable',
  'gift_not_in_session', 'insufficient_balance', 'invalid_request']);

// Send one gift in a Live Hosts call. For a live stream: POST /v1/live-streams/:stream_ref/gifts with end_user_id added.
app.post('/calls/:callId/gifts', async (req, res) => {
  const { gift_id, count = 1, client_request_id } = req.body;
  // 1. Check that this call belongs to the signed-in user. Take the price from YOUR OWN current gift list (cache
  //    GET /v1/gifts on your server), never from the app, and charge YOUR user price x count in your own wallet.
  const gift = (await currentGifts()).find((g) => g.gift_id === gift_id);
  if (!gift) return res.status(400).json({ error: { code: 'gift_unavailable' } });
  if (!Number.isInteger(count) || count < 1) return res.status(400).json({ error: { code: 'invalid_request' } });
  //    The charge is keyed by client_request_id and remembers what it was for (call, gift, count). A repeat of the
  //    same gift charges nothing more. The same ID for another gift, count or call is refused HERE, before anything
  //    is charged or sent: charge() answers false, and nothing is refunded (the earlier gift stands).
  const what = `${req.params.callId}/${gift_id}/${count}`;
  if (!(await myWallet.charge(req.user, gift.price * count, { id: client_request_id, what }))) {
    return res.status(409).json({ error: { code: 'gift_idempotency_conflict' } });
  }
  // 2. Ask us. Pass the app's client_request_id through unchanged, and always send the price you charged as
  //    expected_price: if it is no longer the current price, nothing is sent and you get gift_price_changed.
  let r;
  try {
    r = await titli('POST', `/v1/live-hosts/calls/${req.params.callId}/gifts`,
      { gift_id, count, client_request_id, expected_price: gift.price });
  } catch {
    // No answer (timeout, network): the outcome is unknown. KEEP the payment; the app repeats with the same ID.
    return res.status(504).json({ error: { code: 'unknown' } });
  }
  const err = r.body.error;
  if (r.status < 400) {
    // 201 sent, 200 replay, or 202 pending. Pending: KEEP the payment; `gift.sent` or `gift.failed` follows.
    return res.status(r.status).json({ id: r.body.id, status: r.body.status });
  }
  // 3. Give your user the money back ONLY when the answer says "refunded": true, or it is a refusal before any
  //    debit (a 4xx with one of the codes above). On 429 and 5xx without "refunded" the gift may still be delivered
  //    and billed: KEEP the payment, and let the app repeat with the SAME client_request_id.
  const refunded = r.body.refunded === true || (err && err.refunded === true);
  if (refunded || (r.status < 500 && r.status !== 429 && err && REFUSED.has(err.code))) {
    await myWallet.refund(req.user, client_request_id);
  }
  const { code, user_message, user_message_hi, user_code, price, legacy_code } = err || {};
  res.status(r.status).json({ error: { code, user_message, user_message_hi, user_code, price, legacy_code, refunded } }); // nothing else goes to the app
});

// Webhooks: the outcome of a send that was pending, or whose answer you never got.
app.post('/titli/webhook', async (req, res) => {
  // Verify the Titli-Signature header first ([REST API reference](https://videosdk.titliapp.com/docs/rest-api)).
  const { event, data } = req.body;
  if (event === 'gift.sent') await myWallet.confirm(data.gift.client_request_id);   // the payment stands
  if (event === 'gift.failed' && data.refunded) await myWallet.refundByRequestId(data.gift.client_request_id);
  res.sendStatus(200);
});
```

**When your user gets their money back.** Only in three cases: the answer carries `"refunded": true`; the answer is
a refusal before any debit (a 4xx with `gifts_disabled`, `gift_unavailable`, `gift_price_changed`,
`gift_host_unavailable`, `gift_not_in_session`, `insufficient_balance` or
`invalid_request`); or the `gift.failed` webhook arrives (`{ gift, refunded: true }`). On `429`, a `5xx` without
`"refunded": true`, a timeout or `202 pending`, keep the payment and repeat the request with the **same**
`client_request_id` (or wait for `gift.sent` / `gift.failed`): the gift may still be delivered. A pending send is
not refunded after a time limit; it stays held until it is confirmed or refused.
`409 gift_idempotency_conflict` is never a reason to give money back: that `client_request_id` belongs to an
earlier gift, and that gift stands. Refuse it on your server before you charge, as the code above does.

The answers of call create (`POST /v1/live-hosts/calls`) and stream join carry `gifts: { enabled, version }`: pass it
to the app and give it to `call.gifts.applyBrief(…)`, which switches gifts on or off, keeps the list the app has, and
returns true when `version` is not the one the app has (reload the list then).

### 2. The app

```kotlin
// Prebuilt screen: the gift button and its sheet appear only when the list has gifts and a sender is set.
TitliCallScreen(
    url = livekitUrl, token = token, title = "Asha", onClose = { finish() },
    giftCatalog = TitliGiftCatalog.parse(giftsJsonFromYourBackend),
    onSendGift = TitliGiftSender { request ->
        // YOUR backend call. request.toJson() = { gift_id, count, client_request_id, expected_price }
        val (status, body) = myBackend.post("/calls/$callId/gifts", request.toJson())
        if (status >= 400) throw TitliGiftException.fromJson(body, status)
        body                                             // your backend's JSON: a 202 "status":"pending" is seen by the SDK
    },
    onGiftsReloadNeeded = { error -> reloadGifts() },    // a gift is gone or its price changed: fetch the list again
    onLiveEvent = { e -> if (e is TitliLiveEvent.Gift) playAnimation(e.gift.animationUrl, e.gift.count) },
)

// Core API (your own UI): the same controller lives on every call.
call.gifts.setCatalog(giftsJsonFromYourBackend)          // or a TitliGiftCatalog; call again for a newer version
if (call.gifts.applyBrief(briefJson)) reloadGifts()      // { enabled, version } of call create / stream join; keeps the list
call.gifts.sendHandler = TitliGiftSender { request -> /* your backend call, as above */ }
val gift = call.gifts.gifts.value.first()                // TitliGift: giftId, name, iconUrl, animationUrl, category, price, currency
try {
    call.gifts.send(gift, count = 2)                     // suspend; returns what your sender returned
} catch (e: TitliGiftException) {
    when (e.code) {
        TitliGiftErrorCode.GIFT_UNAVAILABLE, TitliGiftErrorCode.GIFT_PRICE_CHANGED -> reloadGifts() // call.gifts.needsReload is true
        TitliGiftErrorCode.GIFT_HOST_UNAVAILABLE, TitliGiftErrorCode.GIFT_NOT_IN_SESSION -> { /* the call or live is over */ }
        else -> if (e.retryable) { /* outcome unknown: the next send of this gift and count reuses the ID */ }
    }
    // userMessageFor() is error.user_message, or error.user_message_hi (Hindi) when the device language is Hindi
    show(e.userMessageFor() ?: "This gift could not be sent. Please try again.")
}
```

- `call.gifts`: `StateFlow`s `catalog`, `gifts` (hidden ones left out), `enabled`, `canSend`, `sending`, `needsReload`;
  `version`, `currency`, `maxCount`, `find(giftId)`, `lastRequest`, `lastError`, `pendingRequest`, `sessionEnded`,
  `onGiftsReloadNeeded`. `TitliCallOptions(giftCatalog, onSendGift, onGiftsReloadNeeded)` sets them at join.
- `send` is a suspend function and is cancelled with its coroutine. From UI code use
  `call.gifts.launchSend(gift, count, onSuccess = { … }, onError = { … })`: it runs in the controller's own scope, so
  a send is not stopped when the screen goes away, and it returns false while a send is still running (a double tap
  is one gift). The prebuilt sheet uses it.
- Every send gets a new `client_request_id` (a UUID, `request.clientRequestId`). A repeat of the same gift and count
  reuses the ID while the outcome of the previous send is not known (`call.gifts.pendingRequest`): it was answered
  `"status": "pending"` (202), it was cancelled, or it failed with `retryable == true` (no usable answer, 429, 5xx).
  A send that did reach the server is then never charged twice. An error with `refunded == true` is final
  (`retryable` is false) and the next send gets a new ID. When your backend learns the outcome another way
  (`gift.sent` / `gift.failed`), call `call.gifts.clearPending()`; in a 1:1 call the `gift` event does it for you.
  You can also pass your own ID: `send(gift, count, clientRequestId)`.
- After the call or live has ended, `send` refuses at once with `GIFT_NOT_IN_SESSION` and your sender is not called;
  `canSend` turns false, so the prebuilt button and sheet go away.
- `count` is 1 to `call.gifts.maxCount` (`max_count` of the list your backend relays; 99 when it is missing).
- A list without `enabled` is off. `setCatalog` with the short `{ enabled, version }` object never empties the
  list: it behaves like `applyBrief`. `isStale(brief)` only compares versions.
- After `GIFT_PRICE_CHANGED` the gift in `call.gifts.gifts` carries the new price from the error, so the sheet shows
  it and the next tap on Send confirms it; `needsReload` is true and `onGiftsReloadNeeded` is called (also after
  `GIFT_UNAVAILABLE`).
- Prices: `formatGiftPrice` shows USD with 2 to 6 decimals (`$1.62`, `$2.00`, `$0.010811`) and INR with up to 4
  (`₹150`, `₹12.5`).
- `TitliGiftErrorCode`: `INSUFFICIENT_BALANCE`, `GIFTS_DISABLED`, `GIFT_UNAVAILABLE`, `GIFT_PRICE_CHANGED`,
  `GIFT_PRICE_BELOW_COST`, `GIFT_HOST_UNAVAILABLE`, `GIFT_IDEMPOTENCY_CONFLICT`, `GIFT_NOT_IN_SESSION`, `RATE_LIMITED`,
  `PARTNER_UNAVAILABLE` (HTTP 503; `SERVICE_UNAVAILABLE` is its deprecated alias), `INVALID_REQUEST`, `UNKNOWN`.
  `TitliGiftException` also has `userCode`, `status`, `price` (the new price after `GIFT_PRICE_CHANGED`), `refunded`,
  `legacyCode` (`error.legacy_code`) and `request`.
- The gift event: a sent gift comes back as `TitliLiveEvent.Gift` (`liveEvents` / `onLiveEvent`), in a 1:1 call to
  the sender's own app (also when a pending send is confirmed later) and in a live to every viewer. `gift.animationUrl` is filled from the list on `call.gifts` when
  the message has none. The prebuilt screens show a short line ("You sent 2 x Rose"); play the animation yourself.
- Your own sheet: `TitliGiftSheet(call, visible, onDismiss = { … }, onGiftsReloadNeeded = { … })` is the same sheet
  as a standalone composable.
  Texts are the `titli_gift_*` string resources; colours follow `TitliTheme`.

## Links

- Website and docs: https://videosdk.titliapp.com
- Console (API keys): https://console-videosdk.titliapp.com
- Samples: https://github.com/titli-video-sdk
- Issues: https://github.com/titli-video-sdk/titli-video-sdk-android/issues
- Contact: hello@titliapp.com
