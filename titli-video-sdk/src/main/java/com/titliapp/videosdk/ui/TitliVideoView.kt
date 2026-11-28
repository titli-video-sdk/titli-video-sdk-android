package com.titliapp.videosdk.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.titliapp.videosdk.TitliCall
import io.livekit.android.renderer.TextureViewRenderer
import io.livekit.android.room.track.VideoTrack
import livekit.org.webrtc.RendererCommon

/**
 * Renders a video track (remote participant or self view). Uses a TextureView so it can sit under and over other
 * composables (picture-in-picture).
 */
@Composable
fun TitliVideoView(
    call: TitliCall,
    track: VideoTrack,
    modifier: Modifier = Modifier,
    mirror: Boolean = false,
    fill: Boolean = true,
) {
    val context = LocalContext.current
    val renderer = remember(call) {
        TextureViewRenderer(context).also {
            call.room.initVideoRenderer(it)
            it.setEnableHardwareScaler(true)
        }
    }
    DisposableEffect(track, renderer) {
        track.addRenderer(renderer)
        onDispose { track.removeRenderer(renderer) }
    }
    DisposableEffect(renderer) {
        onDispose { renderer.release() }
    }
    AndroidView(
        factory = { renderer },
        modifier = modifier,
        update = {
            it.setMirror(mirror)
            it.setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        },
    )
}
