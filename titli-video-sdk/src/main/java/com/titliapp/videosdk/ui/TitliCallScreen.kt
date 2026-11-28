package com.titliapp.videosdk.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.titliapp.videosdk.R
import com.titliapp.videosdk.TitliCall
import com.titliapp.videosdk.TitliCallEndReason
import com.titliapp.videosdk.TitliCallState
import com.titliapp.videosdk.TitliGiftCatalog
import com.titliapp.videosdk.TitliGiftException
import com.titliapp.videosdk.TitliGiftSender
import com.titliapp.videosdk.TitliLiveEvent
import com.titliapp.videosdk.TitliParticipant
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * The prebuilt full-screen call UI for a call you already joined with [TitliCall.join].
 *
 * Video calls: remote video full-bleed, a draggable picture-in-picture self view, and a glass controls bar (microphone,
 * camera, flip, speaker, end). Audio calls: an avatar with the brand gradient ring and microphone/speaker/end controls.
 * Shows "Reconnecting…" while the network recovers and an ended screen with the reason when the call is over.
 *
 * @param title shown at the top, usually the other person's name.
 * @param onEnded called once when the call ends.
 * @param onClose called when the user taps Close on the ended screen (pop your screen here).
 * @param releaseOnDispose release the [TitliCall] when this composable leaves the composition.
 * @param onLiveEvent viewer mode: every live event (chat, gift, host away/back, viewers, ended, kicked). 1:1 calls:
 * the gift event of a gift your user sent, so you can play its animation.
 * @param giftCatalog the gift list from YOUR backend (`TitliGiftCatalog.parse(json)`); set on `call.gifts`.
 * @param onSendGift your backend call that sends one gift; set as `call.gifts.sendHandler`. The gift button and its
 * sheet are shown only when there is a gift list with gifts switched on and at least one gift, and a send handler.
 * @param onGiftsReloadNeeded called after a send failed because the gift is gone or its price changed: fetch the gift
 * list again from your backend and pass the new [giftCatalog]. Set as `call.gifts.onGiftsReloadNeeded`.
 *
 * Viewer mode (a live-stream viewer token): the host's video full-screen with a Titli watermark, chat lines, gift
 * toasts, a host-away banner, the viewer count, a leave button and the end message.
 */
@Composable
fun TitliCallScreen(
    call: TitliCall,
    modifier: Modifier = Modifier,
    title: String? = null,
    theme: TitliTheme = TitliTheme(),
    onEnded: (TitliCallEndReason) -> Unit = {},
    onClose: () -> Unit = {},
    releaseOnDispose: Boolean = true,
    onLiveEvent: (TitliLiveEvent) -> Unit = {},
    giftCatalog: TitliGiftCatalog? = null,
    onSendGift: TitliGiftSender? = null,
    onGiftsReloadNeeded: ((TitliGiftException) -> Unit)? = null,
) {
    val state by call.state.collectAsStateWithLifecycle()
    val endReason by call.endReason.collectAsStateWithLifecycle()
    val currentOnLive by rememberUpdatedState(onLiveEvent)
    LaunchedEffect(call) { call.liveEvents.collect { currentOnLive(it) } }
    // Gifts: the list and the handler given here go to call.gifts (what was set on the call directly stays otherwise).
    LaunchedEffect(call, giftCatalog) { if (giftCatalog != null) call.gifts.setCatalog(giftCatalog) }
    val currentSender by rememberUpdatedState(onSendGift)
    val hasSender = onSendGift != null
    LaunchedEffect(call, hasSender) {
        if (hasSender) call.gifts.sendHandler = TitliGiftSender { request -> currentSender?.send(request) }
    }
    val currentReload by rememberUpdatedState(onGiftsReloadNeeded)
    val hasReload = onGiftsReloadNeeded != null
    LaunchedEffect(call, hasReload) {
        if (hasReload) call.gifts.onGiftsReloadNeeded = { error -> currentReload?.invoke(error) }
    }
    LaunchedEffect(state) {
        if (state == TitliCallState.ENDED) onEnded(call.endReason.value ?: TitliCallEndReason.CONNECTION_LOST)
    }
    DisposableEffect(call) {
        onDispose { if (releaseOnDispose) call.release() }
    }
    Box(modifier.fillMaxSize()) {
        when {
            state == TitliCallState.ENDED -> {
                val liveEnd = if (call.isViewer) call.liveEnd.collectAsStateWithLifecycle().value else null
                TitliEndedView(
                    reason = endReason ?: TitliCallEndReason.CONNECTION_LOST,
                    durationSeconds = if (call.isViewer) null else call.duration.collectAsStateWithLifecycle().value,
                    theme = theme,
                    onClose = onClose,
                    message = liveEnd?.let {
                        stringResource(if (it is TitliLiveEvent.Kicked) R.string.titli_live_kicked else R.string.titli_live_ended)
                    },
                )
            }
            call.isViewer -> ViewerLayout(call, title, theme)
            call.isAudioOnly -> AudioCallLayout(call, title, theme, state)
            else -> VideoCallLayout(call, title, theme, state)
        }
    }
}

