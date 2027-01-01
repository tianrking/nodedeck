package eu.w0x7ce.nodedeck.android.vision

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.util.Log
import java.io.File
import java.nio.ByteBuffer

data class EncodedH264Frame(
    val timestampNs: Long,
    val annexBBytes: ByteArray,
    val isKeyFrame: Boolean,
    val width: Int,
    val height: Int,
)

/**
 * Hardware-accelerated Android MediaCodec H.264 encoder + zero-copy MediaMuxer MP4 recorder.
 *
 * - Caches SPS/PPS codec-config NAL units and prepends them to every IDR keyframe so late-joining
 *   Foxglove `foxglove.CompressedVideo` viewers decode immediately.
 * - Optionally records the exact encoded H.264 bitstream into an `.mp4` file via `MediaMuxer`
 *   ready for Hugging Face LeRobot v2.1 dataset export (`observation.images.<role>/episode_000000.mp4`).
 */
class H264HardwareEncoder(
    private val width: Int = 640,
    private val height: Int = 480,
    private val fps: Int = 30,
    private val bitrateBps: Int = 2_500_000,
    private val iFrameIntervalSec: Int = 1,
    private val onFrame: (EncodedH264Frame) -> Unit,
) {
    companion object {
        private const val TAG = "H264HardwareEncoder"
    }

    private val lock = Any()
    private var codec: MediaCodec? = null
    private var colorFormat: Int = MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
    private var spsPps: ByteArray? = null
    private var started = false
    private var firstPtsUs: Long = -1L

    // Optional MediaMuxer MP4 writer
    private var muxer: MediaMuxer? = null
    private var muxerTrackIndex: Int = -1
    private var muxerStarted = false
    private var muxerWaitingForKeyFrame = true
    private var muxerOutputFile: File? = null
    private var pendingOutputFormat: MediaFormat? = null

    @Volatile var isRunning: Boolean = false
        private set

    fun start(): Boolean = synchronized(lock) {
        if (started) return true
        return try {
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val caps = enc.codecInfo.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
            colorFormat = when {
                caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar) ->
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420SemiPlanar
                caps.colorFormats.contains(MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) ->
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar
                else -> MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible
            }

            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, colorFormat)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateBps)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSec)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                }
            }
            enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            codec = enc
            started = true
            isRunning = true
            firstPtsUs = -1L
            spsPps = null
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start H.264 MediaCodec encoder", t)
            runCatching { codec?.release() }
            codec = null
            started = false
            isRunning = false
            false
        }
    }

    fun startMp4Recording(outputFile: File): Boolean = synchronized(lock) {
        stopMp4RecordingInternal()
        return try {
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxerOutputFile = outputFile
            muxerTrackIndex = -1
            muxerStarted = false
            muxerWaitingForKeyFrame = true
            pendingOutputFormat?.let { fmt ->
                muxerTrackIndex = muxer!!.addTrack(fmt)
                muxer!!.start()
                muxerStarted = true
            }
            true
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start MediaMuxer MP4 recording", t)
            stopMp4RecordingInternal()
            false
        }
    }

    fun stopMp4Recording(): File? = synchronized(lock) {
        stopMp4RecordingInternal()
    }

    private fun stopMp4RecordingInternal(): File? {
        val out = muxerOutputFile
        val m = muxer
        muxer = null
        muxerOutputFile = null
        muxerTrackIndex = -1
        val wasStarted = muxerStarted
        muxerStarted = false
        muxerWaitingForKeyFrame = true
        if (m != null) {
            runCatching { if (wasStarted) m.stop() }
            runCatching { m.release() }
        }
        return if (wasStarted && out != null && out.exists() && out.length() > 0L) out else null
    }

    /**
     * Encodes an NV21 camera frame (same size as `width * height * 3 / 2`) into H.264 Annex-B.
     */
    fun encodeNv21(nv21: ByteArray, srcW: Int, srcH: Int, timestampNs: Long): Unit = synchronized(lock) {
        val enc = codec ?: return
        if (!started || srcW != width || srcH != height) return
        val expectedSize = width * height * 3 / 2
        if (nv21.size < expectedSize) return

        val yuvInput = if (colorFormat == MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Planar) {
            nv21ToI420(nv21, width, height)
        } else {
            nv21ToNv12(nv21, width, height)
        }

        val ptsUs = if (firstPtsUs < 0L) {
            firstPtsUs = timestampNs / 1_000L
            0L
        } else {
            ((timestampNs / 1_000L) - firstPtsUs).coerceAtLeast(0L)
        }

        try {
            val inIdx = enc.dequeueInputBuffer(0L)
            if (inIdx >= 0) {
                val inBuf = enc.getInputBuffer(inIdx)
                if (inBuf != null) {
                    inBuf.clear()
                    val len = yuvInput.size.coerceAtMost(inBuf.remaining())
                    inBuf.put(yuvInput, 0, len)
                    enc.queueInputBuffer(inIdx, 0, len, ptsUs, 0)
                }
            }
            drainOutput(enc, timestampNs)
        } catch (t: Throwable) {
            Log.w(TAG, "H.264 encode error: ${t.message}")
        }
    }

    private fun drainOutput(enc: MediaCodec, timestampNs: Long) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val outIdx = enc.dequeueOutputBuffer(info, 0L)
            when {
                outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val fmt = enc.outputFormat
                    pendingOutputFormat = fmt
                    val m = muxer
                    if (m != null && !muxerStarted) {
                        runCatching {
                            muxerTrackIndex = m.addTrack(fmt)
                            m.start()
                            muxerStarted = true
                        }.onFailure { Log.w(TAG, "Muxer start failed: ${it.message}") }
                    }
                }
                outIdx >= 0 -> {
                    val outBuf = enc.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        val chunk = ByteArray(info.size)
                        outBuf.get(chunk)

                        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        val isKey = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0

                        if (isConfig) {
                            spsPps = chunk
                        } else {
                            // Prepend SPS/PPS onto every IDR keyframe for late-joining Foxglove clients
                            val payload = if (isKey && spsPps != null) {
                                spsPps!! + chunk
                            } else {
                                chunk
                            }
                            onFrame(
                                EncodedH264Frame(
                                    timestampNs = timestampNs,
                                    annexBBytes = payload,
                                    isKeyFrame = isKey,
                                    width = width,
                                    height = height,
                                ),
                            )

                            val m = muxer
                            if (m != null && muxerStarted && muxerTrackIndex >= 0) {
                                if (!muxerWaitingForKeyFrame || isKey) {
                                    muxerWaitingForKeyFrame = false
                                    val sampleBuf = ByteBuffer.wrap(chunk)
                                    val sampleInfo = MediaCodec.BufferInfo().apply {
                                        offset = 0
                                        size = chunk.size
                                        presentationTimeUs = info.presentationTimeUs
                                        flags = info.flags
                                    }
                                    runCatching { m.writeSampleData(muxerTrackIndex, sampleBuf, sampleInfo) }
                                }
                            }
                        }
                    }
                    enc.releaseOutputBuffer(outIdx, false)
                }
            }
        }
    }

    fun stop() = synchronized(lock) {
        stopMp4RecordingInternal()
        isRunning = false
        started = false
        pendingOutputFormat = null
        val enc = codec
        codec = null
        if (enc != null) {
            runCatching { enc.stop() }
            runCatching { enc.release() }
        }
    }

    private fun nv21ToNv12(nv21: ByteArray, w: Int, h: Int): ByteArray {
        val out = nv21.copyOf()
        val ySize = w * h
        var i = ySize
        while (i + 1 < nv21.size) {
            out[i] = nv21[i + 1]     // U
            out[i + 1] = nv21[i]     // V
            i += 2
        }
        return out
    }

    private fun nv21ToI420(nv21: ByteArray, w: Int, h: Int): ByteArray {
        val ySize = w * h
        val chromaSize = ySize / 4
        val out = ByteArray(ySize + chromaSize * 2)
        System.arraycopy(nv21, 0, out, 0, ySize)
        var uPos = ySize
        var vPos = ySize + chromaSize
        var i = ySize
        while (i + 1 < nv21.size && vPos < out.size) {
            out[vPos++] = nv21[i]     // V
            out[uPos++] = nv21[i + 1] // U
            i += 2
        }
        return out
    }
}
