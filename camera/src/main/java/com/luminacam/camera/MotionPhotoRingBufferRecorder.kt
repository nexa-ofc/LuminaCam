package com.luminacam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import androidx.camera.core.ImageProxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.nio.ByteBuffer
import java.util.ArrayDeque

class MotionPhotoRingBufferRecorder(
    private val context: Context,
    private val width: Int = 1280,
    private val height: Int = 960
) {
    private data class EncodedPacket(
        val data: ByteArray,
        val info: MediaCodec.BufferInfo,
        val isVideo: Boolean
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val bufferLock = Any()
    private val packetRing = ArrayDeque<EncodedPacket>()
    private val preWindowUs = 1_500_000L
    private val postWindowMs = 1_500L

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null

    private var audioJob: Job? = null
    @Volatile private var isRunning = false
    @Volatile private var frameCounter = 0L

    @SuppressLint("MissingPermission")
    fun startBuffering(enableAudio: Boolean) {
        if (isRunning) return
        runCatching {
            val vFmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, 10_000_000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 30)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).apply {
                configure(vFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }

            if (enableAudio) {
                val sampleRate = 44100
                val channelConfig = AudioFormat.CHANNEL_IN_STEREO
                val minBuf = AudioRecord.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
                val aFmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, minBuf * 2)
                }
                audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(aFmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    start()
                }
                audioRecord = AudioRecord(
                    MediaRecorder.AudioSource.CAMCORDER,
                    sampleRate,
                    channelConfig,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                ).apply { startRecording() }

                audioJob = scope.launch { pumpAudioLoop(minBuf) }
            }
            isRunning = true
        }
    }

    fun offerCameraFrame(image: ImageProxy) {
        if (!isRunning) return
        val encoder = videoEncoder ?: return
        val ptsUs = System.nanoTime() / 1000L

        runCatching {
            val inIdx = encoder.dequeueInputBuffer(0)
            if (inIdx >= 0) {
                val inBuf = encoder.getInputBuffer(inIdx) ?: return
                inBuf.clear()
                copyYuv420Downsampled(image, inBuf, width, height)
                val flags = if (frameCounter % 15L == 0L) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                encoder.queueInputBuffer(inIdx, 0, inBuf.position(), ptsUs, flags)
                frameCounter++
            }
            drainEncoder(encoder, isVideo = true)
        }
    }

    private suspend fun pumpAudioLoop(chunkSize: Int) {
        val pcmBuffer = ByteArray(chunkSize)
        while (scope.isActive && isRunning) {
            val recorder = audioRecord ?: break
            val encoder = audioEncoder ?: break
            val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
            if (read > 0) {
                val ptsUs = System.nanoTime() / 1000L
                val inIdx = encoder.dequeueInputBuffer(2_000)
                if (inIdx >= 0) {
                    val buf = encoder.getInputBuffer(inIdx) ?: continue
                    buf.clear()
                    val len = minOf(read, buf.remaining())
                    buf.put(pcmBuffer, 0, len)
                    encoder.queueInputBuffer(inIdx, 0, len, ptsUs, 0)
                }
                drainEncoder(encoder, isVideo = false)
            }
        }
    }

    private fun drainEncoder(codec: MediaCodec, isVideo: Boolean) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = codec.dequeueOutputBuffer(info, 0)
            if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (isVideo) videoFormat = codec.outputFormat else audioFormat = codec.outputFormat
            } else if (outIdx >= 0) {
                val outBuf = codec.getOutputBuffer(outIdx)
                if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    val bytes = ByteArray(info.size)
                    outBuf.position(info.offset)
                    outBuf.get(bytes)

                    val copyInfo = MediaCodec.BufferInfo().apply {
                        set(0, info.size, info.presentationTimeUs, info.flags)
                    }
                    synchronized(bufferLock) {
                        packetRing.addLast(EncodedPacket(bytes, copyInfo, isVideo))
                        pruneOldPacketsLocked(info.presentationTimeUs)
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
            } else {
                break
            }
        }
    }

    private fun pruneOldPacketsLocked(latestPtsUs: Long) {
        val cutoff = latestPtsUs - (preWindowUs * 2 + 400_000L)
        while (packetRing.size > 10 && packetRing.first().info.presentationTimeUs < cutoff) {
            packetRing.removeFirst()
        }
    }

    suspend fun captureThreeSecondClip(): File? {
        if (!isRunning || videoFormat == null) return null
        val shutterPtsUs = System.nanoTime() / 1000L
        delay(postWindowMs)

        val snapshot: List<EncodedPacket> = synchronized(bufferLock) {
            val minStart = shutterPtsUs - preWindowUs
            val maxEnd = shutterPtsUs + (postWindowMs * 1000L)
            val window = packetRing.filter { it.info.presentationTimeUs in minStart..maxEnd }
            val firstKeyIdx = window.indexOfFirst {
                it.isVideo && (it.info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
            }
            if (firstKeyIdx >= 0) window.drop(firstKeyIdx) else window
        }

        if (snapshot.none { it.isVideo }) return null

        val outFile = File(context.cacheDir, "motion_${System.currentTimeMillis()}.mp4")
        val muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vTrack = muxer.addTrack(videoFormat!!)
        val aTrack = audioFormat?.let { muxer.addTrack(it) } ?: -1

        muxer.start()
        val basePts = snapshot.first().info.presentationTimeUs
        for (pkt in snapshot) {
            val normalizedInfo = MediaCodec.BufferInfo().apply {
                set(0, pkt.data.size, (pkt.info.presentationTimeUs - basePts).coerceAtLeast(0L), pkt.info.flags)
            }
            val track = if (pkt.isVideo) vTrack else aTrack
            if (track >= 0) {
                muxer.writeSampleData(track, ByteBuffer.wrap(pkt.data), normalizedInfo)
            }
        }
        muxer.stop()
        muxer.release()
        return outFile
    }

    private fun copyYuv420Downsampled(src: ImageProxy, dst: ByteBuffer, dstW: Int, dstH: Int) {
        val yPlane = src.planes[0]
        val uPlane = src.planes[1]
        val vPlane = src.planes[2]
        val scaleX = src.width.toFloat() / dstW
        val scaleY = src.height.toFloat() / dstH

        for (y in 0 until dstH) {
            val sy = (y * scaleY).toInt().coerceIn(0, src.height - 1)
            val rowOff = sy * yPlane.rowStride
            for (x in 0 until dstW) {
                val sx = (x * scaleX).toInt().coerceIn(0, src.width - 1)
                dst.put(yPlane.buffer.get(rowOff + sx))
            }
        }
        for (y in 0 until dstH / 2) {
            val sy = (y * scaleY).toInt().coerceIn(0, (src.height / 2) - 1)
            val uvRow = sy * uPlane.rowStride
            for (x in 0 until dstW / 2) {
                val sx = (x * scaleX).toInt().coerceIn(0, (src.width / 2) - 1)
                val idx = uvRow + sx * uPlane.pixelStride
                dst.put(uPlane.buffer.get(idx))
                dst.put(vPlane.buffer.get(idx))
            }
        }
    }

    fun release() {
        isRunning = false
        audioJob?.cancel()
        runCatching { audioRecord?.stop(); audioRecord?.release() }
        runCatching { videoEncoder?.stop(); videoEncoder?.release() }
        runCatching { audioEncoder?.stop(); audioEncoder?.release() }
    }
}