internal fun formatDuration(seconds: Long): String {
    val h = seconds / 3600
    val m = (seconds % 3600) / 60
    val s = seconds % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

internal fun initialsOf(name: String): String {
    val words = name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    return when {
        words.isEmpty() -> "•"
        words.size == 1 -> words[0].take(1).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}

@Composable
private fun statusText(call: TitliCall, state: TitliCallState, others: List<TitliParticipant>, title: String?): String {
    val duration by call.duration.collectAsStateWithLifecycle()
    return when {
        state == TitliCallState.CONNECTING -> stringResource(R.string.titli_connecting)
        state == TitliCallState.RECONNECTING -> stringResource(R.string.titli_reconnecting)
        others.isEmpty() -> if (title.isNullOrBlank()) stringResource(R.string.titli_waiting) else stringResource(R.string.titli_waiting_for, title)
        else -> formatDuration(duration)
    }
}

// ---------------------------------------------------------------- video

@Composable
private fun VideoCallLayout(call: TitliCall, title: String?, theme: TitliTheme, state: TitliCallState) {
    val others by call.participants.collectAsStateWithLifecycle()
    val remote = others.firstOrNull()
    val name = remote?.name ?: title ?: ""
    SystemBarIcons(lightBackground = false)
    Box(
        Modifier
            .fillMaxSize()
            .background(TitliColors.Night),
    ) {
        val track = remote?.videoTrack
        if (track != null) {
            TitliVideoView(call, track, Modifier.fillMaxSize())
        } else {
            RemotePlaceholder(name = name, waiting = remote == null, theme = theme, status = statusText(call, state, others, title))
        }
        // scrims for legibility over video
        Box(
            Modifier
                .fillMaxWidth()
                .height(160.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(200.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)))),
        )
        TopBar(call, title ?: remote?.name, state, others, Modifier.windowInsetsPadding(WindowInsets.statusBars))
        SelfView(call, theme)
        ReconnectingOverlay(visible = state == TitliCallState.RECONNECTING)
        ControlsBar(call, dark = true, theme = theme, modifier = Modifier.align(Alignment.BottomCenter))
        CallGifts(call, theme, dark = true)
    }
}

