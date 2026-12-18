package com.kainuwa.kcast_native

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface

/**
 * One hardware H.264 encoder shared by every viewer.
 * The screen is drawn into [start]'s surface; encoded frames go to the listener.
 */
class VideoEncoder(
    private val width: Int,
    private val height: Int,
    private val bitrate: Int,
    private val fps: Int,
    private val listener: Listener
) {
    interface Listener {
        fun onConfig(data: ByteArray)
        fun onFrame(data: ByteArray, keyFrame: Boolean, ptsUs: Long)
        fun onError(message: String)
    }

    private var codec: MediaCodec? = null
    private var thread: HandlerThread? = null

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
            // Surface input: nothing to do.
        }

        override fun onOutputBufferAvailable(
            codec: MediaCodec,
            index: Int,
            info: MediaCodec.BufferInfo
        ) {
            try {
                val buffer = codec.getOutputBuffer(index)
                if (buffer != null && info.size > 0) {
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    val bytes = ByteArray(info.size)
                    buffer.get(bytes)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) {
                        listener.onConfig(bytes)
                    } else {
                        val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
                        listener.onFrame(bytes, key, info.presentationTimeUs)
                    }
                }
                codec.releaseOutputBuffer(index, false)
            } catch (e: Exception) {
                // Encoder was stopped while a buffer was in flight.
            }
        }

        override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
            listener.onError("Video encoder error: ${e.message}")
        }

        override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
            // SPS/PPS arrive as a CODEC_CONFIG buffer.
        }
    }

    /** Starts the encoder and returns the surface the screen must be drawn into. */
    fun start(): Surface {
        val t = HandlerThread("kcast-encoder")
        t.start()
        thread = t
        val handler = Handler(t.looper)

        var surface: Surface? = null
        var created: MediaCodec? = null
        var lastError: Exception? = null
        // First try with low-latency hints, then with the plain format.
        for (extras in listOf(true, false)) {
            try {
                val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                try {
                    c.setCallback(callback, handler)
                    c.configure(buildFormat(extras), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    surface = c.createInputSurface()
                    c.start()
                    created = c
                } catch (e: Exception) {
                    try {
                        c.release()
                    } catch (x: Exception) {
                        // Ignore.
                    }
                    throw e
                }
                break
            } catch (e: Exception) {
                lastError = e
            }
        }
        val finalCodec = created
        val finalSurface = surface
        if (finalCodec == null || finalSurface == null) {
            t.quitSafely()
            thread = null
            throw IllegalStateException(
                "This phone could not start the H.264 encoder (${width}x$height): ${lastError?.message}"
            )
        }
        codec = finalCodec
        return finalSurface
    }

    private fun buildFormat(extras: Boolean): MediaFormat {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        format.setInteger(
            MediaFormat.KEY_COLOR_FORMAT,
            MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
        )
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        if (extras) {
            // Repeat the last frame so a still screen keeps producing output.
            format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000L)
            format.setInteger(
                MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR
            )
            if (Build.VERSION.SDK_INT >= 23) {
                format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            }
            if (Build.VERSION.SDK_INT >= 30) {
                format.setInteger(MediaFormat.KEY_LATENCY, 1)
            }
        }
        return format
    }

    /** Changes the target bitrate while encoding (used when the Wi-Fi link gets weak). */
    fun setBitrate(bitsPerSecond: Int) {
        try {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitsPerSecond)
            codec?.setParameters(params)
        } catch (e: Exception) {
            // Encoder not running or does not support live changes.
        }
    }

    /** Asks the encoder for a key frame so a new viewer can start decoding. */
    fun requestKeyFrame() {
        try {
            val params = Bundle()
            params.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
            codec?.setParameters(params)
        } catch (e: Exception) {
            // Encoder not running.
        }
    }

    fun stop() {
        val c = codec
        codec = null
        if (c != null) {
            try {
                c.stop()
            } catch (e: Exception) {
                // Already stopped.
            }
            try {
                c.release()
            } catch (e: Exception) {
                // Already released.
            }
        }
        thread?.quitSafely()
        thread = null
    }
}
