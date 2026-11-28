# Changelog

## 0.2.0

- Quick mode (App Key, no backend): `TitliVideo.init(context, appKey, userId, userName = null, apiBase = DEFAULT_API_BASE,
  deviceId = null)`, `setUser`, suspend `startCall(type, options, listener)` and `joinCall(callId, role, options,
  listener)` returning the connected `TitliCall` (new `callId` property), `config()` (`TitliClientConfig`), and the
  namespaces `calls`, `liveHosts`, `liveStreams`, `gifts` over the `/v1/client/*` routes. New `TitliCallType`,
  `TitliCallRole`, and one error type `TitliVideoException` (`errorCode`, `userCode`, `userMessage`, `userMessageHi`,
  `message`, `httpStatus`, `userMessageFor`). Headers `X-Titli-App-Key`, `X-Titli-User`, `X-Titli-Platform`,
  `X-Titli-App` (package name), `X-Titli-App-Cert` (SHA-256 of the signing certificate via `PackageManager`),
  `X-Titli-Device` (UUID in SharedPreferences), `X-Titli-SDK`; never `Authorization`. Retry: 429 waits `Retry-After`,
  5xx backs off 1 s, 2 s, 4 s, other 4xx are final. `HttpURLConnection`, no new dependency.
- Gifts in Quick mode: in calls from `liveHosts.startCall` and `liveStreams.watch` the gift list and the sends go through
  the App Key, so the gift button and `TitliGiftSheet` work without a send handler.
- Sample: Quick mode by default (App Key, Start / Join call, Call a host); Secure mode kept as the alternative.
- Secure mode is unchanged; every existing API keeps working.
- Viewer mode for Live Streamers Pool: `TitliCall.join` with a viewer token (or `TitliCallOptions(mode = VIEWER)`)
  publishes nothing, needs no permission and runs no foreground service. `liveEvents` flow, `TitliCallListener.onLiveEvent`
  (default no-op), `StateFlow`s `liveHost`, `liveViewers`, `liveHostAway`, `liveChat`, `liveEnd`. Leaves 3 s after
  `ended` / `kicked`.
- Prebuilt Compose viewer layout in `TitliCallScreen` (no permission screen for viewer tokens); `titli_live_*` strings;
  `TitliEndedView(message = …)`. `TitliTokenInfo.canPublish`, `canPublishData`, `isViewerToken`. Call mode is unchanged.
- Gifts (2026-11-28): `call.gifts` (`TitliGifts`) with `setCatalog`, `sendHandler` (`TitliGiftSender`, your backend
  call), `send(gift, count, clientRequestId?)` and the `StateFlow`s `catalog`, `gifts`, `enabled`, `canSend`, `sending`,
  `needsReload`. Models `TitliGift`, `TitliGiftCatalog` (`parse` / `fromJson` of the list your server relays from
  `GET /v1/gifts`), `TitliGiftRequest` (`toJson`), `TitliGiftErrorCode`, `TitliGiftException` (`fromJson`, `userMessage`,
  `userMessageHi`, `userMessageFor(language)`: the gift sheet shows the Hindi sentence when the app runs in Hindi,
  `retryable`), `formatGiftPrice`. A new `client_request_id` (UUID) per send; the same gift and
  count sent again reuses it only while the outcome is not known (no answer, 429, a 5xx without `refunded`, or `pending`).
- Optional gift button and bottom sheet in `TitliCallScreen` (call and viewer layouts), shown only when a gift list
  with gifts and a send handler are set: new parameters `giftCatalog`, `onSendGift` (and `onLiveEvent` on the
  url/token overload); `TitliCallOptions.giftCatalog` / `onSendGift`; standalone `TitliGiftSheet`; `titli_gift_*` strings.
- The `gift` live event now also arrives in 1:1 calls (the gift your user sent), through `liveEvents` and
  `TitliCallListener.onLiveEvent`. `TitliLiveGift.animationUrl` and `TitliLiveSender.endUserId` added.
- Fixed: live events are read as the server sends them (`gift_id`, `icon_url`, `animation_url`, and `count` on the
  `viewers` event); the camelCase names are still accepted. `TitliLiveGift.coins` is removed from the model: it is
  not read from any message, is always 0, and stays only as a deprecated field for source compatibility.
- Gifts, audit round 1:
  - `send` refuses with `GIFT_NOT_IN_SESSION` once the call or live has ended (`sessionEnded`); `canSend` turns false.
  - `TitliGiftException.retryable` is false whenever `refunded` is true (final answer, new ID next time) and true
    for an unknown outcome: no answer, 429, 5xx / `partner_unavailable` without `refunded`. A result with
    `"status": "pending"` keeps the ID too (`pendingRequest`, `clearPending()`, `TitliGifts.isPendingResult`).
  - `launchSend(gift, count, clientRequestId?, onSuccess, onError)`: the send runs in the controller's scope (not
    cancelled when the screen leaves) with a synchronous guard against a second tap. `TitliGiftSheet` uses it.
  - `applyBrief(brief)` / `isStale(brief)` for the short `{ enabled, version }` object; `setCatalog` with it no
    longer empties the list (`TitliGiftCatalog.isBrief`).
  - `onGiftsReloadNeeded` on `call.gifts`, `TitliCallOptions`, `TitliCallScreen` and `TitliGiftSheet`; after
    `GIFT_PRICE_CHANGED` the list shows the new price from the error.
  - `maxCount` from the list's `max_count` (`TitliGiftCatalog.maxCount`, fallback 99) replaces the fixed 99.
  - A list without `enabled` is off (it used to be on when it had gifts).
  - `TitliGiftErrorCode.PARTNER_UNAVAILABLE` (what the server sends for 503); `SERVICE_UNAVAILABLE` is a deprecated
    alias. `error.legacy_code` is read (`TitliGiftException.legacyCode`).
  - `formatGiftPrice`: USD with 2 to 6 decimals, INR with up to 4.

## 0.1.0 (2026-11-26)

- Incoming-call hook shared with Titli Chat: `TitliIncomingCall.fromPush/fromChatEvent/fromIntent` and `TitliIncomingCallNotifier` (CallStyle notification, full-screen when allowed, heads-up fallback).
- First release of the native Android SDK (Kotlin), built on LiveKit Android 2.30.0.
- `TitliCall.join(context, url, token, options)`, `leave()`, microphone/camera toggles, `switchCamera()`, speaker/earpiece,
  `setQuality()` capped by the server's `max_video_resolution` from the token, audio-only mode (automatic for audio-call tokens).
- State as `StateFlow`s, events as `SharedFlow<TitliCallEvent>` and a Java-friendly `TitliCallListener`.
- End reasons: hung up, ended by server (vendor end / zero balance / max duration / operator kill switch), removed,
  joined elsewhere, connection lost, failed to connect.
- `TitliCallService`: ongoing-call foreground service with Android 14 `microphone|camera` types and an End action.
- Prebuilt Jetpack Compose UI: `TitliCallScreen` (video with draggable picture-in-picture self view, audio with gradient
  avatar), permission prompt, reconnecting overlay, call timer, ended screen, light/dark, brand colour.
- Sample app (`sample/`).
