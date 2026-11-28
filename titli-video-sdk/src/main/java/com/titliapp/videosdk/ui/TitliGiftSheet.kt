package com.titliapp.videosdk.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.titliapp.videosdk.R
import com.titliapp.videosdk.TitliCall
import com.titliapp.videosdk.TitliGift
import com.titliapp.videosdk.TitliGiftErrorCode
import com.titliapp.videosdk.TitliGiftException
import com.titliapp.videosdk.TitliLiveEvent
import com.titliapp.videosdk.formatGiftPrice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

// ---------------------------------------------------------------- gift toasts ("name sent N x Gift")

internal data class GiftToast(val key: Long, val text: String)

/** The last gift events of [call] as short lines, each shown for 4 seconds (at most 3 at once). */
@Composable
internal fun rememberGiftToasts(call: TitliCall): SnapshotStateList<GiftToast> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toasts = remember(call) { mutableStateListOf<GiftToast>() }
    LaunchedEffect(call) {
        var seq = 0L
        call.liveEvents.collect { e ->
            if (e !is TitliLiveEvent.Gift) return@collect
            val key = ++seq
            // In a 1:1 call the gift is the one this device's user sent, and it carries no name.
            val name = e.from.name.ifBlank { context.getString(if (call.isViewer) R.string.titli_live_someone else R.string.titli_you) }
            val gift = e.gift.name.ifBlank { context.getString(R.string.titli_live_gift) }
            if (toasts.size >= 3) toasts.removeAt(0)
            toasts.add(GiftToast(key, context.getString(R.string.titli_live_gift_sent, name, e.gift.count, gift)))
            scope.launch {
                delay(4000)
                toasts.removeAll { it.key == key }
            }
        }
    }
    return toasts
}

@Composable
internal fun GiftToastChip(text: String) {
    Text(
        "🎁 $text",
        color = Color.White,
        fontSize = 13.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(CircleShape)
            .background(Color(0xD96D4AFF))
            .padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

// ---------------------------------------------------------------- gift icon (no image library: a small loader)

private val iconCache = object : LruCache<String, Bitmap>(8 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
}

private suspend fun loadIcon(url: String): Bitmap? {
    iconCache.get(url)?.let { return it }
    if (!url.startsWith("https://") && !url.startsWith("http://")) return null
    return withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.size > 4 * 1024 * 1024) return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > 256 || bounds.outHeight / sample > 256) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            if (bmp != null) iconCache.put(url, bmp)
            bmp
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

/** The gift's picture, or a plain gift glyph while it loads or when it cannot be shown. */
@Composable
internal fun GiftIcon(url: String?, size: Dp, tint: Color) {
    val bitmap by produceState<Bitmap?>(initialValue = url?.let { iconCache.get(it) }, url) {
        value = if (url.isNullOrBlank()) null else loadIcon(url)
    }
    val b = bitmap
    if (b != null) {
        Image(b.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(size))
    } else {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.CardGiftcard, contentDescription = null, tint = tint, modifier = Modifier.size(size * 0.7f))
        }
    }
}

// ---------------------------------------------------------------- button + sheet

