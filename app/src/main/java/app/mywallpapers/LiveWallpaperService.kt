package app.mywallpapers

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.PorterDuff
import android.graphics.drawable.Animatable
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Plays the chosen video or GIF, muted and framed as chosen, only while visible. */
class LiveWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = LiveEngine()

    private inner class LiveEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private val handler = Handler(Looper.getMainLooper())
        private val prefs by lazy { getSharedPreferences(Live.PREFS, MODE_PRIVATE) }
        private var renderer: GlRenderer? = null
        private var gif: Drawable? = null
        private var gifFrames = arrayOfNulls<Bitmap>(2)
        private var gifFrame = 0
        private var crop = floatArrayOf(0f, 0f, 1f, 1f)
        private var colors: WallpaperColors? = null
        private var loads = 0
        private var visible = false

        /** What is showing now (file, version, framing), to skip reloads that change nothing. */
        private var showing: String? = null

        /** The screen this engine draws; a wallpaper on both screens plays home's video. */
        private fun screen(): String =
            if (Build.VERSION.SDK_INT >= 34 && wallpaperFlags == WallpaperManager.FLAG_LOCK) Live.LOCK
            else Live.HOME

        private fun stateToShow(): String? = Live.slotFor(this@LiveWallpaperService, screen(), isPreview)

        private fun describe(state: String?): String? {
            val file = state?.let { Live.file(this@LiveWallpaperService, it) } ?: return null
            val crop = Live.crop(this@LiveWallpaperService, state)?.joinToString(",")
            return "${file.path}:${file.lastModified()}:${file.length()}:$crop"
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            prefs.registerOnSharedPreferenceChangeListener(this)
        }

        override fun onDestroy() {
            prefs.unregisterOnSharedPreferenceChangeListener(this)
            stopGif()
            renderer?.release()
            renderer = null
            super.onDestroy()
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            super.onSurfaceCreated(holder)
            renderer = GlRenderer(holder.surface).also { it.setPlaying(visible) }
            load()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            renderer?.resize(width, height)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            stopGif()
            renderer?.release()
            renderer = null
            super.onSurfaceDestroyed(holder)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            this.visible = visible
            renderer?.setPlaying(visible)
            (gif as? Animatable)?.let { if (visible) it.start() else it.stop() }
        }

        /** Theme colours for the system (Material You, icons), from the framed picture. */
        override fun onComputeColors(): WallpaperColors? = colors

        override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
            // Reload only when what this screen should show has changed.
            if (key?.startsWith("version_") != true || renderer == null) return
            if (describe(stateToShow()) != showing) load()
        }

        override fun onWallpaperFlagsChanged(which: Int) {
            super.onWallpaperFlagsChanged(which)
            if (renderer != null && describe(stateToShow()) != showing) load()
        }

        private fun load() {
            val context = this@LiveWallpaperService
            val r = renderer ?: return
            stopGif()
            val state = stateToShow()
            showing = describe(state)
            val file = state?.let { Live.file(context, it) }
            if (file == null) {
                r.showBlack()
                return
            }
            val frame = surfaceHolder.surfaceFrame
            val fw = frame.width().coerceAtLeast(1)
            val fh = frame.height().coerceAtLeast(1)
            val saved = Live.crop(context, state)
            if (file.extension == "gif") {
                loadGif(file, saved, fw, fh)
            } else {
                crop = saved
                    ?: Live.videoSize(context, Uri.fromFile(file))?.let { (w, h) -> Live.centerCrop(w, h, fw, fh) }
                    ?: floatArrayOf(0f, 0f, 1f, 1f)
                r.showVideo(file, crop)
            }
            updateColors(file, crop)
        }

        private fun loadGif(file: File, saved: FloatArray?, fw: Int, fh: Int) {
            val drawable = runCatching { ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) }.getOrNull()
                ?: return run { renderer?.showBlack() }
            val w = drawable.intrinsicWidth.coerceAtLeast(1)
            val h = drawable.intrinsicHeight.coerceAtLeast(1)
            crop = saved ?: Live.centerCrop(w, h, fw, fh)
            gifFrames = Array(2) { Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888) }
            (drawable as? AnimatedImageDrawable)?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
            drawable.setBounds(0, 0, w, h)
            drawable.callback = object : Drawable.Callback {
                override fun invalidateDrawable(who: Drawable) = pushGifFrame()
                override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
                    handler.postAtTime(what, who, `when`)
                }
                override fun unscheduleDrawable(who: Drawable, what: Runnable) {
                    handler.removeCallbacks(what, who)
                }
            }
            gif = drawable
            pushGifFrame()
            if (visible) (drawable as? Animatable)?.start()
        }

        /** Draws the GIF's current frame into a spare bitmap and hands it to the renderer. */
        private fun pushGifFrame() {
            val d = gif ?: return
            gifFrame = 1 - gifFrame
            val bitmap = gifFrames[gifFrame] ?: return
            Canvas(bitmap).apply {
                drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                d.draw(this)
            }
            renderer?.showImage(bitmap, crop)
        }

        private fun stopGif() {
            gif?.let { (it as? Animatable)?.stop(); it.callback = null }
            gif = null
            handler.removeCallbacksAndMessages(null)
        }

        /** Works out the framed picture's colours off the main thread, then tells the system. */
        private fun updateColors(file: File, frameCrop: FloatArray) {
            val load = ++loads
            thread(name = "live-wallpaper-colors") {
                val computed = runCatching { colorsOf(file, frameCrop) }.getOrNull() ?: return@thread
                handler.post {
                    if (load != loads) return@post
                    colors = computed
                    notifyColorsChanged()
                }
            }
        }

        private fun colorsOf(file: File, c: FloatArray): WallpaperColors {
            val picture = if (file.extension == "gif") {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(file.path)
                    r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640)!!
                } finally {
                    r.release()
                }
            }
            val x = (c[0] * picture.width).roundToInt().coerceIn(0, picture.width - 1)
            val y = (c[1] * picture.height).roundToInt().coerceIn(0, picture.height - 1)
            val w = (c[2] * picture.width).roundToInt().coerceIn(1, picture.width - x)
            val h = (c[3] * picture.height).roundToInt().coerceIn(1, picture.height - y)
            return WallpaperColors.fromBitmap(Bitmap.createBitmap(picture, x, y, w, h))
        }
    }
}
