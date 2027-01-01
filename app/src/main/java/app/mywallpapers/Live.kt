package app.mywallpapers

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Live wallpaper files. The chosen video/GIF is copied into app storage, so it
 * keeps playing after the folder changes or the file moves:
 *  - "pending": what the system's live wallpaper preview shows,
 *  - "home" / "lock": what each screen plays, so the two can differ.
 * ("current" is the single slot older versions used for both screens.)
 */
object Live {
    const val PREFS = "live"
    const val HOME = "home"
    const val LOCK = "lock"
    private const val LEGACY = "current"
    private val KINDS = listOf("video", "gif")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The file a slot plays. Slots point at files by name, so one video can serve both
     * screens without a copy. Older versions used fixed names like live_home.video.
     */
    fun file(context: Context, state: String): File? {
        prefs(context).getString("file_$state", null)?.let { name ->
            return File(context.filesDir, name).takeIf { it.exists() }
        }
        return KINDS.map { File(context.filesDir, "live_$state.$it") }.firstOrNull { it.exists() }
    }

    /**
     * The slot a wallpaper for [screen] shows: the preview shows what is being chosen;
     * a set wallpaper shows its own screen's video, or, right after applying and
     * before the app has filed it, the one just chosen.
     */
    fun slotFor(context: Context, screen: String, preview: Boolean): String? {
        val other = if (screen == HOME) LOCK else HOME
        val order = if (preview) listOf("pending", screen, LEGACY, other)
        else listOf(screen, LEGACY, "pending", other)
        return order.firstOrNull { file(context, it) != null }
    }

    /** Framing as fractions of the video (left, top, width, height), or null for centred. */
    fun crop(context: Context, state: String): FloatArray? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("crop_$state", null)
            ?.split(',')?.mapNotNull { it.toFloatOrNull() }?.takeIf { it.size == 4 }?.toFloatArray()

    /** Copies [item] and its framing to the pending slot, for the preview to show. */
    suspend fun preparePending(context: Context, item: Item, crop: FloatArray) = withContext(Dispatchers.IO) {
        val ext = if (item.kind == Kind.GIF) "gif" else "video"
        val name = "live_${System.currentTimeMillis()}.$ext"
        val tmp = File(context.filesDir, "$name.tmp")
        context.contentResolver.openInputStream(item.uri)!!.use { input ->
            tmp.outputStream().use { input.copyTo(it) }
        }
        check(tmp.renameTo(File(context.filesDir, name)))
        prefs(context).edit()
            .putString("file_pending", name)
            .putString("crop_pending", crop.joinToString(","))
            .commit()
        deleteUnused(context)
        changed(context, "pending")
    }

    /** The preview was applied to [screens]: they now play the pending file. No copying. */
    fun promote(context: Context, screens: Set<String>) {
        val pending = file(context, "pending") ?: return
        val prefs = prefs(context)
        val edit = prefs.edit()
        // Older versions: give each screen a pointer to what it was playing, so the
        // screen not being changed keeps it.
        for (screen in listOf(HOME, LOCK)) {
            if (prefs.getString("file_$screen", null) == null) {
                val old = file(context, screen) ?: file(context, LEGACY) ?: continue
                edit.putString("file_$screen", old.name)
                edit.putString("crop_$screen", prefs.getString("crop_$screen", null) ?: prefs.getString("crop_$LEGACY", null))
            }
        }
        for (screen in screens) {
            edit.putString("file_$screen", pending.name)
            edit.putString("crop_$screen", prefs.getString("crop_pending", null))
        }
        edit.remove("file_pending").remove("crop_pending").commit()
        deleteUnused(context)
        screens.forEach { changed(context, it) }
        changed(context, "pending")
    }

    /** Deletes wallpaper files no slot points at any more. */
    private fun deleteUnused(context: Context) {
        val prefs = prefs(context)
        val used = listOf("pending", HOME, LOCK).mapNotNull { prefs.getString("file_$it", null) }.toSet()
        // Before pointers existed, fixed-name files were read directly; keep them until replaced.
        val legacyInUse = listOf(HOME, LOCK).any { prefs.getString("file_$it", null) == null }
        context.filesDir.listFiles()?.forEach { f ->
            val isWallpaper = f.name.startsWith("live_")
            val fixedName = KINDS.any { k -> listOf("pending", HOME, LOCK, LEGACY).any { f.name == "live_$it.$k" } }
            if (isWallpaper && f.name !in used && !(fixedName && legacyInUse)) f.delete()
        }
    }

    /**
     * Which screens the system preview just set, from the wallpaper ids before and after
     * (home, lock). Android's preview asks "home, lock or both" but doesn't say what was picked.
     * A lock id below 0 or equal to home's means the lock screen shows the home wallpaper.
     */
    fun appliedScreens(before: Pair<Int, Int>, after: Pair<Int, Int>, resultOk: Boolean): Set<String> {
        val homeChanged = after.first != before.first
        val lockChanged = after.second != before.second
        val lockSharedBefore = before.second < 0 || before.second == before.first
        val lockSharedAfter = after.second < 0 || after.second == after.first
        return when {
            homeChanged && lockSharedAfter -> setOf(HOME, LOCK)
            // Setting only home while both screens shared one wallpaper moves the old one
            // to the lock screen, which gives lock a new id too.
            homeChanged && lockChanged && lockSharedBefore -> setOf(HOME)
            homeChanged && lockChanged -> setOf(HOME, LOCK)
            homeChanged -> setOf(HOME)
            lockChanged -> setOf(LOCK)
            resultOk -> setOf(HOME, LOCK)
            else -> emptySet()
        }
    }

    /** Centred cover crop of a [w]x[h] picture on a [fw]x[fh] screen. */
    fun centerCrop(w: Int, h: Int, fw: Int, fh: Int): FloatArray {
        val scale = maxOf(fw.toFloat() / w, fh.toFloat() / h)
        val cw = fw / (w * scale)
        val ch = fh / (h * scale)
        return floatArrayOf((1 - cw) / 2, (1 - ch) / 2, cw, ch)
    }

    /** Displayed size of a video, with its rotation applied. */
    fun videoSize(context: Context, uri: android.net.Uri): Pair<Int, Int>? = runCatching {
        val r = android.media.MediaMetadataRetriever()
        try {
            r.setDataSource(context, uri)
            val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)!!.toInt()
            val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)!!.toInt()
            val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            if (rot % 180 != 0) h to w else w to h
        } finally {
            r.release()
        }
    }.getOrNull()

    /** Pref key that changes when the [state] slot changes; engines listen for it. */
    fun versionKey(state: String) = "version_$state"

    private fun changed(context: Context, state: String) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(versionKey(state), System.nanoTime()).apply()

    /** Opens the system's live wallpaper preview, where the user picks home/lock. */
    fun previewIntent(context: Context): Intent =
        Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
            WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
            ComponentName(context, LiveWallpaperService::class.java),
        )

    /** Changes whenever a wallpaper is set on either screen. */
    fun wallpaperIds(context: Context): Pair<Int, Int> {
        val wm = WallpaperManager.getInstance(context)
        return wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM) to wm.getWallpaperId(WallpaperManager.FLAG_LOCK)
    }
}
