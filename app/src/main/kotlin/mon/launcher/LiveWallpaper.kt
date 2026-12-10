package mon.launcher

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File

/**
 * A live wallpaper: [file] loops, muted, behind the home screen. The still frame drawn under it shows
 * until the first video frame is ready, then the video fades in over it.
 *
 * Plays only while the launcher is on screen. Leaving for an app releases the player, so the app gets
 * the TV's video decoder; coming back starts it again where it was. [paused] (something opaque covers
 * the home screen) keeps the player but stops it and hides it.
 */
@Composable
fun LiveWallpaper(file: File, paused: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var onScreen by remember { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> onScreen = true
                Lifecycle.Event.ON_STOP -> onScreen = false
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    var showing by remember(file) { mutableStateOf(false) }
    val loop = remember(file) { VideoLoop(context, file, onShowing = { showing = it }) }
    DisposableEffect(loop) { onDispose { loop.release() } }
    LaunchedEffect(loop, onScreen, paused) { loop.update(active = onScreen, paused = paused) }
    val fade = remember(file) { Animatable(0f) }
    LaunchedEffect(showing) { if (showing) fade.animateTo(1f, tween(500)) else fade.snapTo(0f) }
    AndroidView(
        factory = { loop.view },
        modifier = modifier.graphicsLayer { alpha = if (paused) 0f else fade.value },
    )
}

/**
 * One [MediaPlayer] drawing into a [TextureView] (a TextureView, not a SurfaceView, so Compose can fade
 * it and draw the home screen over it like any other layer). Main thread only.
 */
private class VideoLoop(
    context: Context,
    private val file: File,
    /** False until a frame is on screen, and again if playback fails. */
    private val onShowing: (Boolean) -> Unit,
) : TextureView.SurfaceTextureListener {
    val view = TextureView(context).also {
        it.surfaceTextureListener = this
        it.isOpaque = false
    }
    private var surface: Surface? = null
    private var player: MediaPlayer? = null
    private var prepared = false
    private var active = false
    private var paused = false
    /** Where to carry on after the player was released for another app. */
    private var resumeAtMs = 0
    private var videoWidth = 0
    private var videoHeight = 0
    /** Set after an error, so a file Android can't play isn't retried on every return to Home. */
    private var failed = false

    fun update(active: Boolean, paused: Boolean) {
        this.active = active
        this.paused = paused
        sync()
    }

    fun release() {
        stopPlayer()
        surface?.release()
        surface = null
    }

    private fun sync() {
        if (!active || surface == null || failed) {
            stopPlayer()
            return
        }
        val current = player ?: return start()
        if (!prepared) return
        if (paused && current.isPlaying) current.pause()
        if (!paused && !current.isPlaying) current.start()
    }

    private fun start() {
        val target = surface ?: return
        val created = MediaPlayer()
        player = created
        prepared = false
        try {
            created.setDataSource(file.path)
            created.setSurface(target)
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
                videoWidth = width
                videoHeight = height
                cropToFill()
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
        // The last frame stays in the TextureView, so the wallpaper doesn't flash back to the still
        // frame. A failure does go back to it.
        if (failed) onShowing(false)
    }

    /** Fills the screen like the photo wallpapers (center crop), for videos that aren't 16:9. */
    private fun cropToFill() {
        val viewWidth = view.width.toFloat()
        val viewHeight = view.height.toFloat()
        if (videoWidth <= 0 || videoHeight <= 0 || viewWidth <= 0f || viewHeight <= 0f) return
        // The TextureView stretches the video to its size; undo that, then scale up to cover.
        val videoRatio = videoWidth.toFloat() / videoHeight
        val viewRatio = viewWidth / viewHeight
        val matrix = Matrix()
        if (videoRatio > viewRatio) {
            matrix.setScale(videoRatio / viewRatio, 1f, viewWidth / 2, viewHeight / 2)
        } else {
            matrix.setScale(1f, viewRatio / videoRatio, viewWidth / 2, viewHeight / 2)
        }
        view.setTransform(matrix)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        cropToFill()
        sync()
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = cropToFill()

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        stopPlayer()
        surface?.release()
        surface = null
        // A new texture starts empty: show the still frame until the video draws again.
        onShowing(false)
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}