@Composable
private fun TopBar(call: TitliCall, title: String?, state: TitliCallState, others: List<TitliParticipant>, modifier: Modifier) {
    val remote = others.firstOrNull()
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.titli_video_call),
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            StatusChip(text = statusText(call, state, others, title), reconnecting = state == TitliCallState.RECONNECTING, live = remote != null && state == TitliCallState.CONNECTED)
        }
        if (remote != null && !remote.isMicrophoneEnabled) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color.Black.copy(alpha = 0.4f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.MicOff, null, tint = Color.White, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(R.string.titli_muted), color = Color.White, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun StatusChip(text: String, reconnecting: Boolean, live: Boolean, onLight: Boolean = false) {
    val dot = when {
        reconnecting -> TitliColors.Amber
        live -> Color(0xFF30D158)
        else -> null
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(if (onLight) Color.Black.copy(alpha = 0.06f) else Color.White.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            val t = rememberInfiniteTransition(label = "dot")
            val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "dotA")
            Box(
                Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dot.copy(alpha = if (reconnecting) a else 1f)),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text,
            color = if (onLight) Color(0xFF0F1033) else Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun RemotePlaceholder(name: String, waiting: Boolean, theme: TitliTheme, status: String) {
    Box(
        Modifier
            .fillMaxSize()
            .background(TitliColors.Night)
            .drawBehind {
                glow(theme.brandColor.copy(alpha = 0.45f), Offset(size.width * 0.15f, size.height * 0.1f), size.maxDimension * 0.6f)
                glow(TitliColors.Pink.copy(alpha = 0.28f), Offset(size.width * 0.95f, size.height * 0.35f), size.maxDimension * 0.5f)
                glow(TitliColors.Blue.copy(alpha = 0.25f), Offset(size.width * 0.3f, size.height * 0.95f), size.maxDimension * 0.5f)
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            GradientAvatar(name = name, size = 132.dp, pulsing = waiting, dark = true)
            Spacer(Modifier.height(20.dp))
            if (name.isNotBlank()) {
                Text(name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
            }
            Text(if (waiting) status else stringResource(R.string.titli_remote_camera_off), color = Color(0xFFA6A9C8), fontSize = 14.sp)
        }
    }
}

@Composable
internal fun GradientAvatar(name: String, size: Dp, pulsing: Boolean, dark: Boolean) {
    val t = rememberInfiniteTransition(label = "pulse")
    val pulse by t.animateFloat(1f, 1.14f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "pulseS")
    val rot by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = androidx.compose.animation.core.LinearEasing)), label = "rot")
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(size + 48.dp)) {
        // glow
        Box(
            Modifier
                .size(size + 24.dp)
                .scale(if (pulsing) pulse else 1f)
                .drawBehind {
                    drawCircle(Brush.radialGradient(listOf(TitliColors.Violet.copy(alpha = if (dark) 0.45f else 0.28f), Color.Transparent)), radius = this.size.minDimension * 0.75f)
                },
        )
        // ring
        Box(
            Modifier
                .size(size + 8.dp)
                .drawBehind {
                    rotate(rot) {
                        drawCircle(Brush.sweepGradient(TitliColors.Gradient), style = Stroke(width = 4.dp.toPx()))
                    }
                },
        )
        Box(
            Modifier
                .size(size - 4.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Color(0xFF2A2D5C), Color(0xFF151738)))),
            contentAlignment = Alignment.Center,
        ) {
            Text(initialsOf(name), color = Color.White, fontSize = (size.value * 0.36f).sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SelfView(call: TitliCall, theme: TitliTheme) {
    val track by call.localVideoTrack.collectAsStateWithLifecycle()
    val cameraOn by call.isCameraEnabled.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(top = 76.dp, bottom = 120.dp, start = 16.dp, end = 16.dp),
    ) {
        val w = 108.dp
        val h = 152.dp
        val maxX = with(density) { (maxWidth - w).toPx() }
        val maxY = with(density) { (maxHeight - h).toPx() }
        val x = remember { Animatable(maxX) }
        val y = remember { Animatable(0f) }
        LaunchedEffect(maxX, maxY) {
            x.snapTo(if (x.value > maxX / 2) maxX else 0f)
            y.snapTo(if (y.value > maxY / 2) maxY else 0f)
        }
        Box(
            Modifier
                .offset { IntOffset(x.value.roundToInt(), y.value.roundToInt()) }
                .size(w, h)
                .clip(RoundedCornerShape(16.dp))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)), RoundedCornerShape(16.dp))
                .background(TitliColors.NightCard)
                .pointerInput(maxX, maxY) {
                    detectDragGestures(
                        onDragEnd = {
                            scope.launch { x.animateTo(if (x.value > maxX / 2) maxX else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy)) }
                            scope.launch { y.animateTo(if (y.value > maxY / 2) maxY else 0f, spring(dampingRatio = Spring.DampingRatioMediumBouncy)) }
                        },
                    ) { change, drag ->
                        change.consume()
                        scope.launch { x.snapTo((x.value + drag.x).coerceIn(0f, maxX)) }
                        scope.launch { y.snapTo((y.value + drag.y).coerceIn(0f, maxY)) }
                    }
                }
                .semantics { contentDescription = "Self view" },
        ) {
            val t = track
            if (t != null && cameraOn) {
                TitliVideoView(call, t, Modifier.fillMaxSize(), mirror = call.isFrontCamera)
            } else {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(listOf(theme.brandColor.copy(alpha = 0.55f), TitliColors.NightCard))),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(if (cameraOn) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff, null, tint = Color.White.copy(alpha = 0.85f))
                        Spacer(Modifier.height(6.dp))
                        Text(stringResource(R.string.titli_you), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ReconnectingOverlay(visible: Boolean) {
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f)),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.titli_reconnecting), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

// ---------------------------------------------------------------- gifts (1:1 calls)

/**
 * Call mode: a line for each gift the user sent ("You sent 2 x Rose"), and the gift button (middle of the right edge,
 * clear of the self view and the controls) with its sheet. The button and sheet exist only while `call.gifts.canSend`.
 */
@Composable
private fun BoxScope.CallGifts(call: TitliCall, theme: TitliTheme, dark: Boolean) {
    val toasts = rememberGiftToasts(call)
    Column(
        Modifier
            .align(Alignment.BottomStart)
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 12.dp, end = 72.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        toasts.forEach { t -> GiftToastChip(t.text) }
    }
    GiftLayer(call, theme, dark) { onClick ->
        GiftButton(
            theme,
            Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 16.dp),
            onClick,
        )
    }
}

// ---------------------------------------------------------------- controls

