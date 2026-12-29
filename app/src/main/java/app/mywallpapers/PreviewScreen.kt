package app.mywallpapers

import android.app.WallpaperManager
import android.graphics.Bitmap
import android.net.Uri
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
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_ZOOM = 5f

/** Full-screen preview: drag and pinch to frame the image, then set it. */
@Composable
fun PreviewScreen(image: Uri, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bitmap by produceState<Bitmap?>(null, image) {
        val (sw, sh) = Images.screenSize(context)
        // Twice the screen so zooming in stays sharp.
        value = runCatching { Images.decodeCovering(context, image, sw * 2, sh * 2) }.getOrNull()
    }

    var view by remember { mutableStateOf(IntSize.Zero) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf<Offset?>(null) } // image top-left inside the view
    var choosing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { view = it },
    ) {
        val bmp = bitmap
        if (bmp != null && view != IntSize.Zero) {
            val base = max(view.width.toFloat() / bmp.width, view.height.toFloat() / bmp.height)
            fun drawn(z: Float) = Offset(bmp.width * base * z, bmp.height * base * z)
            fun clamp(o: Offset, z: Float): Offset {
                val d = drawn(z)
                return Offset(
                    o.x.coerceIn(view.width - d.x, 0f),
                    o.y.coerceIn(view.height - d.y, 0f),
                )
            }
            val start = drawn(1f)
            val current = offset ?: Offset((view.width - start.x) / 2, (view.height - start.y) / 2)
            val picture = remember(bmp) { bmp.asImageBitmap() }

            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(bmp, view) {
                        detectTransformGestures { centroid, pan, gestureZoom, _ ->
                            val o = offset ?: current
                            val z = (zoom * gestureZoom).coerceIn(1f, MAX_ZOOM)
                            // Zoom around the fingers, then follow the pan.
                            val moved = centroid - (centroid - o) * (z / zoom) + pan
                            zoom = z
                            offset = clamp(moved, z)
                        }
                    }
                    .pointerInput(bmp, view) {
                        detectTapGestures(onDoubleTap = { zoom = 1f; offset = null })
                    },
            ) {
                val d = drawn(zoom)
                drawImage(
                    picture,
                    dstOffset = IntOffset(current.x.roundToInt(), current.y.roundToInt()),
                    dstSize = IntSize(d.x.roundToInt(), d.y.roundToInt()),
                )
            }

            fun cropFractions(): FloatArray {
                val d = drawn(zoom)
                return floatArrayOf(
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
                                                    Images.setWallpaper(context, image, crop, which)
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
            onClick = { choosing = true },
            enabled = bitmap != null && !saving,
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