/** The round gift button of the prebuilt screens. Only composed while `call.gifts.canSend` is true. */
@Composable
internal fun GiftButton(theme: TitliTheme, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val label = stringResource(R.string.titli_gift_open)
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = theme.brandColor.copy(alpha = 0.92f),
        modifier = modifier
            .size(48.dp)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.CardGiftcard, contentDescription = null, tint = Color.White, modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * The gift layer of a prebuilt screen: the gift button ([button] places it) and the gift sheet. Draws nothing unless a
 * gift list with at least one gift and a send handler are set on `call.gifts`. Place it last in a full-size Box.
 */
@Composable
internal fun GiftLayer(call: TitliCall, theme: TitliTheme, dark: Boolean, button: @Composable (onClick: () -> Unit) -> Unit) {
    val canSend by call.gifts.canSend.collectAsStateWithLifecycle()
    var open by remember(call) { mutableStateOf(false) }
    if (!canSend) {
        if (open) open = false
        return
    }
    if (!open) button { open = true }
    TitliGiftSheet(call = call, visible = open, theme = theme, dark = dark, onDismiss = { open = false })
}

/**
 * The gift sheet on its own, for your own call UI: a grid of the gifts on `call.gifts` (picture, name, your price), a
 * count stepper and a Send button. Sending goes through `call.gifts.launchSend`, so your `sendHandler` does the work
 * and a send that is on its way is not stopped when the sheet or the screen goes away. The sheet closes when a gift
 * was sent and shows the error's `userMessage` when it was not. After `gift_price_changed` the gift shows its new
 * price (taken from the error), so the next tap on Send confirms it.
 *
 * Place it last in a full-size `Box` over your call UI.
 *
 * @param visible show or hide the sheet (it slides in from the bottom).
 * @param dark dark surface (over video); false follows [theme].
 * @param onDismiss called when the user closes the sheet or a gift was sent.
 * @param onSent called with the gift, the count and what your handler returned.
 * @param onGiftsReloadNeeded called after a send failed because the gift is gone or its price changed
 * (`error.code`, `error.request?.giftId`, `error.price`): fetch the gift list again from your backend and call
 * `call.gifts.setCatalog`. `call.gifts.onGiftsReloadNeeded` is called as well.
 */
@Composable
fun TitliGiftSheet(
    call: TitliCall,
    visible: Boolean,
    modifier: Modifier = Modifier,
    theme: TitliTheme = TitliTheme(),
    dark: Boolean = true,
    onDismiss: () -> Unit,
    onSent: (gift: TitliGift, count: Int, result: Any?) -> Unit = { _, _, _ -> },
    onGiftsReloadNeeded: (error: TitliGiftException) -> Unit = {},
) {
    val gifts by call.gifts.gifts.collectAsStateWithLifecycle()
    val sending by call.gifts.sending.collectAsStateWithLifecycle()
    val p = theme.palette(forceDark = dark)
    val catalog by call.gifts.catalog.collectAsStateWithLifecycle()
    val maxCount = catalog?.maxCount?.takeIf { it >= 1 } ?: call.gifts.maxCount
    val currentOnSent by rememberUpdatedState(onSent)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnReload by rememberUpdatedState(onGiftsReloadNeeded)
    var selectedId by remember(call) { mutableStateOf<String?>(null) }
    var count by remember(call) { mutableIntStateOf(1) }
    var error by remember(call) { mutableStateOf<String?>(null) }
    val current = gifts.firstOrNull { it.giftId == selectedId } ?: gifts.firstOrNull()
    val generic = stringResource(R.string.titli_gift_failed)
    // The app's language: an error is shown in Hindi when the app runs in Hindi and the answer carried Hindi.
    val language = LocalContext.current.resources.configuration.locales[0].language

    LaunchedEffect(visible) { if (visible) error = null }
    LaunchedEffect(maxCount) { if (count > maxCount) count = maxCount }
    BackHandler(enabled = visible) { onDismiss() }

    Box(modifier.fillMaxSize()) {
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.45f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onDismiss() },
            )
        }
        AnimatedVisibility(
            visible,
            enter = slideInVertically { it },
            exit = slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .background(p.card)
                    // swallow taps so they do not reach the scrim
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Text(stringResource(R.string.titli_gift_title), color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(10.dp))
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 264.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(gifts, key = { it.giftId }) { g ->
                        val isSel = g.giftId == current?.giftId
                        Column(
                            Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (isSel) p.brand.copy(alpha = 0.16f) else Color.Transparent)
                                .border(1.5.dp, if (isSel) p.brand else p.line, RoundedCornerShape(14.dp))
                                .clickable(enabled = !sending) {
                                    selectedId = g.giftId
                                    count = 1
                                    error = null
                                }
                                .semantics { selected = isSel }
                                .padding(horizontal = 4.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            GiftIcon(g.iconUrl, 44.dp, p.muted)
                            Spacer(Modifier.height(4.dp))
                            Text(g.name, color = p.ink, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            Text(
                                g.formattedPrice,
                                color = p.muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                }
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Text(it, color = TitliColors.Danger, fontSize = 13.sp, modifier = Modifier.semantics { contentDescription = it })
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StepButton("−", stringResource(R.string.titli_gift_fewer), p, enabled = !sending && count > 1) { count -= 1 }
                    Text(
                        count.toString(),
                        color = p.ink,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier.width(40.dp),
                    )
                    StepButton("+", stringResource(R.string.titli_gift_more), p, enabled = !sending && count < maxCount) { count += 1 }
                    Spacer(Modifier.weight(1f))
                    val g = current
                    val sendLabel = if (g == null) stringResource(R.string.titli_gift_send)
                    else stringResource(R.string.titli_gift_send_price, formatGiftPrice(g.price * count, g.currency))
                    Surface(
                        onClick = {
                            // launchSend answers false while a send is running (a second tap in the same frame), and
                            // runs the send in the controller's scope: leaving the screen does not cancel it.
                            if (g != null && !call.gifts.sending.value) {
                                val n = count
                                error = null
                                call.gifts.launchSend(
                                    g,
                                    n,
                                    onSuccess = { result ->
                                        currentOnSent(g, n, result)
                                        count = 1
                                        currentOnDismiss()
                                    },
                                    onError = { e ->
                                        error = e.userMessageFor(language) ?: generic
                                        if (e.code == TitliGiftErrorCode.GIFT_PRICE_CHANGED || e.code == TitliGiftErrorCode.GIFT_UNAVAILABLE) {
                                            currentOnReload(e)
                                        }
                                    },
                                )
                            }
                        },
                        enabled = g != null && !sending,
                        shape = RoundedCornerShape(99.dp),
                        color = p.brand.copy(alpha = if (g != null && !sending) 1f else 0.5f),
                        modifier = Modifier.height(44.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            if (sending) {
                                CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(
                                if (sending) stringResource(R.string.titli_gift_sending) else sendLabel,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StepButton(glyph: String, label: String, p: TitliPalette, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (p.dark) Color.White.copy(alpha = if (enabled) 0.14f else 0.06f) else Color(0xFF0F1033).copy(alpha = if (enabled) 0.08f else 0.03f),
        modifier = Modifier
            .size(44.dp)
            .semantics {
                contentDescription = label
                role = Role.Button
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(glyph, color = p.ink.copy(alpha = if (enabled) 1f else 0.4f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
