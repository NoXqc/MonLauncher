package mon.launcher

import android.content.Context
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * A live wallpaper: [file] loops, muted, behind the home screen.
 *
 * Built to keep the TV responsive. The video plays in a SurfaceView: its frames go to a layer of their
 * own that the TV's display hardware puts under the launcher, the way video players and other TV
 * launchers do it. The launcher's window isn't drawn again for each video frame, so a playing wallpaper
 * costs the home screen nothing between key presses. (A TextureView would redraw the whole window,
 * glass included, 24 to 60 times a second.)
 *
 * [still], a frame of the video, is drawn over it until the video's first frame is on screen, then fades
 * out. [stillAlpha] is the wallpaper change fade, applied on top.
 *
 * Plays only while the launcher is on screen. Leaving for an app releases the player, so the app gets
 * the TV's video decoder; coming back starts it again where it was. [paused] stops the video while
 * something opaque covers the home screen; [covered] also skips drawing the still.
 */
@Composable
fun LiveWallpaper(
    file: File,
    still: ImageBitmap?,
    stillAlpha: () -> Float,
    paused: Boolean,
    covered: Boolean,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var showing by remember(file) { mutableStateOf(false) }
    var videoSize by remember(file) { mutableStateOf(IntSize.Zero) }
    val loop = remember(file) { VideoLoop(context, file, onShowing = { showing = it }, onSize = { videoSize = it }) }
    // Straight from the lifecycle event, not through Compose state: Compose doesn't recompose while the
    // launcher is off screen, so a state change would only release the player once Home came back.
    DisposableEffect(loop, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> loop.setOnScreen(true)
                Lifecycle.Event.ON_STOP -> loop.setOnScreen(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            loop.release()
        }
    }
    LaunchedEffect(loop, paused) { loop.setPaused(paused) }
    // The still fades out over the video, not the video in: a SurfaceView can't be faded by Compose.
    val reveal = remember(file) { Animatable(0f) }
    LaunchedEffect(showing) { if (showing) reveal.animateTo(1f, tween(500)) else reveal.snapTo(0f) }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        AndroidView(factory = { loop.view }, modifier = Modifier.coverScreen(videoSize))
    }
    if (!covered && still != null) {
        Image(
            still,
            null,
            // Read while drawing, so the fades don't recompose anything.
            Modifier.fillMaxSize().graphicsLayer { alpha = stillAlpha() * (1f - reveal.value) },
            contentScale = ContentScale.Crop,
        )
    }
}

/** Sizes the video so it covers the screen, center-cropped like the photo wallpapers. */
private fun Modifier.coverScreen(video: IntSize) = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val scale = if (video.width > 0 && video.height > 0) {
        max(width.toFloat() / video.width, height.toFloat() / video.height)
    } else {
        0f
    }
    val w = if (scale > 0f) (video.width * scale).roundToInt() else width
    val h = if (scale > 0f) (video.height * scale).roundToInt() else height
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(width, height) { placeable.place((width - w) / 2, (height - h) / 2) }
}

/** One [MediaPlayer] drawing into a [SurfaceView] behind the launcher's window. Main thread only. */
private class VideoLoop(
    context: Context,
    private val file: File,
    /** False until a frame is on screen, and again once the surface is gone or playback failed. */
    private val onShowing: (Boolean) -> Unit,
    private val onSize: (IntSize) -> Unit,
) : SurfaceHolder.Callback {
    // Default Z order: under the window, which shows the video through the hole the view leaves.
    val view = SurfaceView(context).also { it.holder.addCallback(this) }
    private var surfaceReady = false
    private var player: MediaPlayer? = null
    private var prepared = false
    private var active = false
    private var paused = false
    /** Where to carry on after the player was released for another app. */
    private var resumeAtMs = 0
    /** Set after an error, so a file Android can't play isn't retried on every return to Home. */
    private var failed = false

    fun setOnScreen(onScreen: Boolean) {
        active = onScreen
        sync()
    }

    fun setPaused(paused: Boolean) {
        this.paused = paused
        sync()
    }

    fun release() {
        view.holder.removeCallback(this)
        stopPlayer()
    }

    private fun sync() {
        if (!active || !surfaceReady || failed) {
            stopPlayer()
            return
        }
        val current = player ?: return start()
        if (!prepared) return
        if (paused && current.isPlaying) current.pause()
        if (!paused && !current.isPlaying) current.start()
    }

    private fun start() {
        val created = MediaPlayer()
        player = created
        prepared = false
        try {
            created.setDataSource(file.path)
            created.setDisplay(view.holder)
            created.isLooping = true
            created.setVolume(0f, 0f)
            created.setOnPreparedListener { ready ->
                if (player !== ready) return@setOnPreparedListener
                prepared = true
                if (resumeAtMs > 0) ready.seekTo(resumeAtMs)
                sync()
            }
            created.setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) onShowing(true)
                false
            }
            created.setOnVideoSizeChangedListener { _, width, height ->
                if (width > 0 && height > 0) onSize(IntSize(width, height))
            }
            created.setOnErrorListener { _, what, extra ->
                logProblem("Live wallpaper ${file.name} stopped: error $what/$extra")
                failed = true
                stopPlayer()
                true
            }
            created.prepareAsync()
        } catch (e: Exception) {
            logProblem("Couldn't play live wallpaper ${file.name}", e)
            failed = true
            stopPlayer()
        }
    }

    private fun stopPlayer() {
        val current = player ?: return
        player = null
        if (prepared) resumeAtMs = runCatching { current.currentPosition }.getOrDefault(0)
        prepared = false
        runCatching { current.release() }
        // The surface keeps no picture once the player is gone: the still covers it again.
        onShowing(false)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        sync()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // Android takes the surface back when the launcher leaves the screen.
        surfaceReady = false
        stopPlayer()
    }
}
