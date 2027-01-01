package app.mywallpapers

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.launch

/** Opened from the "Wallpapers" tile under Collections in Wallpaper & style. */
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val context = LocalContext.current
            val colors = if (isSystemInDarkTheme()) dynamicDarkColorScheme(context)
            else dynamicLightColorScheme(context)

            MaterialTheme(colorScheme = colors) {
                val scope = rememberCoroutineScope()
                var selected by rememberSaveable { mutableStateOf<String?>(null) }
                var preparing by remember { mutableStateOf(false) }
                var idsBefore by rememberSaveable { mutableStateOf<Pair<Int, Int>?>(null) }
                val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()

                // The system preview doesn't say which screens it set (or always report
                // the result), so that's worked out from the wallpaper ids.
                val livePreview = rememberLauncherForActivityResult(
                    ActivityResultContracts.StartActivityForResult(),
                ) { result ->
                    val before = idsBefore
                    val screens = if (before == null) emptySet()
                    else Live.appliedScreens(before, Live.wallpaperIds(context), result.resultCode == Activity.RESULT_OK)
                    if (screens.isNotEmpty()) {
                        Live.promote(context, screens)
                        finish()
                    }
                }

                fun openLive(item: Item, crop: FloatArray) {
                    preparing = true
                    scope.launch {
                        val ok = runCatching { Live.preparePending(context, item, crop) }.isSuccess
                        preparing = false
                        if (ok) {
                            idsBefore = Live.wallpaperIds(context)
                            livePreview.launch(Live.previewIntent(context))
                        } else {
                            Toast.makeText(context, "Couldn't open this file", Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                // The gallery stays composed under the preview, so its scroll
                // position and loaded images survive going back.
                Box(Modifier.fillMaxSize()) {
                    GalleryScreen(
                        // Grid videos play only while the gallery is what's on screen.
                        animate = lifecycleState.isAtLeast(Lifecycle.State.RESUMED) && selected == null && !preparing,
                        onBack = { finish() },
                        onOpen = { item -> selected = "${item.kind.name}|${item.uri}" },
                    )
                    selected?.let { key ->
                        val item = Item(Uri.parse(key.substringAfter('|')), Kind.valueOf(key.substringBefore('|')))
                        BackHandler { selected = null }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clickable(remember { MutableInteractionSource() }, indication = null) {},
                        ) {
                            PreviewScreen(
                                item = item,
                                onBack = { selected = null },
                                onDone = { finish() },
                                onSetLive = { crop -> openLive(item, crop) },
                            )
                        }
                    }
                    if (preparing) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.4f))
                                .clickable(remember { MutableInteractionSource() }, indication = null) {},
                        ) {
                            CircularProgressIndicator(Modifier.align(Alignment.Center))
                        }
                    }
                }
            }
        }
    }
}
