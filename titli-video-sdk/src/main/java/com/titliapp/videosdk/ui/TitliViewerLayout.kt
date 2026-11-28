package com.titliapp.videosdk.ui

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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.titliapp.videosdk.R
import com.titliapp.videosdk.TitliCall
import com.titliapp.videosdk.TitliLiveEvent
import kotlinx.coroutines.launch

/**
 * Viewer mode: the host's relayed video full-screen (her audio plays on its own), a Titli watermark, the latest chat
 * lines, gift toasts, a host-away banner, the viewer count, a leave button and the end message.
 */
@Composable
internal fun ViewerLayout(call: TitliCall, title: String?, theme: TitliTheme = TitliTheme()) {
    val host by call.liveHost.collectAsStateWithLifecycle()
    val viewers by call.liveViewers.collectAsStateWithLifecycle()
    val away by call.liveHostAway.collectAsStateWithLifecycle()
    val chat by call.liveChat.collectAsStateWithLifecycle()
    val end by call.liveEnd.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val toasts = rememberGiftToasts(call)

    SystemBarIcons(lightBackground = false)
    Box(
        Modifier
            .fillMaxSize()
            .background(TitliColors.Night),
    ) {
        val track = host?.videoTrack
        if (track != null) {
            TitliVideoView(call, track, Modifier.fillMaxSize())
        } else {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = Color.White)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.titli_live_waiting), color = Color.White.copy(alpha = 0.8f), fontSize = 15.sp)
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(150.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent))),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(240.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.6f)))),
        )

        // top bar, watermark, host-away banner
        Column(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(R.string.titli_live),
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(TitliColors.Danger)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                )
                Text(
                    title ?: host?.name ?: "",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                viewers?.let { n ->
                    Text(
                        pluralStringResource(R.plurals.titli_live_viewers, n, n),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.35f))
                            .padding(horizontal = 9.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(
                    onClick = { scope.launch { call.leave() } },
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.4f)),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.titli_live_leave), tint = Color.White)
                }
            }
            Text(
                stringResource(R.string.titli_live_watermark),
                color = Color.White.copy(alpha = 0.5f),
                fontSize = 16.sp,
                fontWeight = FontWeight.ExtraBold,
                style = TextStyle(shadow = Shadow(Color.Black.copy(alpha = 0.4f), blurRadius = 4f)),
                modifier = Modifier
                    .align(Alignment.End)
                    .padding(end = 16.dp, top = 10.dp)
                    .clearAndSetSemantics { },
            )
            if (away && end == null) {
                Text(
                    stringResource(R.string.titli_live_host_away),
                    color = Color(0xFFFFD58A),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 14.dp, start = 16.dp, end = 16.dp)
                        .clip(CircleShape)
                        .background(Color(0xB3141000))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }

        // gifts + chat
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 12.dp, end = 72.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            toasts.forEach { t ->
                GiftToastChip(t.text)
            }
            chat.takeLast(5).forEach { m ->
                Text(
                    buildAnnotatedString {
                        withStyle(
                            SpanStyle(
                                color = if (m.from.role == "host") TitliColors.Amber else Color.White.copy(alpha = 0.75f),
                                fontWeight = FontWeight.Bold,
                            ),
                        ) { append(m.from.name.ifBlank { "…" }); append(' ') }
                        append(m.text)
                    },
                    color = Color.White,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 420.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }

        // gift button + sheet (only when a gift list and a send handler are set on call.gifts)
        if (end == null) {
            GiftLayer(call, theme, dark = true) { onClick ->
                GiftButton(
                    theme,
                    Modifier
                        .align(Alignment.BottomEnd)
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(end = 12.dp, bottom = 16.dp),
                    onClick,
                )
            }
        }

        // end message
        end?.let { e ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(TitliColors.Night.copy(alpha = 0.72f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (e is TitliLiveEvent.Kicked) R.string.titli_live_kicked else R.string.titli_live_ended),
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
            }
        }
    }
}
