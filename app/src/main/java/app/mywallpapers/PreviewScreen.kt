package app.mywallpapers

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.widget.ImageView
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_ZOOM = 5f

/** What the preview shows, and its size in pixels. */
private sealed class Content(val width: Int, val height: Int) {
    class Still(val bitmap: Bitmap) : Content(bitmap.width, bitmap.height)
    class Video(width: Int, height: Int) : Content(width, height)
    class Gif(val drawable: Drawable) :
        Content(drawable.intrinsicWidth.coerceAtLeast(1), drawable.intrinsicHeight.coerceAtLeast(1))
}

/**
 * Full-screen preview: drag and pinch to frame the picture, then set it.
 * Videos and GIFs play while framing and go on to the system's live wallpaper preview.
 */
@Composable
fun PreviewScreen(item: Item, onBack: () -> Unit, onDone: () -> Unit, onSetLive: (FloatArray) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val content by produceState<Content?>(null, item.uri) {
        val (sw, sh) = Images.screenSize(context)
        value = runCatching {
            when (item.kind) {
                // Twice the screen so zooming in stays sharp.
                Kind.STILL -> Content.Still(Images.decodeCovering(context, item.uri, sw * 2, sh * 2))
                Kind.VIDEO -> withContext(Dispatchers.IO) {
                    val (w, h) = Live.videoSize(context, item.uri)!!
                    Content.Video(w, h)
                }
                Kind.GIF -> withContext(Dispatchers.IO) {
                    Content.Gif(ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, item.uri)))
                }
            }
        }.getOrNull()
    }

    var view by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf<Offset?>(null) } // picture top-left inside the view
    var choosing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var cropFractions: () -> FloatArray = { floatArrayOf(0f, 0f, 1f, 1f) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { view = it },
    ) {
        val c = content
        if (c != null && view != IntSize.Zero) {
            val base = max(view.width.toFloat() / c.width, view.height.toFloat() / c.height)
            fun drawn(z: Float) = Offset(c.width * base * z, c.height * base * z)
            fun clamp(o: Offset, z: Float): Offset {
                val d = drawn(z)
                return Offset(
                    o.x.coerceIn(view.width - d.x, 0f),
                    o.y.coerceIn(view.height - d.y, 0f),
                )
            }
            val start = drawn(1f)
            val current = offset ?: Offset((view.width - start.x) / 2, (view.height - start.y) / 2)
            val d = drawn(zoom)

            when (c) {
                is Content.Still -> {
                    val picture = remember(c) { c.bitmap.asImageBitmap() }
                    Canvas(Modifier.fillMaxSize()) {
                        drawImage(
                            picture,
                            dstOffset = IntOffset(current.x.roundToInt(), current.y.roundToInt()),
                            dstSize = IntSize(d.x.roundToInt(), d.y.roundToInt()),
                        )
                    }
                }
                is Content.Video -> PreviewVideo(item.uri, Matrix().apply {
                    // The video fills the view by default; scale and move it to the framed spot.
                    setScale(d.x / view.width, d.y / view.height)
                    postTranslate(current.x, current.y)
                })
                is Content.Gif -> AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        ImageView(ctx).apply {
                            scaleType = ImageView.ScaleType.MATRIX
                            (c.drawable as? AnimatedImageDrawable)?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                            setImageDrawable(c.drawable)
                            (c.drawable as? Animatable)?.start()
                        }
                    },
                    update = {
                        it.imageMatrix = Matrix().apply {
                            setScale(d.x / c.width, d.y / c.height)
                            postTranslate(current.x, current.y)
                        }
                    },
                    onRelease = { (c.drawable as? Animatable)?.stop() },
                )
            }

            // Gestures sit on top so they work the same over videos and GIFs.
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(c, view) {
                        detectTransformGestures { centroid, pan, gestureZoom, _ ->
                            val o = offset ?: current
                            val z = (zoom * gestureZoom).coerceIn(1f, MAX_ZOOM)
                            // Zoom around the fingers, then follow the pan.
                            val moved = centroid - (centroid - o) * (z / zoom) + pan
                            zoom = z
                            offset = clamp(moved, z)
                        }
                    }
                    .pointerInput(c, view) {
                        detectTapGestures(onDoubleTap = { zoom = 1f; offset = null })
                    },
            )

            cropFractions = {
                floatArrayOf(
                    -current.x / d.x, -current.y / d.y,
                    view.width / d.x, view.height / d.y,
                )
            }

            if (choosing) {
                AlertDialog(
                    onDismissRequest = { choosing = false },
                    title = { Text("Set wallpaper") },
                    text = {
                        Column {
                            listOf(
                                "Home screen" to WallpaperManager.FLAG_SYSTEM,
                                "Lock screen" to WallpaperManager.FLAG_LOCK,
                                "Home and lock screens" to (WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK),
                            ).forEach { (label, which) ->
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodyLarge,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            choosing = false
                                            saving = true
                                            val crop = cropFractions()
                                            scope.launch {
                                                val ok = runCatching {
                                                    Images.setWallpaper(context, item.uri, crop, which)
                                                }.isSuccess
                                                saving = false
                                                Toast.makeText(
                                                    context,
                                                    if (ok) "Wallpaper set" else "Couldn't set wallpaper",
                                                    Toast.LENGTH_SHORT,
                                                ).show()
                                                if (ok) onDone()
                                            }
                                        }
                                        .padding(vertical = 14.dp),
                                )
                            }
                        }
                    },
                    confirmButton = {},
                    dismissButton = { TextButton(onClick = { choosing = false }) { Text("Cancel") } },
                )
            }
        } else {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }

        IconButton(
            onClick = onBack,
            modifier = Modifier
                .statusBarsPadding()
                .padding(8.dp)
                .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.8f), CircleShape),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }

        Button(
            onClick = { if (item.live) onSetLive(cropFractions()) else choosing = true },
            enabled = content != null && !saving,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp),
        ) {
            if (saving) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Text("Set wallpaper")
        }
    }
}