@Composable
private fun ControlsBar(call: TitliCall, dark: Boolean, theme: TitliTheme, modifier: Modifier = Modifier) {
    val mic by call.isMicrophoneEnabled.collectAsStateWithLifecycle()
    val cam by call.isCameraEnabled.collectAsStateWithLifecycle()
    val speaker by call.isSpeakerOn.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    fun tap(block: suspend () -> Unit) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        scope.launch { block() }
    }
    val p = theme.palette(forceDark = dark)
    Box(
        modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 24.dp, start = 16.dp, end = 16.dp),
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(40.dp))
                .background(if (p.dark) Color.White.copy(alpha = 0.10f) else Color.White)
                .border(1.dp, if (p.dark) Color.White.copy(alpha = 0.14f) else p.line, RoundedCornerShape(40.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundButton(
                icon = if (mic) Icons.Rounded.Mic else Icons.Rounded.MicOff,
                label = stringResource(if (mic) R.string.titli_mute else R.string.titli_unmute),
                active = mic, dark = p.dark,
            ) { tap { call.toggleMicrophone() } }
            if (!call.isAudioOnly) {
                RoundButton(
                    icon = if (cam) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                    label = stringResource(if (cam) R.string.titli_camera_off else R.string.titli_camera_on),
                    active = cam, dark = p.dark,
                ) { tap { call.toggleCamera() } }
                RoundButton(Icons.Rounded.Cameraswitch, stringResource(R.string.titli_flip), active = true, dark = p.dark, enabled = cam) {
                    tap { call.switchCamera() }
                }
            }
            RoundButton(
                icon = if (speaker) Icons.AutoMirrored.Rounded.VolumeUp else Icons.Rounded.Hearing,
                label = stringResource(if (speaker) R.string.titli_speaker_off else R.string.titli_speaker_on),
                active = speaker, dark = p.dark, activeTint = if (call.isAudioOnly) theme.brandColor else null,
            ) { tap { call.toggleSpeaker() } }
            RoundButton(Icons.Rounded.CallEnd, stringResource(R.string.titli_hang_up), active = true, dark = p.dark, danger = true, size = 64.dp) {
                tap { call.leave() }
            }
        }
    }
}

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    dark: Boolean,
    danger: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 56.dp,
    activeTint: Color? = null,
    onClick: () -> Unit,
) {
    val (bg, fg) = when {
        danger -> TitliColors.Danger to Color.White
        dark && active -> (activeTint?.copy(alpha = 0.9f) ?: Color.White.copy(alpha = 0.16f)) to Color.White
        dark -> Color.White to Color(0xFF0F1033)
        active -> (activeTint ?: Color(0xFF0F1033).copy(alpha = 0.06f)) to (if (activeTint != null) Color.White else Color(0xFF0F1033))
        else -> Color(0xFF0F1033) to Color.White
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = bg.copy(alpha = if (enabled) bg.alpha else bg.alpha * 0.5f),
        modifier = Modifier
            .size(size)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = fg.copy(alpha = if (enabled) 1f else 0.5f), modifier = Modifier.size(if (size > 60.dp) 30.dp else 26.dp))
        }
    }
}

// ---------------------------------------------------------------- audio

@Composable
private fun AudioCallLayout(call: TitliCall, title: String?, theme: TitliTheme, state: TitliCallState) {
    val p = theme.palette()
    val others by call.participants.collectAsStateWithLifecycle()
    val remote = others.firstOrNull()
    val name = remote?.name ?: title ?: ""
    SystemBarIcons(lightBackground = !p.dark)
    Box(
        Modifier
            .fillMaxSize()
            .background(p.bg)
            .drawBehind {
                val a = if (p.dark) 1f else 0.6f
                glow(theme.brandColor.copy(alpha = 0.35f * a), Offset(size.width * 0.1f, size.height * 0.05f), size.maxDimension * 0.55f)
                glow(TitliColors.Pink.copy(alpha = 0.22f * a), Offset(size.width * 1.0f, size.height * 0.3f), size.maxDimension * 0.45f)
                glow(TitliColors.Orange.copy(alpha = 0.16f * a), Offset(size.width * 0.2f, size.height * 0.9f), size.maxDimension * 0.45f)
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.titli_audio_call).uppercase(), color = p.muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.4.sp)
            Spacer(Modifier.weight(0.6f))
            GradientAvatar(name = name, size = 132.dp, pulsing = remote == null || state != TitliCallState.CONNECTED, dark = p.dark)
            Spacer(Modifier.height(20.dp))
            Text(name.ifBlank { stringResource(R.string.titli_call) }, color = p.ink, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(10.dp))
            StatusChip(statusText(call, state, others, title), reconnecting = state == TitliCallState.RECONNECTING, live = remote != null && state == TitliCallState.CONNECTED, onLight = !p.dark)
            if (remote != null && !remote.isMicrophoneEnabled) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.MicOff, null, tint = p.muted, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.titli_muted), color = p.muted, fontSize = 14.sp)
                }
            }
            Spacer(Modifier.weight(1f))
        }
        ReconnectingOverlay(visible = state == TitliCallState.RECONNECTING)
        ControlsBar(call, dark = p.dark, theme = theme, modifier = Modifier.align(Alignment.BottomCenter))
        CallGifts(call, theme, dark = p.dark)
    }
}
