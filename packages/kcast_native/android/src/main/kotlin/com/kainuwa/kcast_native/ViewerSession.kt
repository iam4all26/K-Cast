package com.kainuwa.kcast_native

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Viewer side: connects to a broadcaster, decodes H.264 in hardware onto a surface. */
class ViewerSession(
    private val host: String,
    private val port: Int,
    private val pin: String,
    private val name: String,
    private val onClosed: (String?) -> Unit
) {
    var width = 0
        private set
    var height = 0
        private set

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var codec: MediaCodec? = null
    private val freeInputs = LinkedBlockingQueue<Int>()

    @Volatile
    private var closed = false

    /** Blocking. Returns null on success, otherwise a message for the user. */
    fun connect(): String? {
        try {
            val s = Socket()
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), 3000)
            // Waiting for the broadcaster to approve can take up to 30 seconds.
            s.soTimeout = 40000
            socket = s
            val out = s.getOutputStream()
            val safePin = if (pin.isEmpty()) "-" else pin
            val safeName = name.filter { !it.isISOControl() }.trim().take(40)
            out.write("KCAST2 $safePin $safeName\n".toByteArray())
            out.flush()
            val ins = DataInputStream(BufferedInputStream(s.getInputStream(), 65536))
            input = ins
            val line = readLine(ins)
            if (line.startsWith("OK ")) {
                val parts = line.split(" ")
                width = parts[1].toInt()
                height = parts[2].toInt()
            } else if (line == "ERR pin") {
                close()
                return "Wrong PIN."
            } else if (line == "ERR full") {
                close()
                return "This broadcast is full."
            } else if (line == "ERR denied") {
                close()
                return "The broadcaster did not approve your request."
            } else if (line == "ERR closed") {
                close()
                return "The broadcaster is not accepting new viewers right now."
            } else {
                close()
                return "Unexpected reply from the broadcaster."
            }
            s.soTimeout = 0
            return null
        } catch (e: Exception) {
            close()
            return "Could not connect to $host:$port (${e.message})"
        }
    }

    /** Starts decoding into [surface]. Call after a successful [connect]. */
    fun start(surface: Surface) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        if (Build.VERSION.SDK_INT >= 30) {
            format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        c.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                freeInputs.offer(index)
            }

            override fun onOutputBufferAvailable(
                codec: MediaCodec,
                index: Int,
                info: MediaCodec.BufferInfo
            ) {
                try {
                    codec.releaseOutputBuffer(index, true)
                } catch (e: Exception) {
                    // Decoder was stopped.
                }
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                finish("Video decoder error: ${e.message}")
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) {
                // Size is known from the handshake.
            }
        })
        c.configure(format, surface, null, 0)
        c.start()
        codec = c
        Thread({ readLoop() }, "kcast-viewer-read").start()
    }

    private fun readLoop() {
        val ins = input ?: return
        try {
            val header = ByteArray(13)
            while (!closed) {
                ins.readFully(header)
                val bb = ByteBuffer.wrap(header)
                val type = bb.get().toInt()
                val len = bb.getInt()
                val pts = bb.getLong()
                if (len < 0 || len > 4_000_000) throw IOException("Bad frame size")
                val payload = ByteArray(len)
                ins.readFully(payload)

                val index = freeInputs.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                val c = codec ?: break
                val buffer = c.getInputBuffer(index) ?: continue
                buffer.clear()
                if (payload.size > buffer.capacity()) {
                    freeInputs.offer(index)
                    continue
                }
                buffer.put(payload)
                val flags = when (type) {
                    0 -> MediaCodec.BUFFER_FLAG_CODEC_CONFIG
                    1 -> MediaCodec.BUFFER_FLAG_KEY_FRAME
                    else -> 0
                }
                c.queueInputBuffer(index, 0, payload.size, pts, flags)
            }
        } catch (e: Exception) {
            finish("The broadcast ended or the connection was lost.")
        }
    }

    private fun finish(message: String?) {
        if (closed) return
        close()
        onClosed(message)
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        try {
            socket?.close()
        } catch (e: IOException) {
            // Ignore.
        }
        val c = codec
        codec = null
        if (c != null) {
            try {
                c.stop()
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                c.release()
            } catch (e: Exception) {
                // Ignore.
            }
        }
        freeInputs.clear()
    }
}
