package app.mywallpapers

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Draws the wallpaper surface with OpenGL for its whole life: a video, GIF frames, or black.
 * Keeping one renderer per surface lets it switch between them; mixing canvas and
 * OpenGL drawing on one surface leaves it stuck.
 *
 * Crops are (left, top, width, height) as fractions of the picture, top-left origin.
 */
class GlRenderer(private val output: Surface) {
    private val thread = HandlerThread("live-wallpaper-gl").apply { start() }
    private val handler = Handler(thread.looper)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var videoProgram = 0
    private var imageProgram = 0
    private var videoTexture = 0
    private var imageTexture = 0
    private var width = 1
    private var height = 1

    // Video source
    private var frames: SurfaceTexture? = null
    private var input: Surface? = null
    private var player: MediaPlayer? = null
    private var prepared = false // start() before this puts the player in an error state
    private val texMatrix = FloatArray(16)

    // Which source is showing
    private var mode = Mode.BLACK
    private var crop = floatArrayOf(0f, 0f, 1f, 1f)
    private var playing = false

    private enum class Mode { BLACK, VIDEO, IMAGE }

    init {
        handler.post { runCatching { setUp() }.onFailure { tearDown() } }
    }

    fun showBlack() = handler.post { stopVideo(); mode = Mode.BLACK; draw() }

    fun showVideo(file: File, videoCrop: FloatArray) = handler.post {
        stopVideo()
        if (surface == EGL14.EGL_NO_SURFACE) return@post
        mode = Mode.VIDEO
        crop = videoCrop
        val st = SurfaceTexture(videoTexture)
        st.setOnFrameAvailableListener({ runCatching { it.updateTexImage() }; draw() }, handler)
        frames = st
        val videoIn = Surface(st).also { input = it }
        player = runCatching {
            MediaPlayer().apply {
                setSurface(videoIn)
                setDataSource(file.path)
                isLooping = true
                setVolume(0f, 0f)
                setOnPreparedListener { prepared = true; if (playing) it.start() }
                prepareAsync()
            }
        }.getOrNull()
    }

    /** Shows one GIF frame; [frame] must not change until the next call. */
    fun showImage(frame: Bitmap, imageCrop: FloatArray) = handler.post {
        if (mode == Mode.VIDEO) stopVideo()
        if (surface == EGL14.EGL_NO_SURFACE || frame.isRecycled) return@post
        mode = Mode.IMAGE
        crop = imageCrop
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, imageTexture)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, frame, 0)
        draw()
    }

    fun setPlaying(play: Boolean) = handler.post {
        playing = play
        runCatching {
            player?.takeIf { prepared }?.let { if (play && !it.isPlaying) it.start() else if (!play && it.isPlaying) it.pause() }
        }
    }

    fun resize(w: Int, h: Int) = handler.post { width = w; height = h; draw() }

    /** Stops and frees everything; returns once the surface is let go. */
    fun release() {
        val done = CountDownLatch(1)
        handler.post { tearDown(); done.countDown() }
        done.await(2, TimeUnit.SECONDS)
        thread.quitSafely()
    }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(display, version, 0, version, 1)
        val configs = arrayOfNulls<EGLConfig>(1)
        EGL14.eglChooseConfig(
            display,
            intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE,
            ),
            0, configs, 0, 1, IntArray(1), 0,
        )
        val config = configs[0] ?: error("no EGL config")
        context = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        surface = EGL14.eglCreateWindowSurface(display, config, output, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "no window surface" }
        EGL14.eglMakeCurrent(display, surface, surface, context)

        val size = IntArray(1)
        EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, size, 0); width = size[0]
        EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, size, 0); height = size[0]

        videoProgram = buildProgram(VERTEX, VIDEO_FRAGMENT)
        imageProgram = buildProgram(VERTEX, IMAGE_FRAGMENT)
        val tex = IntArray(2)
        GLES20.glGenTextures(2, tex, 0)
        videoTexture = tex[0]
        imageTexture = tex[1]
        for ((target, id) in listOf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES to videoTexture, GLES20.GL_TEXTURE_2D to imageTexture)) {
            GLES20.glBindTexture(target, id)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        }
        draw()
    }

    private fun draw() {
        if (surface == EGL14.EGL_NO_SURFACE) return
        runCatching {
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            when (mode) {
                Mode.BLACK -> Unit
                Mode.VIDEO -> {
                    // Video frames start bottom-left: flip the crop, then apply the frame's own transform.
                    frames?.getTransformMatrix(texMatrix) ?: return@runCatching
                    quad(videoProgram, GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexture, flipY = true)
                }
                Mode.IMAGE -> {
                    android.opengl.Matrix.setIdentityM(texMatrix, 0)
                    quad(imageProgram, GLES20.GL_TEXTURE_2D, imageTexture, flipY = false)
                }
            }
            EGL14.eglSwapBuffers(display, surface)
        }
    }

    private fun quad(program: Int, target: Int, texture: Int, flipY: Boolean) {
        GLES20.glUseProgram(program)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uSt"), 1, false, texMatrix, 0)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(program, "uCrop"), crop[0], crop[1], crop[2], crop[3])
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uFlip"), if (flipY) 1f else 0f)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, QUAD)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(target, texture)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    private fun stopVideo() {
        runCatching { player?.release() }
        player = null
        prepared = false
        input?.release()
        input = null
        frames?.release()
        frames = null
    }

    private fun tearDown() {
        stopVideo()
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }
        surface = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        display = EGL14.EGL_NO_DISPLAY
    }

    private fun buildProgram(vertex: String, fragment: String): Int {
        fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
            GLES20.glShaderSource(it, src)
            GLES20.glCompileShader(it)
        }
        return GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, shader(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(it, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(it)
        }
    }

    private companion object {
        val QUAD = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0)
        }

        // Screen corner -> top-left-origin picture position inside the crop;
        // flipped to bottom-left origin for video frames.
        const val VERTEX = """
            attribute vec2 aPos;
            uniform mat4 uSt;
            uniform vec4 uCrop;
            uniform float uFlip;
            varying vec2 vTex;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vec2 uv = (aPos + 1.0) * 0.5;
                vec2 c = vec2(uCrop.x + uv.x * uCrop.z, uCrop.y + (1.0 - uv.y) * uCrop.w);
                if (uFlip > 0.5) c.y = 1.0 - c.y;
                vTex = (uSt * vec4(c, 0.0, 1.0)).xy;
            }
        """

        const val VIDEO_FRAGMENT = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vTex;
            uniform samplerExternalOES sTex;
            void main() { gl_FragColor = texture2D(sTex, vTex); }
        """

        const val IMAGE_FRAGMENT = """
            precision mediump float;
            varying vec2 vTex;
            uniform sampler2D sTex;
            void main() { gl_FragColor = texture2D(sTex, vTex); }
        """
    }
}
