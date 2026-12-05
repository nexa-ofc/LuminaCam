package com.luminacam.processing

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES31
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class ColorScienceProfile(val id: Int) {
    NATURAL(0),
    VIVID(1),
    CINEMATIC(2),
    MONO(3)
}

class OpenGlComputeIspEngine {

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var ispComputeProgram = 0
    private var bokehComputeProgram = 0

    fun initialize() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val attribList = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        EGL14.eglChooseConfig(eglDisplay, attribList, 0, configs, 0, 1, numConfigs, 0)

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, configs[0], EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, configs[0], surfAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        ispComputeProgram = compileComputeProgram(ISP_COMPUTE_SHADER)
        bokehComputeProgram = compileComputeProgram(CINEMATIC_BOKEH_SHADER)
    }

    fun processPhotoGpu(
        inputBitmap: Bitmap,
        depthBitmap: Bitmap?,
        skinMaskBitmap: Bitmap?,
        profile: ColorScienceProfile,
        denoiseStrength: Float,
        sharpenStrength: Float,
        bokehFStop: Float,
        focusPointX: Float,
        focusPointY: Float
    ): Bitmap {
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
        val width = inputBitmap.width
        val height = inputBitmap.height

        val inputTex = uploadBitmapToTexture(inputBitmap)
        val intermediateTex = createStorageTexture(width, height)
        val outputTex = createStorageTexture(width, height)
        val skinTex = uploadBitmapToTexture(skinMaskBitmap ?: createSolidBitmap(16, 16, 0))

        GLES31.glUseProgram(ispComputeProgram)
        GLES31.glBindImageTexture(0, inputTex, 0, false, 0, GLES31.GL_READ_ONLY, GLES31.GL_RGBA8)
        GLES31.glBindImageTexture(1, skinTex, 0, false, 0, GLES31.GL_READ_ONLY, GLES31.GL_RGBA8)
        GLES31.glBindImageTexture(2, intermediateTex, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA8)

        GLES31.glUniform1i(GLES31.glGetUniformLocation(ispComputeProgram, "uProfile"), profile.id)
        GLES31.glUniform1f(GLES31.glGetUniformLocation(ispComputeProgram, "uDenoise"), denoiseStrength)
        GLES31.glUniform1f(GLES31.glGetUniformLocation(ispComputeProgram, "uSharpen"), sharpenStrength)
        GLES31.glUniform2f(GLES31.glGetUniformLocation(ispComputeProgram, "uResolution"), width.toFloat(), height.toFloat())

        val groupsX = (width + 15) / 16
        val groupsY = (height + 15) / 16
        GLES31.glDispatchCompute(groupsX, groupsY, 1)
        GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)

        val finalTex = if (depthBitmap != null && bokehFStop < 11.0f) {
            val depthTex = uploadBitmapToTexture(depthBitmap)
            GLES31.glUseProgram(bokehComputeProgram)
            GLES31.glBindImageTexture(0, intermediateTex, 0, false, 0, GLES31.GL_READ_ONLY, GLES31.GL_RGBA8)
            GLES31.glBindImageTexture(1, depthTex, 0, false, 0, GLES31.GL_READ_ONLY, GLES31.GL_RGBA8)
            GLES31.glBindImageTexture(2, outputTex, 0, false, 0, GLES31.GL_WRITE_ONLY, GLES31.GL_RGBA8)

            GLES31.glUniform1f(GLES31.glGetUniformLocation(bokehComputeProgram, "uFStop"), bokehFStop)
            GLES31.glUniform2f(GLES31.glGetUniformLocation(bokehComputeProgram, "uFocusUV"), focusPointX, focusPointY)
            GLES31.glUniform2f(GLES31.glGetUniformLocation(bokehComputeProgram, "uResolution"), width.toFloat(), height.toFloat())

            GLES31.glDispatchCompute(groupsX, groupsY, 1)
            GLES31.glMemoryBarrier(GLES31.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT)
            GLES31.glDeleteTextures(1, intArrayOf(depthTex), 0)
            outputTex
        } else {
            intermediateTex
        }

        val resultBitmap = readTextureToBitmap(finalTex, width, height)

        GLES31.glDeleteTextures(4, intArrayOf(inputTex, intermediateTex, outputTex, skinTex), 0)
        return resultBitmap
    }

    private fun compileComputeProgram(source: String): Int {
        val shader = GLES31.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        GLES31.glShaderSource(shader, source)
        GLES31.glCompileShader(shader)
        val status = IntArray(1)
        GLES31.glGetShaderiv(shader, GLES31.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES31.glGetShaderInfoLog(shader)
            throw RuntimeException("Gagal mengompilasi Compute Shader: $log")
        }
        val program = GLES31.glCreateProgram()
        GLES31.glAttachShader(program, shader)
        GLES31.glLinkProgram(program)
        GLES31.glDeleteShader(shader)
        return program
    }

    private fun uploadBitmapToTexture(bitmap: Bitmap): Int {
        val texIds = IntArray(1)
        GLES31.glGenTextures(1, texIds, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texIds[0])
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MIN_FILTER, GLES31.GL_LINEAR)
        GLES31.glTexParameteri(GLES31.GL_TEXTURE_2D, GLES31.GL_TEXTURE_MAG_FILTER, GLES31.GL_LINEAR)
        GLUtils.texImage2D(GLES31.GL_TEXTURE_2D, 0, bitmap, 0)
        return texIds[0]
    }

    private fun createStorageTexture(width: Int, height: Int): Int {
        val texIds = IntArray(1)
        GLES31.glGenTextures(1, texIds, 0)
        GLES31.glBindTexture(GLES31.GL_TEXTURE_2D, texIds[0])
        GLES31.glTexStorage2D(GLES31.GL_TEXTURE_2D, 1, GLES31.GL_RGBA8, width, height)
        return texIds[0]
    }

    private fun readTextureToBitmap(texId: Int, width: Int, height: Int): Bitmap {
        val fbo = IntArray(1)
        GLES31.glGenFramebuffers(1, fbo, 0)
        GLES31.glBindFramebuffer(GLES31.GL_FRAMEBUFFER, fbo[0])
        GLES31.glFramebufferTexture2D(GLES31.GL_FRAMEBUFFER, GLES31.GL_COLOR_ATTACHMENT0, GLES31.GL_TEXTURE_2D, texId, 0)

        val buffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES31.glReadPixels(0, 0, width, height, GLES31.GL_RGBA, GLES31.GL_UNSIGNED_BYTE, buffer)
        buffer.rewind()

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(buffer)

        GLES31.glBindFramebuffer(GLES31.GL_FRAMEBUFFER, 0)
        GLES31.glDeleteFramebuffers(1, fbo, 0)
        return bitmap
    }

    private fun createSolidBitmap(w: Int, h: Int, argb: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(argb) }

    fun release() {
        if (ispComputeProgram != 0) GLES31.glDeleteProgram(ispComputeProgram)
        if (bokehComputeProgram != 0) GLES31.glDeleteProgram(bokehComputeProgram)
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(eglDisplay, eglSurface)
            EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
    }

    companion object {
        private val ISP_COMPUTE_SHADER = """
            #version 310 es
            layout(local_size_x = 16, local_size_y = 16) in;
            layout(rgba8, binding = 0) readonly uniform highp image2D uInput;
            layout(rgba8, binding = 1) readonly uniform highp image2D uSkinMask;
            layout(rgba8, binding = 2) writeonly uniform highp image2D uOutput;

            uniform int uProfile;
            uniform float uDenoise;
            uniform float uSharpen;
            uniform vec2 uResolution;

            float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }

            void main() {
                ivec2 pos = ivec2(gl_GlobalInvocationID.xy);
                ivec2 maxCoord = ivec2(uResolution) - ivec2(1);
                if (pos.x > maxCoord.x || pos.y > maxCoord.y) return;

                vec2 uv = (vec2(pos) / uResolution) * 2.0 - 1.0;
                float r2 = dot(uv, uv);
                float distScale = 1.0 - 0.018 * r2 - 0.004 * r2 * r2;
                ivec2 posR = clamp(ivec2(((uv * distScale * 0.9985) * 0.5 + 0.5) * uResolution), ivec2(0), maxCoord);
                ivec2 posG = clamp(ivec2(((uv * distScale) * 0.5 + 0.5) * uResolution), ivec2(0), maxCoord);
                ivec2 posB = clamp(ivec2(((uv * distScale * 1.0015) * 0.5 + 0.5) * uResolution), ivec2(0), maxCoord);

                vec3 center = vec3(
                    imageLoad(uInput, posR).r,
                    imageLoad(uInput, posG).g,
                    imageLoad(uInput, posB).b
                );

                float vignetteGain = 1.0 + 0.14 * r2;
                center *= vignetteGain;

                vec3 sumColor = vec3(0.0);
                float sumWeight = 0.0;
                float sigmaColor = max(0.03, 0.12 * uDenoise);
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        ivec2 samplePos = clamp(posG + ivec2(dx, dy), ivec2(0), maxCoord);
                        vec3 sc = imageLoad(uInput, samplePos).rgb * vignetteGain;
                        float dLuma = luma(sc - center);
                        float spatialW = exp(-float(dx*dx + dy*dy) / 4.5);
                        float rangeW = exp(-(dLuma * dLuma) / (2.0 * sigmaColor * sigmaColor));
                        float w = spatialW * rangeW;
                        sumColor += sc * w;
                        sumWeight += w;
                    }
                }
                vec3 denoised = sumColor / max(sumWeight, 1e-4);

                vec2 skinUV = vec2(pos) / uResolution;
                ivec2 skinCoord = clamp(ivec2(skinUV * vec2(imageSize(uSkinMask))), ivec2(0), imageSize(uSkinMask) - ivec2(1));
                float skinProb = imageLoad(uSkinMask, skinCoord).r;

                vec3 north = imageLoad(uInput, clamp(posG + ivec2(0, -1), ivec2(0), maxCoord)).rgb;
                vec3 south = imageLoad(uInput, clamp(posG + ivec2(0,  1), ivec2(0), maxCoord)).rgb;
                vec3 east  = imageLoad(uInput, clamp(posG + ivec2( 1, 0), ivec2(0), maxCoord)).rgb;
                vec3 west  = imageLoad(uInput, clamp(posG + ivec2(-1, 0), ivec2(0), maxCoord)).rgb;
                vec3 highPass = denoised - 0.25 * (north + south + east + west);
                highPass = clamp(highPass, vec3(-0.08), vec3(0.08));
                float effectiveSharpen = uSharpen * mix(1.0, 0.28, skinProb);
                vec3 sharpened = denoised + highPass * effectiveSharpen;

                vec3 color = sharpened;
                color *= mix(1.0, 1.06, skinProb * (1.0 - luma(color)));

                float Y = luma(color);
                if (uProfile == 1) {
                    float satBoost = mix(1.22, 1.04, skinProb);
                    color = mix(vec3(Y), color, satBoost);
                    color = smoothstep(vec3(-0.02), vec3(1.02), color);
                } else if (uProfile == 2) {
                    color = mix(vec3(Y), color, 0.94);
                    color.r += 0.03 * smoothstep(0.3, 0.8, Y);
                    color.b += 0.04 * (1.0 - smoothstep(0.1, 0.6, Y));
                } else if (uProfile == 3) {
                    float mono = dot(color, vec3(0.33, 0.52, 0.15));
                    mono = smoothstep(0.03, 0.97, mono);
                    color = vec3(mono);
                }

                imageStore(uOutput, pos, vec4(clamp(color, 0.0, 1.0), 1.0));
            }
        """.trimIndent()

        private val CINEMATIC_BOKEH_SHADER = """
            #version 310 es
            layout(local_size_x = 16, local_size_y = 16) in;
            layout(rgba8, binding = 0) readonly uniform highp image2D uColor;
            layout(rgba8, binding = 1) readonly uniform highp image2D uDepth;
            layout(rgba8, binding = 2) writeonly uniform highp image2D uOutput;

            uniform float uFStop;
            uniform vec2 uFocusUV;
            uniform vec2 uResolution;

            void main() {
                ivec2 pos = ivec2(gl_GlobalInvocationID.xy);
                ivec2 maxCoord = ivec2(uResolution) - ivec2(1);
                if (pos.x > maxCoord.x || pos.y > maxCoord.y) return;

                ivec2 depthSize = imageSize(uDepth);
                ivec2 focusDepthCoord = clamp(ivec2(uFocusUV * vec2(depthSize)), ivec2(0), depthSize - ivec2(1));
                float focalDepth = imageLoad(uDepth, focusDepthCoord).r;

                vec2 uv = vec2(pos) / uResolution;
                ivec2 myDepthCoord = clamp(ivec2(uv * vec2(depthSize)), ivec2(0), depthSize - ivec2(1));
                float myDepth = imageLoad(uDepth, myDepthCoord).r;

                float apertureFactor = clamp(1.4 / max(uFStop, 1.4), 0.05, 1.0);
                float cocRadius = abs(myDepth - focalDepth) * 28.0 * apertureFactor;

                if (cocRadius < 0.75) {
                    imageStore(uOutput, pos, imageLoad(uColor, pos));
                    return;
                }

                vec3 accum = vec3(0.0);
                float totalW = 0.0;
                const float goldenAngle = 2.39996323;
                for (int i = 0; i < 24; i++) {
                    float r = sqrt((float(i) + 0.5) / 24.0) * cocRadius;
                    float theta = float(i) * goldenAngle;
                    ivec2 samplePos = clamp(pos + ivec2(cos(theta) * r, sin(theta) * r), ivec2(0), maxCoord);
                    vec3 sc = imageLoad(uColor, samplePos).rgb;
                    float highlightW = 1.0 + 1.8 * smoothstep(0.80, 0.99, dot(sc, vec3(0.299, 0.587, 0.114)));
                    accum += sc * highlightW;
                    totalW += highlightW;
                }

                imageStore(uOutput, pos, vec4(accum / max(totalW, 1e-4), 1.0));
            }
        """.trimIndent()
    }
}
