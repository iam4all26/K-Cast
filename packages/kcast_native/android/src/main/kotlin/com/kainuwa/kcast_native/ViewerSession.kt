package com.kainuwa.kcast_native

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.math.BigInteger
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Viewer side: connects to a broadcaster, decodes H.264 in hardware onto a surface. */
class ViewerSession(
    private val host: String,
    private val port: Int,
    private val pin: String,
    private val name: String,
    private val onClosed: (String?) -> Unit,
    private val onResize: (Int, Int) -> Unit = { _, _ -> }
) {
    var width = 0
        private set
    var height = 0
        private set

    private var socket: Socket? = null
    private var input: DataInputStream? = null
    private var codec: MediaCodec? = null
    private var cipher: SessionCipher? = null
    @Volatile
    private var freeInputs = LinkedBlockingQueue<Int>()
    private var outSurface: Surface? = null

    @Volatile
    private var closed = false

    private fun explain(line: String): String = when (line) {
        "ERR pin" -> "Wrong PIN."
        "ERR full" -> "This broadcast is full."
        "ERR denied" -> "The broadcaster did not approve your request."
        "ERR closed" -> "The broadcaster is not accepting new viewers right now."
        "ERR locked" -> "Too many wrong PINs. Try again in a few minutes."
        else -> "Unexpected reply from the broadcaster."
    }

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
            val safeName = name.filter { !it.isISOControl() }.trim().take(40)
            val srp = Srp.Client(pin.trim())
            out.write("KCAST3 ${Srp.hex(Srp.pad(srp.publicA()))} $safeName\n".toByteArray())
            out.flush()
            val ins = DataInputStream(BufferedInputStream(s.getInputStream(), 65536))
            input = ins

            val first = readLine(ins, 1024)
            if (!first.startsWith("SRP ")) {
                close()
                return explain(first)
            }
            val parts = first.split(" ")
            if (parts.size != 3) {
                close()
                return "Unexpected reply from the broadcaster."
            }
            val proof = srp.process(Srp.unhex(parts[1]), BigInteger(1, Srp.unhex(parts[2])))
            if (proof == null) {
                close()
                return "Could not verify the broadcaster."
            }
            out.write("M1 ${Srp.hex(proof)}\n".toByteArray())
            out.flush()

            val second = readLine(ins, 256)
            if (!second.startsWith("M2 ")) {
                close()
                return explain(second)
            }
            if (!srp.verifyServer(Srp.unhex(second.substring(3)))) {
                close()
                return "Could not verify the broadcaster."
            }
            // From here on the broadcaster has proven it knows the PIN.
            val third = readLine(ins, 64)
            if (third != "OK") {
                close()
                return explain(third)
            }
            val key = srp.key()
            if (key == null) {
                close()
                return "Could not verify the broadcaster."
            }
            val c = SessionCipher(key, "kcast s2c v1")
            cipher = c

            // First encrypted packet carries the picture size.
            val first9 = readPacket(ins, c)
            if (first9.type != 9) {
                close()
                return "Unexpected reply from the broadcaster."
            }
            val size = String(first9.data).split(" ")
            width = size[0].toInt()
            height = size[1].toInt()
            s.soTimeout = 0
            return null
        } catch (e: Exception) {
            close()
            return "Could not connect to $host:$port (${e.message})"
        }
    }

    private class Plain(val type: Int, val pts: Long, val data: ByteArray)

    /** Reads and decrypts one packet. Throws if it was altered. */
    private fun readPacket(ins: DataInputStream, c: SessionCipher): Plain {
        val header = ByteArray(13)
        ins.readFully(header)
        val bb = ByteBuffer.wrap(header)
        val type = bb.get().toInt()
        val len = bb.getInt()
        val pts = bb.getLong()
        if (len < SessionCipher.TAG_BYTES || len > 4_000_000) throw IOException("Bad frame size")
        val sealed = ByteArray(len)
        ins.readFully(sealed)
        return Plain(type, pts, c.open(type, pts, sealed))
    }

    /** Starts decoding into [surface]. Call after a successful [connect]. */
    fun start(surface: Surface) {
        outSurface = surface
        codec = createDecoder(surface)
        Thread({ readLoop() }, "kcast-viewer-read").start()
    }

    /**
     * All H.264 decoders on this device: hardware first, software last.
     * Some projectors and TV boxes ship a hardware decoder that refuses
     * certain sizes or options (error -1010), so we try them one by one.
     */
    private fun decoderNames(): List<String> {
        val hardware = ArrayList<String>()
        val software = ArrayList<String>()
        try {
            for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
                if (info.isEncoder) continue
                if (!info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) }) continue
                val name = info.name
                if (name.endsWith(".secure")) continue
                val isSoftware = (Build.VERSION.SDK_INT >= 29 && info.isSoftwareOnly) ||
                    name.startsWith("OMX.google.") || name.startsWith("c2.android.")
                if (isSoftware) software.add(name) else hardware.add(name)
            }
        } catch (e: Exception) {
            // Fall back to the default decoder below.
        }
        return hardware + software
    }

    private fun createDecoder(surface: Surface): MediaCodec {
        val names = decoderNames()
        val tries = ArrayList<String?>()
        tries.addAll(names)
        if (tries.isEmpty()) tries.add(null) // null = let Android choose
        val failures = StringBuilder()

        for (name in tries) {
            // First with low latency (Android 11+), then without it.
            val latencyModes = if (Build.VERSION.SDK_INT >= 30) listOf(true, false) else listOf(false)
            for (lowLatency in latencyModes) {
                var c: MediaCodec? = null
                try {
                    val format = MediaFormat.createVideoFormat(
                        MediaFormat.MIMETYPE_VIDEO_AVC,
                        width,
                        height
                    )
                    if (lowLatency) {
                        format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                    }
                    val inputs = LinkedBlockingQueue<Int>()
                    c = if (name != null) {
                        MediaCodec.createByCodecName(name)
                    } else {
                        MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    }
                    c.setCallback(object : MediaCodec.Callback() {
                        override fun onInputBufferAvailable(codec: MediaCodec, index: Int) {
                            inputs.offer(index)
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
                            // Size is known from the handshake and resize packets.
                        }
                    })
                    c.configure(format, surface, null, 0)
                    c.start()
                    freeInputs = inputs
                    return c
                } catch (e: Exception) {
                    failures.append(name ?: "default")
                        .append(if (lowLatency) " (low-latency)" else "")
                        .append(": ")
                        .append(e.message)
                        .append("; ")
                    try {
                        c?.release()
                    } catch (x: Exception) {
                        // Ignore.
                    }
                }
            }
        }
        throw IllegalStateException(
            "no H.264 decoder accepted ${width}x$height. Tried: $failures"
        )
    }

    /** The broadcaster rotated: rebuild the decoder at the new size. */
    private fun resizeDecoder(w: Int, h: Int) {
        val surface = outSurface ?: return
        val old = codec
        codec = null
        if (old != null) {
            try {
                old.stop()
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                old.release()
            } catch (e: Exception) {
                // Ignore.
            }
        }
        width = w
        height = h
        codec = createDecoder(surface)
        onResize(w, h)
    }

    private fun readLoop() {
        val ins = input ?: return
        try {
            val c0 = cipher ?: return
            while (!closed) {
                val packet = readPacket(ins, c0)
                val type = packet.type
                val pts = packet.pts
                val payload = packet.data

                if (type == 3) {
                    val parts = String(payload).split(" ")
                    if (parts.size == 2) {
                        resizeDecoder(parts[0].toInt(), parts[1].toInt())
                    }
                    continue
                }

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
        } catch (e: java.security.GeneralSecurityException) {
            finish("The stream was altered or corrupted, so it was stopped.")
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
