package app.mywallpapers

import android.net.Uri
import android.os.Bundle
import androidx.compose.ui.Modifier
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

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
                var selected by rememberSaveable { mutableStateOf<String?>(null) }

                // The gallery stays composed under the preview, so its scroll
                // position and loaded images survive going back.
                Box(Modifier.fillMaxSize()) {
                    GalleryScreen(
                        onBack = { finish() },
                        onOpen = { selected = it.toString() },
                    )
                    selected?.let { uri ->
                        BackHandler { selected = null }
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clickable(remember { MutableInteractionSource() }, indication = null) {},
                        ) {
                            PreviewScreen(
                                image = Uri.parse(uri),
                                onBack = { selected = null },
                                onDone = { finish() },
                            )
                        }
                    }
                }
            }
        }
    }
}
