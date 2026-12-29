package app.mywallpapers

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.DocumentsContract
import android.util.LruCache
import android.view.WindowManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The folder the user picked, kept with a persisted read grant. */
object Folder {
    private const val PREFS = "folder"
    private const val KEY = "tree"

    fun get(context: Context): Uri? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?.let(Uri::parse)
            ?.takeIf { uri ->
                context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
            }

    fun set(context: Context, tree: Uri) {
        val resolver = context.contentResolver
        // Drop the grant on the previous folder so only one is held.
        resolver.persistedUriPermissions.filter { it.uri != tree }.forEach {
            resolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tree.toString()).apply()
    }

    /** Images directly inside the folder, sorted by name. */
    suspend fun images(context: Context, tree: Uri): List<Uri> = withContext(Dispatchers.IO) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree),
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        )
        val found = mutableListOf<Pair<String, Uri>>()
        context.contentResolver.query(children, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val mime = c.getString(1) ?: continue
                if (!mime.startsWith("image/")) continue
                found += (c.getString(2) ?: "") to DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
            }
        }
        found.sortedBy { it.first.lowercase() }.map { it.second }
    }
}

object Images {
    private val thumbs = LruCache<Uri, Bitmap>(80)

    /** Full screen size in pixels, including system bars. */
    fun screenSize(context: Context): Pair<Int, Int> {
        val b = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        return min(b.width(), b.height()) to max(b.width(), b.height())
    }

    /** Decodes at the smallest power-of-two size that still covers width x height. */
    suspend fun decodeCovering(context: Context, uri: Uri, width: Int, height: Int): Bitmap =
        withContext(Dispatchers.IO) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
                var sample = 1
                while (info.size.width / (sample * 2) >= width && info.size.height / (sample * 2) >= height) {
                    sample *= 2
                }
                d.setTargetSampleSize(sample)
            }
        }

    suspend fun thumbnail(context: Context, uri: Uri, width: Int, height: Int): Bitmap? {
        thumbs.get(uri)?.let { return it }
        return runCatching { decodeCovering(context, uri, width, height) }.getOrNull()
            ?.also { thumbs.put(uri, it) }
    }

    /**
     * Crops [uri] to the given fractions of the image (left, top, width, height)
     * and sets it as the wallpaper for [which] (WallpaperManager.FLAG_SYSTEM / FLAG_LOCK).
     */
    suspend fun setWallpaper(
        context: Context,
        uri: Uri,
        crop: FloatArray,
        which: Int,
    ) = withContext(Dispatchers.IO) {
        val (screenW, _) = screenSize(context)
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            // Shrink so the cropped part is about screen width; never decode over ~40 MP.
            var scale = min(1f, screenW / (w * crop[2]))
            scale = min(scale, sqrt(40_000_000f / (w.toFloat() * h)))
            if (scale < 1f) {
                d.setTargetSize(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
            }
        }
        val x = (crop[0] * bitmap.width).roundToInt().coerceIn(0, bitmap.width - 1)
        val y = (crop[1] * bitmap.height).roundToInt().coerceIn(0, bitmap.height - 1)
        val cw = (crop[2] * bitmap.width).roundToInt().coerceIn(1, bitmap.width - x)
        val ch = (crop[3] * bitmap.height).roundToInt().coerceIn(1, bitmap.height - y)
        // For the home screen, keep equal extra width on both sides of the framed
        // area so the wallpaper can slide between home pages. No crop hint: Android
        // treats a hint as a hard crop and drops the sides. With equal sides the
        // framed area stays centered.
        val homeToo = which and WallpaperManager.FLAG_SYSTEM != 0
        val side = if (homeToo) minOf(cw / 2, x, bitmap.width - (x + cw)) else 0
        val region = Bitmap.createBitmap(bitmap, x - side, y, cw + 2 * side, ch)
        WallpaperManager.getInstance(context).setBitmap(region, null, true, which)
    }
}
