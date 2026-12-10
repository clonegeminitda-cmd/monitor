package com.opmonitor.performance.benchmark

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The GPU part of the benchmark: a heavy fragment shader drawn into an off-screen 2048×2048
 * buffer, one frame after another with glFinish, so the GPU is busy all the time and its governor
 * climbs to the highest clock the phone allows. Nothing is shown; the frame rate is only a
 * by-product. Any failure comes back as a note, never as an exception.
 */
object GpuScene {
    class Result(val fps: Double?, val note: String?)

    private const val SIZE = 2048
    private const val VS = "attribute vec2 p; varying vec2 uv; void main(){ uv = p; gl_Position = vec4(p, 0.0, 1.0); }"
    private const val FS = """precision highp float;
varying vec2 uv; uniform float t;
void main(){
  vec2 z = uv * 1.6; vec3 c = vec3(0.0);
  for (int i = 0; i < 96; i++) {
    z = vec2(z.x * z.x - z.y * z.y, 2.0 * z.x * z.y) + vec2(sin(t + float(i) * 0.13), cos(t * 0.7)) * 0.55;
    z = clamp(z, -4.0, 4.0);
    c += vec3(sin(z.x * 3.0), cos(z.y * 2.0), sin(dot(z, z))) * 0.01;
  }
  gl_FragColor = vec4(abs(c), 1.0);
}"""

    fun run(durationMs: Long, cancelled: () -> Boolean): Result {
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        var ctx = EGL14.EGL_NO_CONTEXT; var surf = EGL14.EGL_NO_SURFACE
        try {
            val ver = IntArray(2)
            if (dpy == EGL14.EGL_NO_DISPLAY || !EGL14.eglInitialize(dpy, ver, 0, ver, 1)) return Result(null, "không mở được EGL")
            val cfgs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
            val attrs = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_NONE)
            if (!EGL14.eglChooseConfig(dpy, attrs, 0, cfgs, 0, 1, n, 0) || n[0] < 1) return Result(null, "không có cấu hình EGL")
            ctx = EGL14.eglCreateContext(dpy, cfgs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            surf = EGL14.eglCreatePbufferSurface(dpy, cfgs[0], intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0)
            if (ctx == EGL14.EGL_NO_CONTEXT || surf == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(dpy, surf, surf, ctx)) return Result(null, "không tạo được ngữ cảnh GL")

            val tex = IntArray(1); val fbo = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex[0])
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, SIZE, SIZE, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
            GLES20.glGenFramebuffers(1, fbo, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, tex[0], 0)
            if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) return Result(null, "không tạo được bộ đệm vẽ")

            val prog = GLES20.glCreateProgram()
            for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to VS, GLES20.GL_FRAGMENT_SHADER to FS)) {
                val s = GLES20.glCreateShader(type)
                GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
                val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
                if (ok[0] == 0) return Result(null, "shader không biên dịch được: " + GLES20.glGetShaderInfoLog(s).take(80))
                GLES20.glAttachShader(prog, s)
            }
            GLES20.glLinkProgram(prog)
            val linked = IntArray(1); GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linked, 0)
            if (linked[0] == 0) return Result(null, "shader không liên kết được")
            GLES20.glUseProgram(prog)
            val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
            val loc = GLES20.glGetAttribLocation(prog, "p")
            GLES20.glEnableVertexAttribArray(loc)
            GLES20.glVertexAttribPointer(loc, 2, GLES20.GL_FLOAT, false, 0, quad)
            val tLoc = GLES20.glGetUniformLocation(prog, "t")
            GLES20.glViewport(0, 0, SIZE, SIZE)

            val t0 = SystemClock.elapsedRealtime(); var frames = 0; var measured = 0; var measureFrom = 0L
            while (!cancelled()) {
                val now = SystemClock.elapsedRealtime()
                if (now - t0 >= durationMs) break
                // the first 2 s are warm-up (shader compile, clock ramp): not counted in the frame rate
                if (measureFrom == 0L && now - t0 >= 2000) { measureFrom = now; measured = 0 }
                GLES20.glUniform1f(tLoc, frames * 0.02f)
                GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                GLES20.glFinish()
                frames++; measured++
            }
            val end = SystemClock.elapsedRealtime()
            val err = GLES20.glGetError()
            if (measureFrom == 0L || end <= measureFrom || measured == 0) return Result(null, "cảnh thử dừng quá sớm")
            return Result(measured * 1000.0 / (end - measureFrom), if (err != GLES20.GL_NO_ERROR) "GL báo lỗi 0x${Integer.toHexString(err)}" else null)
        } catch (t: Throwable) {
            return Result(null, "lỗi GL: ${t.javaClass.simpleName} ${t.message ?: ""}".take(100))
        } finally {
            runCatching {
                EGL14.eglMakeCurrent(dpy, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surf != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(dpy, surf)
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(dpy, ctx)
            }
        }
    }
}
