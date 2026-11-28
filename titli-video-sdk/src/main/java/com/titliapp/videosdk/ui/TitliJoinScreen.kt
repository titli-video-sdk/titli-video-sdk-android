package com.titliapp.videosdk.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.titliapp.videosdk.R
import com.titliapp.videosdk.TitliCall
import com.titliapp.videosdk.TitliCallEndReason
import com.titliapp.videosdk.TitliCallMode
import com.titliapp.videosdk.TitliCallOptions
import com.titliapp.videosdk.TitliException
import com.titliapp.videosdk.TitliGiftCatalog
import com.titliapp.videosdk.TitliGiftException
import com.titliapp.videosdk.TitliGiftSender
import com.titliapp.videosdk.TitliLiveEvent
import com.titliapp.videosdk.TitliTokenInfo

private sealed class JoinStep {
    object Permissions : JoinStep()
    object Joining : JoinStep()
    class InCall(val call: TitliCall) : JoinStep()
    class Failed(val message: String) : JoinStep()
}

/**
 * The prebuilt flow from a token: explains and asks for microphone (and camera) permission, joins, then shows
 * [TitliCallScreen]. Use this when you do not need the [TitliCall] object yourself.
 *
 * ```kotlin
 * TitliCallScreen(url = livekitUrl, token = token, title = "Asha", onClose = { finish() })
 * ```
 *
 * @param onLiveEvent live events: everything in viewer mode, the gift your user sent in a 1:1 call.
 * @param giftCatalog the gift list from YOUR backend; with [onSendGift] it turns on the gift button and its sheet.
 * @param onSendGift your backend call that sends one gift (see `TitliGiftSender`).
 * @param onGiftsReloadNeeded called when the gift list should be fetched again (a gift is gone or its price changed).
 */
@Composable
fun TitliCallScreen(
    url: String,
    token: String,
    modifier: Modifier = Modifier,
    options: TitliCallOptions = TitliCallOptions(),
    title: String? = null,
    theme: TitliTheme = TitliTheme(),
    onEnded: (TitliCallEndReason) -> Unit = {},
    onClose: () -> Unit = {},
    onLiveEvent: (TitliLiveEvent) -> Unit = {},
    giftCatalog: TitliGiftCatalog? = null,
    onSendGift: TitliGiftSender? = null,
    onGiftsReloadNeeded: ((TitliGiftException) -> Unit)? = null,
) {
    val context = LocalContext.current
    val audioOnly = remember(token, options) {
        options.audioOnly || runCatching { !TitliTokenInfo.parse(token).canPublishCamera }.getOrDefault(false)
    }
    // Viewer mode (live-stream viewer token): nothing is published, so no permission is asked.
    val viewer = remember(token, options) {
        options.mode == TitliCallMode.VIEWER || (options.mode == null && TitliTokenInfo.isViewerToken(token))
    }
    val needed = remember(audioOnly) { requiredPermissions(audioOnly) }
    var step by remember(token) { mutableStateOf(if (viewer || needed.all { context.granted(it) }) JoinStep.Joining else JoinStep.Permissions) }

    when (val s = step) {
        JoinStep.Permissions -> TitliPermissionView(
            audioOnly = audioOnly,
            theme = theme,
            modifier = modifier,
            onGranted = { step = JoinStep.Joining },
            onCancel = { onEnded(TitliCallEndReason.HUNG_UP); onClose() },
        )
        JoinStep.Joining -> {
            ConnectingView(title, audioOnly && !viewer, theme, modifier, onCancel = { onEnded(TitliCallEndReason.HUNG_UP); onClose() })
            LaunchedEffect(token) {
                step = try {
                    JoinStep.InCall(TitliCall.join(context, url, token, options.copy(audioOnly = audioOnly, notificationTitle = options.notificationTitle ?: title)))
                } catch (e: TitliException) {
                    JoinStep.Failed(e.error.message)
                } catch (e: Exception) {
                    JoinStep.Failed(e.message ?: "Could not connect")
                }
            }
        }
        is JoinStep.InCall -> TitliCallScreen(s.call, modifier, title, theme, onEnded, onClose, onLiveEvent = onLiveEvent, giftCatalog = giftCatalog, onSendGift = onSendGift, onGiftsReloadNeeded = onGiftsReloadNeeded)
        is JoinStep.Failed -> TitliEndedView(
            reason = TitliCallEndReason.FAILED_TO_CONNECT,
            durationSeconds = null,
            theme = theme,
            detail = s.message,
            onClose = { onEnded(TitliCallEndReason.FAILED_TO_CONNECT); onClose() },
        )
    }
}

internal fun requiredPermissions(audioOnly: Boolean): List<String> = buildList {
    add(Manifest.permission.RECORD_AUDIO)
    if (!audioOnly) add(Manifest.permission.CAMERA)
}

private fun Context.granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Permission prompt: explains why the call needs the microphone (and camera), asks for them, and offers Settings when
 * they were permanently denied. Notification permission (Android 13+) is requested alongside for the ongoing-call
 * notification but is not required.
 */
