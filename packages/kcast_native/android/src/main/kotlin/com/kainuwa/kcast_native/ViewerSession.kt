package com.kainuwa.kcast_native

import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.Socket
import java.net.SocketTimeoutException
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
    private val onResize: (Int, Int) -> Unit = { _, _ -> },
    /** Once a second: a short status line and how many pictures were shown so far. */
    private val onStats: (String, Int, Int) -> Unit = { _, _, _ -> },
    /** Decoder tried first (the one that worked last time on this device). */
    private val preferredDecoder: String? = null,
    /** Decoders that showed nothing before: skipped, so joining is quick. */
    private val skipDecoders: Set<String> = emptySet(),
    /** Called with a decoder's name and whether it produced pictures. */
    private val onDecoderResult: (String, Boolean) -> Unit = { _, _ -> }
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

    /** Secret for the UDP video path; null if the broadcaster only offers TCP. */
    private var udpToken: ByteArray? = null
    private var udpSocket: DatagramSocket? = null

    /** SPS/PPS last given to the decoder (it is repeated inside every key frame). */
    @Volatile
    private var lastConfig: ByteArray? = null

    @Volatile
    private var closed = false

    // Which decoder is running and whether it really produces pictures.
    @Volatile
    private var decoderName = ""
    private val inCount = java.util.concurrent.atomic.AtomicLong(0)
    private val outCount = java.util.concurrent.atomic.AtomicLong(0)

    @Volatile
    private var decoderStarted = 0L
    private val badDecoders = HashSet<String>()
    private val swapLock = Any()

    @Volatile
    private var savedConfig: ByteArray? = null

    @Volatile
    private var forceKeyRequest = false

    @Volatile
    private var udpActive = false

    @Volatile
    private var goodReported = false

    // How far behind the broadcaster the picture is running.
    @Volatile
    private var firstArrivalMs = 0L

    @Volatile
    private var firstPtsUs = 0L

    @Volatile
    private var lagMs = 0L

    private fun noteFrame(ptsUs: Long) {
        val now = System.currentTimeMillis()
        if (firstArrivalMs == 0L) {
            firstArrivalMs = now
            firstPtsUs = ptsUs
            return
        }
        val lag = (now - firstArrivalMs) - (ptsUs - firstPtsUs) / 1000
        lagMs = if (lag > 0) lag else 0
    }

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
            udpToken = try {
                if (size.size >= 3) Srp.unhex(size[2]).takeIf { it.size == UdpVideo.TOKEN_BYTES } else null
            } catch (e: Exception) {
                null
            }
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
        badDecoders.addAll(skipDecoders)
        if (decoderNames().all { it in badDecoders }) badDecoders.clear()
        codec = createDecoder(surface)
        Thread({ readLoop() }, "kcast-viewer-read").start()
        Thread({ watchdog() }, "kcast-viewer-watch").start()
        val token = udpToken
        if (token != null) {
            Thread({ udpLoop(token) }, "kcast-viewer-udp").start()
        }
    }

    private fun sendUdp(sock: DatagramSocket, data: ByteArray) {
        try {
            sock.send(DatagramPacket(data, data.size))
        } catch (e: IOException) {
            // Network briefly unavailable: it is repeated soon.
        }
    }

    /**
     * Receives the video over UDP (the normal path), asks for missing pieces,
     * reports loss, and drops frames that cannot be completed in time. If the
     * broadcaster never answers, the same video arrives over TCP instead.
     */
    private fun udpLoop(token: ByteArray) {
        val c = cipher ?: return
        val sock: DatagramSocket
        try {
            sock = DatagramSocket()
            try {
                sock.receiveBufferSize = 1 shl 20
            } catch (e: Exception) {
                // Keep the default.
            }
            sock.connect(InetSocketAddress(host, port))
            sock.soTimeout = 15
            udpSocket = sock
        } catch (e: Exception) {
            return // TCP will carry the video.
        }
        val rx = UdpVideo.Receiver(250)
        val sink = UdpVideo.Sink { id, kind, pts, sealed -> showFrame(c, rx, id, kind, pts, sealed) }
        val buf = ByteArray(UdpVideo.MAX_DATAGRAM + 64)
        val packet = DatagramPacket(buf, buf.size)
        var active = false
        var lastRx = System.currentTimeMillis()
        var lastFeedback = 0L
        var lastKeyAsk = 0L
        while (!closed) {
            if (forceKeyRequest) {
                forceKeyRequest = false
                rx.forceNeedKey()
            }
            var now: Long
            try {
                packet.length = buf.size
                sock.receive(packet)
                now = System.currentTimeMillis()
                lastRx = now
                active = true
                if (!udpActive) KLog.add("viewer", "video is arriving over UDP")
                udpActive = true
                rx.accept(buf, packet.length, now)
            } catch (e: SocketTimeoutException) {
                now = System.currentTimeMillis()
            } catch (e: PortUnreachableException) {
                // The broadcaster's UDP side is not reachable (yet).
                try {
                    Thread.sleep(50)
                } catch (x: InterruptedException) {
                    return
                }
                now = System.currentTimeMillis()
            } catch (e: IOException) {
                if (closed) return
                try {
                    Thread.sleep(50)
                } catch (x: InterruptedException) {
                    return
                }
                now = System.currentTimeMillis()
            }

            try {
                rx.process(now, sink)
            } catch (e: Exception) {
                rx.forceNeedKey()
            }

            val nacks = rx.nacks(now)
            var i = 0
            while (i < nacks.size) {
                val to = minOf(i + 100, nacks.size)
                sendUdp(sock, UdpVideo.nack(token, nacks, i, to))
                i = to
            }

            // Hello until video flows, then a report every second (also keeps us "alive").
            val askKey = rx.needsKeyFrame() && now - lastKeyAsk >= 500
            val interval = if (active) 1000L else 200L
            if (askKey || now - lastFeedback >= interval) {
                if (askKey) lastKeyAsk = now
                lastFeedback = now
                sendUdp(sock, UdpVideo.feedback(token, askKey, rx.takeLost()))
            }

            if (active && now - lastRx > 8000) {
                finish("The connection was lost. Move closer and join again.")
                return
            }
        }
    }

    /** Decrypts one frame from the UDP path and gives it to the decoder. */
    private fun showFrame(
        c: SessionCipher,
        rx: UdpVideo.Receiver,
        frameId: Int,
        kind: Int,
        pts: Long,
        sealed: ByteArray
    ) {
        try {
            val plain = c.openAt(kind, pts, sealed, frameId.toLong() and 0xFFFFFFFFL)
            noteFrame(pts)
            if (kind == UdpVideo.KIND_KEY) {
                // Key frame unit: width, height, SPS/PPS length, SPS/PPS, frame.
                val bb = ByteBuffer.wrap(plain)
                val w = bb.short.toInt() and 0xFFFF
                val h = bb.short.toInt() and 0xFFFF
                val cfgLen = bb.int
                if (cfgLen < 0 || cfgLen > bb.remaining()) throw IOException("Bad key frame")
                val cfg = ByteArray(cfgLen)
                bb.get(cfg)
                val frame = ByteArray(bb.remaining())
                bb.get(frame)
                if (w > 0 && h > 0 && (w != width || h != height)) resizeDecoder(w, h)
                if (cfg.isNotEmpty()) savedConfig = cfg
                if (cfg.isNotEmpty() && !cfg.contentEquals(lastConfig)) {
                    if (!queueInput(cfg, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) {
                        rx.forceNeedKey()
                        return
                    }
                    lastConfig = cfg
                }
                if (!queueInput(frame, pts, MediaCodec.BUFFER_FLAG_KEY_FRAME)) rx.forceNeedKey()
            } else if (!queueInput(plain, pts, 0)) {
                rx.forceNeedKey()
            }
        } catch (e: Exception) {
            rx.forceNeedKey()
        }
    }

    /** Gives one buffer to the decoder. False if the decoder had no free input in time. */
    private fun queueInput(data: ByteArray, pts: Long, flags: Int): Boolean {
        val c = codec ?: return false
        val index = freeInputs.poll(100, TimeUnit.MILLISECONDS) ?: return false
        val buffer = c.getInputBuffer(index)
        if (buffer == null || data.size > buffer.capacity()) {
            freeInputs.offer(index)
            return false
        }
        buffer.clear()
        buffer.put(data)
        c.queueInputBuffer(index, 0, data.size, pts, flags)
        if ((flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) inCount.incrementAndGet()
        return true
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
        val all = hardware + software
        val first = preferredDecoder
        return if (first != null && first in all) listOf(first) + all.filter { it != first } else all
    }

    private fun createDecoder(surface: Surface): MediaCodec {
        val names = decoderNames().filter { it !in badDecoders }
        if (names.isEmpty() && badDecoders.isNotEmpty()) {
            throw IllegalStateException(
                "none of this device's video decoders could show the picture (${badDecoders.joinToString()})"
            )
        }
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
                                outCount.incrementAndGet()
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
                    lastConfig = null
                    KLog.add("viewer", "decoder started: ${name ?: "default"}${if (lowLatency) " (low-latency)" else ""} at ${width}x$height")
                    decoderName = name ?: "default"
                    goodReported = false
                    inCount.set(0)
                    outCount.set(0)
                    decoderStarted = System.currentTimeMillis()
                    return c
                } catch (e: Exception) {
                    KLog.add("viewer", "decoder refused: ${name ?: "default"}${if (lowLatency) " (low-latency)" else ""}: ${e.message}")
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
        firstArrivalMs = 0L
        synchronized(swapLock) {
            codec = createDecoder(surface)
        }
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
                if (type == 1 || type == 2) noteFrame(pts)

                if (type == 3) {
                    val parts = String(payload).split(" ")
                    if (parts.size == 2) {
                        resizeDecoder(parts[0].toInt(), parts[1].toInt())
                    }
                    continue
                }

                val index = freeInputs.poll(1000, TimeUnit.MILLISECONDS) ?: continue
                val c = codec ?: continue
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
                try {
                    c.queueInputBuffer(index, 0, payload.size, pts, flags)
                    if (type == 0) savedConfig = payload else inCount.incrementAndGet()
                } catch (e: IllegalStateException) {
                    // The decoder was just replaced; the next frame goes to the new one.
                }
            }
        } catch (e: java.security.GeneralSecurityException) {
            finish("The stream was altered or corrupted, so it was stopped.")
        } catch (e: Exception) {
            finish("The broadcast ended or the connection was lost.")
        }
    }

    /**
     * Some projectors accept a decoder but never show a picture. If frames go in and
     * nothing comes out, move on to the next decoder (software last).
     */
    private fun watchdog() {
        var lastStat = 0L
        var statTick = 0
        while (!closed) {
            try {
                Thread.sleep(500)
            } catch (e: InterruptedException) {
                return
            }
            val now = System.currentTimeMillis()
            val out = outCount.get()
            val inn = inCount.get()
            if (out > 0L && !goodReported) {
                goodReported = true
                KLog.add("viewer", "first picture shown by $decoderName after ${now - decoderStarted} ms")
                onDecoderResult(decoderName, true)
            }
            if (out == 0L && inn >= 10 && now - decoderStarted > 1800) {
                if (!switchDecoder()) return
            }
            if (now - lastStat >= 1000) {
                lastStat = now
                val transport = if (udpActive) "UDP" else "TCP"
                statTick++
                if (statTick % 5 == 0) KLog.add("viewer", "$decoderName $transport in=$inn shown=$out behind=${lagMs}ms")
                onStats("$decoderName | $transport | in $inn | shown $out | behind ${lagMs / 1000.0}s", out.toInt(), lagMs.toInt())
            }
        }
    }

    private fun switchDecoder(): Boolean {
        val surface = outSurface ?: return false
        synchronized(swapLock) {
            if (closed) return false
            badDecoders.add(decoderName)
            KLog.add("viewer", "$decoderName gave no picture, trying another decoder")
            onDecoderResult(decoderName, false)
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
            try {
                codec = createDecoder(surface)
            } catch (e: Exception) {
                finish("The video could not be shown on this device: ${e.message}")
                return false
            }
            savedConfig?.let { queueInput(it, 0L, MediaCodec.BUFFER_FLAG_CODEC_CONFIG) }
            forceKeyRequest = true
        }
        return true
    }

    private fun finish(message: String?) {
        if (closed) return
        KLog.add("viewer", "ended: ${message ?: "disconnected"}")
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
        try {
            udpSocket?.close()
        } catch (e: Exception) {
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
