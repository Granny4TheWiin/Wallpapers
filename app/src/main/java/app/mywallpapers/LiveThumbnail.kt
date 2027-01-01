package app.mywallpapers

import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Grid video players. Opening, starting and freeing players is slow (file access and
 * decoder set-up), so it happens on one background thread, never on the thread that
 * draws the scrolling grid. At most [MAX] play at once; the rest show their still frame.
 */
private object GridPlayers {
    const val MAX = 6
    var active = 0 // main thread only
    val worker: ExecutorService = Executors.newSingleThreadExecutor()
    val main = Handler(Looper.getMainLooper())
}

/** One grid cell's player, owned by the main thread; the heavy calls go to the worker. */
private class GridVideoPlayer(private val view: TextureView, private val uri: Uri) {
    private var texture: SurfaceTexture? = null
    private var player: MediaPlayer? = null
    private var holdsSlot = false
    private var released = false
    private var videoW = 0
    private var videoH = 0

    /** False while the grid is scrolling: no new players then. */
    var allowed = false
        set(value) { field = value; maybeStart() }

    fun surfaceReady(st: SurfaceTexture) { texture = st; maybeStart() }

    /** Starts playing if allowed, there's a surface, and a slot is free. */
    private fun maybeStart() {
        val st = texture ?: return
        if (!allowed || holdsSlot || released || GridPlayers.active >= GridPlayers.MAX) return
        holdsSlot = true
        GridPlayers.active++
        val context = view.context.applicationContext
        GridPlayers.worker.execute {
            val p = runCatching {
                MediaPlayer().apply {
                    setSurface(Surface(st))
                    setDataSource(context, uri)
                    isLooping = true
                    setVolume(0f, 0f)
                    // Created off a Looper thread, so these callbacks arrive on the main thread.
                    setOnVideoSizeChangedListener { _, w, h -> videoW = w; videoH = h; crop() }
                    setOnInfoListener { _, what, _ ->
                        if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                            view.animate().alpha(1f).setDuration(100).start()
                        }
                        false
                    }
                    setOnPreparedListener { if (!released) it.start() }
                    prepareAsync()
                }
            }.getOrNull()
            GridPlayers.main.post {
                if (released || p == null) {
                    p?.let { old -> GridPlayers.worker.execute { old.release() } }
                    freeSlot()
                } else {
                    player = p
                }
            }
        }
    }

    fun crop() {
        if (videoW == 0 || videoH == 0 || view.width == 0 || view.height == 0) return
        val scale = max(view.width.toFloat() / videoW, view.height.toFloat() / videoH)
        view.setTransform(Matrix().apply {
            setScale(videoW * scale / view.width, videoH * scale / view.height, view.width / 2f, view.height / 2f)
        })
    }

    /** Frees the player and the surface texture in the background. */
    fun release() {
        if (released) return
        released = true
        val p = player
        val st = texture
        player = null
        texture = null
        GridPlayers.worker.execute {
            p?.release()
            st?.release()
        }
        if (p != null) freeSlot()
    }

    private fun freeSlot() {
        if (holdsSlot) { holdsSlot = false; GridPlayers.active-- }
    }
}

/**
 * A muted, looping, crop-to-fill video for a grid cell. Fades in on its first frame.
 * It only starts while [canStart] is true (scrolling has settled); once playing it keeps going.
 */
@Composable
fun GridVideo(uri: Uri, canStart: Boolean, modifier: Modifier = Modifier) {
    var cell by remember { mutableStateOf<GridVideoPlayer?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                alpha = 0f
                val p = GridVideoPlayer(this, uri)
                cell = p
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        p.surfaceReady(st)
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = p.crop()
                    // The texture is freed after its player, in the background.
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        p.release()
                        return false
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
        update = { cell?.allowed = canStart },
        onRelease = { cell?.release() },
    )
}

/** An animated GIF for a grid cell, decoded at about the cell's size. */
@Composable
fun GridGif(uri: Uri, width: Int, height: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val drawable by produceState<Drawable?>(null, uri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                    var sample = 1
                    while (info.size.width / (sample * 2) >= width && info.size.height / (sample * 2) >= height) {
                        sample *= 2
                    }
                    d.setTargetSampleSize(sample)
                }
            }.getOrNull()
        }
    }
    val d = drawable ?: return
    AndroidView(
        modifier = modifier,
        factory = { ctx -> ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP } },
        update = { view ->
            if (view.drawable !== d) {
                (d as? AnimatedImageDrawable)?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                view.setImageDrawable(d)
                (d as? Animatable)?.start()
            }
        },
        onRelease = { view -> (view.drawable as? Animatable)?.stop(); view.setImageDrawable(null) },
    )
}

/**
 * A muted, looping video for the framing preview, drawn with [transform]
 * (applied on top of the video stretched to the view). Pauses while the app is in the background.
 */
@Composable
fun PreviewVideo(uri: Uri, transform: Matrix) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val resumed = state.isAtLeast(Lifecycle.State.RESUMED)
    val player = remember { arrayOfNulls<MediaPlayer>(1) }
    val prepared = remember { BooleanArray(1) } // start() before this puts the player in an error state
    val resumedNow = remember { BooleanArray(1) { true } }

    DisposableEffect(Unit) { onDispose { player[0]?.release(); player[0] = null } }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            TextureView(ctx).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        player[0] = runCatching {
                            MediaPlayer().apply {
                                setSurface(Surface(st))
                                setDataSource(context, uri)
                                isLooping = true
                                setVolume(0f, 0f)
                                setOnPreparedListener { prepared[0] = true; if (resumedNow[0]) it.start() }
                                prepareAsync()
                            }
                        }.getOrNull()
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        player[0]?.release()
                        player[0] = null
                        prepared[0] = false
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        },
        update = { view ->
            view.setTransform(transform)
            runCatching {
                resumedNow[0] = resumed
                player[0]?.takeIf { prepared[0] }?.let {
                    if (resumed && !it.isPlaying) it.start() else if (!resumed && it.isPlaying) it.pause()
                }
            }
        },
    )
}