@Composable
fun TitliPermissionView(
    audioOnly: Boolean,
    theme: TitliTheme = TitliTheme(),
    modifier: Modifier = Modifier,
    onGranted: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val p = theme.palette()
    val needed = remember(audioOnly) { requiredPermissions(audioOnly) }
    var permanentlyDenied by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (needed.all { result[it] == true || context.granted(it) }) {
            onGranted()
        } else {
            val act = context.findActivity()
            permanentlyDenied = needed.any { !context.granted(it) && act != null && !ActivityCompat.shouldShowRequestPermissionRationale(act, it) }
        }
    }
    SystemBarIcons(lightBackground = !p.dark)
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (needed.all { context.granted(it) }) onGranted()
    }
    Box(
        modifier
            .fillMaxSize()
            .background(p.bg)
            .drawBehind {
                glow(theme.brandColor.copy(alpha = if (p.dark) 0.35f else 0.18f), Offset(size.width * 0.5f, size.height * 0.2f), size.maxDimension * 0.5f)
            }
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 420.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PermIcon(Icons.Rounded.Mic, theme)
                if (!audioOnly) PermIcon(Icons.Rounded.Videocam, theme)
            }
            Spacer(Modifier.height(28.dp))
            Text(
                stringResource(if (audioOnly) R.string.titli_perm_title_audio else R.string.titli_perm_title_video),
                color = p.ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(if (permanentlyDenied) R.string.titli_perm_denied else if (audioOnly) R.string.titli_perm_body_audio else R.string.titli_perm_body_video),
                color = p.muted, fontSize = 15.sp, textAlign = TextAlign.Center, lineHeight = 22.sp,
            )
            Spacer(Modifier.height(32.dp))
            Button(
                onClick = {
                    if (permanentlyDenied) {
                        settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                    } else {
                        val all = if (Build.VERSION.SDK_INT >= 33) needed + Manifest.permission.POST_NOTIFICATIONS else needed
                        launcher.launch(all.toTypedArray())
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = theme.brandColor, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                Text(stringResource(if (permanentlyDenied) R.string.titli_perm_settings else R.string.titli_perm_allow), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onCancel) { Text(stringResource(R.string.titli_not_now), color = p.muted) }
        }
    }
}

@Composable
private fun PermIcon(icon: ImageVector, theme: TitliTheme) {
    Box(
        Modifier
            .size(72.dp)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(theme.brandColor, TitliColors.Pink))),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = Color.White, modifier = Modifier.size(34.dp)) }
}

@Composable
private fun ConnectingView(title: String?, audioOnly: Boolean, theme: TitliTheme, modifier: Modifier, onCancel: () -> Unit) {
    val p = theme.palette(forceDark = !audioOnly)
    SystemBarIcons(lightBackground = !p.dark)
    Box(
        modifier
            .fillMaxSize()
            .background(p.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            GradientAvatar(name = title ?: "", size = 132.dp, pulsing = true, dark = p.dark)
            Spacer(Modifier.height(20.dp))
            if (!title.isNullOrBlank()) Text(title, color = p.ink, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.titli_connecting), color = p.muted, fontSize = 15.sp)
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 40.dp)
                .size(64.dp)
                .clip(CircleShape)
                .background(TitliColors.Danger),
            contentAlignment = Alignment.Center,
        ) {
            TextButton(onClick = onCancel, modifier = Modifier.fillMaxSize()) {
                Icon(Icons.Rounded.CallEnd, stringResource(R.string.titli_hang_up), tint = Color.White, modifier = Modifier.size(30.dp))
            }
        }
    }
}

/** The ended screen: reason, duration and a Close button. */
@Composable
fun TitliEndedView(
    reason: TitliCallEndReason,
    durationSeconds: Long?,
    theme: TitliTheme = TitliTheme(),
    detail: String? = null,
    onClose: () -> Unit,
    /** Replaces the reason text (used for the live-stream end message). */
    message: String? = null,
) {
    val p = theme.palette()
    val reasonText = message ?: stringResource(
        when (reason) {
            TitliCallEndReason.HUNG_UP -> R.string.titli_end_hung_up
            TitliCallEndReason.ENDED_BY_SERVER -> R.string.titli_end_server
            TitliCallEndReason.REMOVED -> R.string.titli_end_removed
            TitliCallEndReason.JOINED_ELSEWHERE -> R.string.titli_end_elsewhere
            TitliCallEndReason.FAILED_TO_CONNECT -> R.string.titli_end_failed
            TitliCallEndReason.CONNECTION_LOST -> R.string.titli_end_lost
        },
    )
    SystemBarIcons(lightBackground = !p.dark)
    Box(
        Modifier
            .fillMaxSize()
            .background(p.bg)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(max = 420.dp)) {
            Box(
                Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .background(theme.brandColor.copy(alpha = if (p.dark) 0.22f else 0.12f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.CallEnd, null, tint = theme.brandColor, modifier = Modifier.size(40.dp)) }
            Spacer(Modifier.height(20.dp))
            Text(reasonText, color = p.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            if (durationSeconds != null && durationSeconds > 0) {
                Spacer(Modifier.height(6.dp))
                Text(formatDuration(durationSeconds), color = p.muted, fontSize = 15.sp, style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"))
            }
            if (!detail.isNullOrBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(detail, color = p.muted, fontSize = 13.sp, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(28.dp))
            Button(
                onClick = onClose,
                colors = ButtonDefaults.buttonColors(containerColor = theme.brandColor, contentColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .widthIn(min = 160.dp)
                    .height(48.dp),
            ) { Text(stringResource(R.string.titli_close), fontWeight = FontWeight.SemiBold) }
        }
    }
}
