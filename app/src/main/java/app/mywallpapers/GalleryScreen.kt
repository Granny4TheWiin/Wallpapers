package app.mywallpapers

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(animate: Boolean, onBack: () -> Unit, onOpen: (Item) -> Unit) {
    val context = LocalContext.current
    var folder by remember { mutableStateOf(Folder.get(context)) }
    var images by remember { mutableStateOf<List<Item>?>(null) }
    var menuOpen by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            Folder.set(context, tree)
            folder = tree
        }
    }

    LaunchedEffect(folder) {
        images = null
        images = folder?.let { runCatching { Folder.images(context, it) }.getOrDefault(emptyList()) }
    }

    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(context.getString(R.string.app_name)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (folder != null) {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            shape = RoundedCornerShape(16.dp),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            DropdownMenuItem(
                                text = { Text("Change folder") },
                                onClick = { menuOpen = false; picker.launch(folder) },
                            )
                        }
                    }
                },
                scrollBehavior = scroll,
            )
        },
    ) { padding ->
        val list = images
        when {
            folder == null -> Message(
                padding,
                "Choose the folder that holds your wallpapers.",
                button = "Choose folder",
                onClick = { picker.launch(null) },
            )
            list == null -> Unit
            list.isEmpty() -> Message(
                padding,
                "This folder has no images or videos.",
                button = "Change folder",
                onClick = { picker.launch(folder) },
            )
            else -> {
                val (sw, sh) = remember { Images.screenSize(context) }
                val gridState = rememberLazyGridState()
                // New grid videos start as soon as scrolling stops, so opening
                // players never competes with a fling.
                val settled = !gridState.isScrollInProgress
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(3),
                    contentPadding = PaddingValues(
                        start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + 16.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(list, key = { it.uri.toString() }) { item ->
                        Thumbnail(item, sw.toFloat() / sh, animate, settled, onClick = { onOpen(item) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Thumbnail(item: Item, aspect: Float, animate: Boolean, settled: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val bitmap by produceState<android.graphics.Bitmap?>(null, item.uri) {
        value = Images.thumbnail(context, item, 360, (360 / aspect).toInt())
    }
    Box(
        Modifier
            .aspectRatio(aspect)
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
    ) {
        bitmap?.let {
            Image(
                it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Videos and GIFs play in place over their still frame.
        if (animate) when (item.kind) {
            Kind.VIDEO -> GridVideo(item.uri, canStart = settled, modifier = Modifier.fillMaxSize())
            Kind.GIF -> GridGif(item.uri, 360, (360 / aspect).toInt(), Modifier.fillMaxSize())
            Kind.STILL -> Unit
        }
        if (item.live) {
            Icon(
                Icons.Filled.PlayArrow,
                contentDescription = "Live wallpaper",
                tint = Color.White,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
                    .background(Color.Black.copy(alpha = 0.45f), CircleShape)
                    .padding(2.dp)
                    .size(18.dp),
            )
        }
    }
}

@Composable
private fun Message(padding: PaddingValues, text: String, button: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(padding).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onClick) { Text(button) }
    }
}
