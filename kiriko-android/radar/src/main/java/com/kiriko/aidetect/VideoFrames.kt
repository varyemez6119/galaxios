package com.kiriko.aidetect

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Video dosyasindan secili araliklarla kare cikarir.
 * Cozucu (MediaCodec) cikisi bir SurfaceTexture'a gider; yalniz ornek alinan kareler
 * OpenGL ile RGBA'ya cizilip okunur (atlanan kareler bellege hic kopyalanmaz).
 * Donme (telefon videolari) ve 4K ustu boyutlar (maxSide) burada duzeltilir.
 */
class VideoFrames(private val ctx: Context, private val uri: Uri, private val maxSide: Int = 3840) {
    val durationUs: Long
    val width: Int      // cikis karesi (donme + kucultme sonrasi)
    val height: Int
    private val rotation: Int
    private val srcW: Int
    private val srcH: Int
    private val mime: String
    private val trackIndex: Int

    init {
        val ex = MediaExtractor()
        try {
            ex.setDataSource(ctx, uri, null)
            var idx = -1
            var fmt: MediaFormat? = null
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true) { idx = i; fmt = f; break }
            }
            require(idx >= 0 && fmt != null) { "Videoda görüntü izi yok" }
            trackIndex = idx
            mime = fmt.getString(MediaFormat.KEY_MIME)!!
            srcW = fmt.getInteger(MediaFormat.KEY_WIDTH)
            srcH = fmt.getInteger(MediaFormat.KEY_HEIGHT)
            durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            rotation = if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.getInteger(MediaFormat.KEY_ROTATION) else metaRotation()
        } finally {
            ex.release()
        }
        val rw = if (rotation % 180 != 0) srcH else srcW
        val rh = if (rotation % 180 != 0) srcW else srcH
        val s = if (max(rw, rh) > maxSide) maxSide.toFloat() / max(rw, rh) else 1f
        width = (rw * s).roundToInt() and 1.inv()
        height = (rh * s).roundToInt() and 1.inv()
    }

    private fun metaRotation(): Int = try {
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(ctx, uri)
        val v = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        r.release(); v
    } catch (_: Exception) { 0 }

    /**
     * Videoyu bastan sona cozer; her intervalUs'de bir kareyi onFrame'e verir.
     * startUs: kaldigi yerden devam icin. onFrame false donerse durur.
     * Verilen bitmap tekrar kullanilir: saklamak icin kopyalanmali.
     */
    fun run(intervalUs: Long, startUs: Long = 0L, onFrame: (ptsUs: Long, frame: Bitmap) -> Boolean) {
        val gl = Gl(width, height, rotation)
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            ex.selectTrack(trackIndex)
            if (startUs > 0) ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val fmt = ex.getTrackFormat(trackIndex)
            // donmeyi kendimiz uyguluyoruz; cozucu dondurmesin
            if (fmt.containsKey(MediaFormat.KEY_ROTATION)) fmt.setInteger(MediaFormat.KEY_ROTATION, 0)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, gl.surface, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var nextUs = startUs
            val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            var idle = 0
            while (true) {
                if (!inputDone) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    idle = 0
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    val take = info.size > 0 && info.presentationTimeUs >= nextUs
                    codec.releaseOutputBuffer(oi, take)
                    if (take) {
                        // bir sonraki ornek zamani (cok gecikmisse ileri atla)
                        nextUs += intervalUs
                        if (nextUs <= info.presentationTimeUs) nextUs = info.presentationTimeUs + intervalUs
                        if (gl.awaitFrame()) {
                            gl.draw(frame)
                            if (!onFrame(info.presentationTimeUs, frame)) break
                        }
                    }
                    if (eos) break
                } else if (inputDone && ++idle > 300) {
                    break // ~3 sn cikis yok: bozuk dosya sonu
                }
            }
            frame.recycle()
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            codec?.release()
            ex.release()
            gl.release()
        }
    }

    /** EGL + harici doku -> FBO -> glReadPixels. Hepsi cagiran thread'de. */
    private class Gl(val w: Int, val h: Int, rotation: Int) : SurfaceTexture.OnFrameAvailableListener {
        private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: EGLContext
        private val eglSurface: EGLSurface
        private val tex: Int
        private val fbo: Int
        private val program: Int
        private val st: SurfaceTexture
        val surface: Surface
        private val lock = Object()
        private var available = false
        private val stMatrix = FloatArray(16)
        private val pixels: ByteBuffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        private val quad: FloatBuffer

        init {
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "EGL başlatılamadı" }
            val attrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            val cfgs = arrayOfNulls<EGLConfig>(1)
            val num = IntArray(1)
            EGL14.eglChooseConfig(display, attrs, 0, cfgs, 0, 1, num, 0)
            context = EGL14.eglCreateContext(display, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            eglSurface = EGL14.eglCreatePbufferSurface(display, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)

            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0); tex = ids[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            // cikis hedefi: w x h RGBA doku
            val out = IntArray(1)
            GLES20.glGenTextures(1, out, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, out[0])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glGenFramebuffers(1, ids, 0); fbo = ids[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, out[0], 0)
            check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { "FBO kurulamadı (${w}x$h)" }

            program = link(
                """
                attribute vec2 aPos; attribute vec2 aUv; uniform mat4 uSt; varying vec2 vUv;
                void main(){ gl_Position = vec4(aPos,0.0,1.0); vUv = (uSt * vec4(aUv,0.0,1.0)).xy; }
                """.trimIndent(),
                """
                #extension GL_OES_EGL_image_external : require
                precision mediump float; varying vec2 vUv; uniform samplerExternalOES uTex;
                void main(){ gl_FragColor = texture2D(uTex, vUv); }
                """.trimIndent()
            )

            // Ekran koseleri (asagidan yukari) ve doku koseleri. glReadPixels alttan okudugu icin
            // y'yi ters ceviriyoruz; donme icin doku koselerini kaydiriyoruz.
            // okunan goruntunun ust satiri = framebuffer'in alti (y=-1)
            val pos = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f) // ust-sol, ust-sag, alt-sol, alt-sag (okunan goruntude)
            // Goruntunun ust-sol, ust-sag, alt-sol, alt-sag koselerine denk gelen kaynak doku koordinatlari
            val tl = floatArrayOf(0f, 1f); val tr = floatArrayOf(1f, 1f); val bl = floatArrayOf(0f, 0f); val br = floatArrayOf(1f, 0f)
            val corners = when (((rotation % 360) + 360) % 360) {
                90 -> arrayOf(bl, tl, br, tr)
                180 -> arrayOf(br, bl, tr, tl)
                270 -> arrayOf(tr, br, tl, bl)
                else -> arrayOf(tl, tr, bl, br)
            }
            val data = FloatArray(16)
            for (i in 0 until 4) {
                data[i * 4] = pos[i * 2]; data[i * 4 + 1] = pos[i * 2 + 1]
                data[i * 4 + 2] = corners[i][0]; data[i * 4 + 3] = corners[i][1]
            }
            quad = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().put(data)

            st = SurfaceTexture(tex)
            st.setOnFrameAvailableListener(this)
            surface = Surface(st)
        }

        override fun onFrameAvailable(t: SurfaceTexture) {
            synchronized(lock) { available = true; lock.notifyAll() }
        }

        fun awaitFrame(): Boolean {
            synchronized(lock) {
                val end = System.currentTimeMillis() + 2500
                while (!available) {
                    val left = end - System.currentTimeMillis()
                    if (left <= 0) return false
                    lock.wait(left)
                }
                available = false
            }
            st.updateTexImage()
            return true
        }

        fun draw(into: Bitmap) {
            st.getTransformMatrix(stMatrix)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uSt"), 1, false, stMatrix, 0)
            val aPos = GLES20.glGetAttribLocation(program, "aPos")
            val aUv = GLES20.glGetAttribLocation(program, "aUv")
            quad.position(0)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(aPos)
            quad.position(2)
            GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(aUv)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            pixels.rewind()
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            pixels.rewind()
            into.copyPixelsFromBuffer(pixels)
        }

        private fun link(vs: String, fs: String): Int {
            fun shader(type: Int, src: String) = GLES20.glCreateShader(type).also {
                GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
                val ok = IntArray(1); GLES20.glGetShaderiv(it, GLES20.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { GLES20.glGetShaderInfoLog(it) }
            }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            return p
        }

        fun release() {
            surface.release(); st.release()
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }
}
