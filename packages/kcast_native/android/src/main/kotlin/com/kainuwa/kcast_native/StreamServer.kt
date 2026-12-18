package com.kainuwa.kcast_native

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.math.BigInteger
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Phone-hosted fan-out. The encoder output is produced once and the same
 * bytes are queued for every connected viewer.
 *
 * Protocol (TCP), version 3:
 *   viewer -> "KCAST3 <A hex> <device name>\n"
 *   server -> "SRP <salt hex> <B hex>\n"   (or "ERR closed|full|locked\n")
 *   viewer -> "M1 <proof hex>\n"
 *   server -> "M2 <proof hex>\n"           (or "ERR pin\n")
 *   server -> "OK\n" after the broadcaster approves (or "ERR denied\n")
 *   then packets: type(1) sealedLength(4) ptsUs(8) sealed(AES-256-GCM)
 *   types: 0 = SPS/PPS config, 1 = key frame, 2 = delta frame,
 *          3 = new size (rotation), 9 = first packet: picture size and UDP token
 *
 * Video then normally travels over UDP (see UdpVideo) on the same port number,
 * because TCP stalls on a weak Wi-Fi link. The viewer proves it owns the token
 * (sent encrypted in packet 9) with its first datagram. If no datagram arrives
 * within a few seconds, video keeps flowing over TCP as before.
 */
private const val MAX_QUEUE_PACKETS = 30
private const val MAX_FRAME_AGE_MS = 600L
private const val STUCK_WRITE_MS = 10_000L
private const val SEND_BUFFER_BYTES = 64 * 1024
private const val UDP_HELLO_WAIT_MS = 3000L
private const val UDP_SILENCE_MS = 15_000L
private val UDP_KEEPALIVE = byteArrayOf(0x4B, 0)

class StreamServer(
    private val port: Int,
    width: Int,
    height: Int,
    initialPin: String?,
    private val maxViewers: Int,
    requireApprovalInitial: Boolean,
    private val onViewersChanged: () -> Unit,
    private val onNeedKeyFrame: () -> Unit,
    private val onRequest: (id: Int, name: String, address: String) -> Unit,
    private val onRequestEnd: (id: Int) -> Unit
) {
    private class Credentials(val salt: ByteArray, val verifier: BigInteger)

    @Volatile
    private var credentials: Credentials = makeCredentials(initialPin)

    private val failures = AtomicInteger(0)

    @Volatile
    private var lockedUntil = 0L

    /** Can be switched while broadcasting. */
    @Volatile
    var requireApproval: Boolean = requireApprovalInitial

    @Volatile
    private var width: Int = width

    @Volatile
    private var height: Int = height

    @Volatile
    var boundPort: Int = 0

    @Volatile
    var paused: Boolean = false

    /** When false, new devices are refused (spec: prevent / reopen admission). */
    @Volatile
    var admissionOpen: Boolean = true

    private var serverSocket: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Client>()
    private val admitLock = Any()
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val nextId = AtomicInteger(0)

    @Volatile
    private var config: ByteArray? = null

    @Volatile
    private var closed = false
    private val sentBytes = AtomicLong(0)

    private class Packet(val type: Int, val pts: Long, val data: ByteArray) {
        val bornMs: Long = System.currentTimeMillis()
    }

    /** Frames dropped because a viewer could not keep up (read by the bitrate controller). */
    private val drops = AtomicInteger(0)

    /** Number of congestion drops since the last call. */
    fun takeDrops(): Int = drops.getAndSet(0)

    /** Datagrams sent again on request since the last call (a sign of packet loss). */
    private val retransmits = AtomicInteger(0)

    fun takeRetransmits(): Int = retransmits.getAndSet(0)

    @Volatile
    private var udpSocket: DatagramSocket? = null

    /** Largest number of frames waiting for one viewer right now. */
    fun maxQueueDepth(): Int = clients.maxOfOrNull { it.depth() } ?: 0

    private class Pending {
        val latch = CountDownLatch(1)

        @Volatile
        var approved = false
    }

    private fun makeCredentials(pin: String?): Credentials {
        val salt = Srp.newSalt()
        return Credentials(salt, Srp.verifier(salt, pin ?: ""))
    }

    /** Changes the PIN for devices that join from now on. Connected viewers keep watching. */
    fun setPin(pin: String?) {
        credentials = makeCredentials(pin)
        failures.set(0)
    }

    private fun registerFailure() {
        val n = failures.incrementAndGet()
        KLog.add("server", "wrong PIN attempt ($n of 5)")
        if (n >= 5) {
            KLog.add("server", "too many wrong PINs: joining is locked for 5 minutes")
            // Too many wrong PINs: stop all joins for five minutes.
            lockedUntil = System.currentTimeMillis() + 5 * 60 * 1000L
            failures.set(0)
        }
    }

    fun start() {
        var ss = ServerSocket()
        ss.reuseAddress = true
        try {
            ss.bind(InetSocketAddress(port))
        } catch (e: IOException) {
            try {
                ss.close()
            } catch (x: IOException) {
                // Ignore.
            }
            ss = ServerSocket(0)
        }
        serverSocket = ss
        boundPort = ss.localPort
        val listening = ss
        try {
            val us = DatagramSocket(null)
            us.reuseAddress = true
            us.bind(InetSocketAddress(boundPort))
            try {
                us.sendBufferSize = 512 * 1024
            } catch (e: Exception) {
                // Keep the default.
            }
            udpSocket = us
            Thread({ udpLoop(us) }, "kcast-udp").start()
        } catch (e: Exception) {
            udpSocket = null // Viewers will use TCP only.
        }
        Thread({ acceptLoop(listening) }, "kcast-accept").start()
        Thread({ watchdogLoop() }, "kcast-watchdog").start()
    }

    /** Answers the viewers' small datagrams: hello/feedback and requests to resend pieces. */
    private fun udpLoop(us: DatagramSocket) {
        val buf = ByteArray(1500)
        val packet = DatagramPacket(buf, buf.size)
        while (!closed) {
            try {
                packet.length = buf.size
                us.receive(packet)
                val from = InetSocketAddress(packet.address, packet.port)
                handleDatagram(packet.data, packet.length, from)
            } catch (e: IOException) {
                if (closed || us.isClosed) break
            } catch (e: Exception) {
                // Ignore a malformed datagram.
            }
        }
    }

    private fun handleDatagram(d: ByteArray, len: Int, from: InetSocketAddress) {
        if (len < 1 + UdpVideo.TOKEN_BYTES + 1) return
        val kind = d[0].toInt() and 0xFF
        if (kind != UdpVideo.FEEDBACK && kind != UdpVideo.NACK) return
        val token = d.copyOfRange(1, 1 + UdpVideo.TOKEN_BYTES)
        val client = clients.firstOrNull { it.matches(token) } ?: return
        client.heardFrom(from)
        val bb = ByteBuffer.wrap(d, 1 + UdpVideo.TOKEN_BYTES, len - 1 - UdpVideo.TOKEN_BYTES)
        if (kind == UdpVideo.FEEDBACK) {
            if (bb.remaining() < 3) return
            val flags = bb.get().toInt()
            val lostFrames = bb.short.toInt() and 0xFFFF
            if (lostFrames > 0) drops.addAndGet(lostFrames)
            if ((flags and 1) != 0) client.requestKeyFrame()
        } else {
            val n = bb.get().toInt() and 0xFF
            if (bb.remaining() < n * 6) return
            var budget = 200
            for (i in 0 until n) {
                val frameId = bb.int
                val frag = bb.short.toInt() and 0xFFFF
                for (dg in client.resend(frameId, frag)) {
                    if (budget-- <= 0) return
                    client.sendDatagram(dg)
                    retransmits.incrementAndGet()
                }
            }
        }
    }

    /** Disconnects a viewer whose socket has been stuck writing for too long (dead Wi-Fi link). */
    private fun watchdogLoop() {
        while (!closed) {
            try {
                Thread.sleep(2000)
            } catch (e: InterruptedException) {
                return
            }
            val now = System.currentTimeMillis()
            for (c in clients) {
                val started = c.writeStartedMs
                if (started != 0L && now - started > STUCK_WRITE_MS) c.close()
            }
        }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!closed) {
            try {
                val socket = ss.accept()
                Thread({ handle(socket) }, "kcast-handshake").start()
            } catch (e: IOException) {
                if (closed) break
            }
        }
    }

    private fun refuse(socket: Socket, reason: String) {
        KLog.add("server", "refused ${socket.inetAddress?.hostAddress}: $reason")
        try {
            socket.getOutputStream().write("ERR $reason\n".toByteArray())
            socket.getOutputStream().flush()
        } catch (e: IOException) {
            // Viewer already gone.
        }
        try {
            socket.close()
        } catch (e: IOException) {
            // Ignore.
        }
    }

    private fun cleanName(raw: String): String {
        val cleaned = raw.filter { !it.isISOControl() }.trim().take(40)
        return if (cleaned.isEmpty()) "Unknown device" else cleaned
    }

    private fun handle(socket: Socket) {
        var requestId = -1
        try {
            socket.tcpNoDelay = true
            // A small send buffer makes a slow link show up here (where old frames
            // can be dropped) instead of hiding seconds of stale video in the kernel.
            try {
                socket.sendBufferSize = SEND_BUFFER_BYTES
            } catch (e: Exception) {
                // Keep the default.
            }
            socket.soTimeout = 5000
            val ins = socket.getInputStream()
            val line = readLine(ins, 1024)
            if (!line.startsWith("KCAST3 ")) {
                socket.close()
                return
            }
            val rest = line.removePrefix("KCAST3 ")
            val space = rest.indexOf(' ')
            val aHex = if (space < 0) rest else rest.substring(0, space)
            val name = cleanName(if (space < 0) "" else rest.substring(space + 1))

            if (System.currentTimeMillis() < lockedUntil) {
                refuse(socket, "locked")
                return
            }
            if (!admissionOpen) {
                refuse(socket, "closed")
                return
            }
            if (clients.size >= maxViewers) {
                refuse(socket, "full")
                return
            }

            // Prove both sides know the PIN without sending it, and agree on a key.
            val creds = credentials
            val srp = Srp.Server(creds.salt, creds.verifier)
            val viewerA = try {
                BigInteger(1, Srp.unhex(aHex))
            } catch (e: IllegalArgumentException) {
                socket.close()
                return
            }
            if (!srp.setA(viewerA)) {
                socket.close()
                return
            }
            val rawOut = socket.getOutputStream()
            rawOut.write(
                "SRP ${Srp.hex(creds.salt)} ${Srp.hex(Srp.pad(srp.publicB()))}\n".toByteArray()
            )
            rawOut.flush()
            val proofLine = readLine(ins, 256)
            if (!proofLine.startsWith("M1 ")) {
                socket.close()
                return
            }
            val serverProof = try {
                srp.verify(Srp.unhex(proofLine.substring(3)))
            } catch (e: IllegalArgumentException) {
                null
            }
            if (serverProof == null) {
                registerFailure()
                Thread.sleep(1000) // Slows down PIN guessing.
                refuse(socket, "pin")
                return
            }
            failures.set(0)
            rawOut.write("M2 ${Srp.hex(serverProof)}\n".toByteArray())
            rawOut.flush()
            val sessionKey = srp.key() ?: run {
                socket.close()
                return
            }

            val address = socket.inetAddress?.hostAddress ?: "unknown"
            val id = nextId.incrementAndGet()
            KLog.add("server", "PIN check passed for '$name' ($address)")

            if (requireApproval) {
                val request = Pending()
                pending[id] = request
                requestId = id
                onRequest(id, name, address)
                val answered = request.latch.await(30, TimeUnit.SECONDS)
                pending.remove(id)
                requestId = -1
                onRequestEnd(id)
                if (!answered || !request.approved || closed) {
                    refuse(socket, "denied")
                    return
                }
            }

            val client = Client(id, name, address, socket, SessionCipher(sessionKey, "kcast s2c v1"))
            var accepted = false
            synchronized(admitLock) {
                if (clients.size < maxViewers && admissionOpen && !closed) {
                    clients.add(client)
                    accepted = true
                }
            }
            if (!accepted) {
                refuse(socket, "full")
                return
            }
            KLog.add("server", "'$name' admitted (${clients.size} watching)")
            val out = socket.getOutputStream()
            out.write("OK\n".toByteArray())
            out.flush()
            socket.soTimeout = 0
            onViewersChanged()
            client.start(config)
        } catch (e: Exception) {
            if (requestId >= 0) {
                pending.remove(requestId)
                onRequestEnd(requestId)
            }
            try {
                socket.close()
            } catch (x: IOException) {
                // Ignore.
            }
        }
    }

    /** Broadcaster's answer to a join request. */
    fun decide(id: Int, approve: Boolean) {
        val request = pending[id] ?: return
        request.approved = approve
        request.latch.countDown()
    }

    fun removeViewer(id: Int) {
        val client = clients.firstOrNull { it.id == id } ?: return
        client.close()
        removeClient(client)
    }

    fun viewerList(): List<Map<String, Any>> {
        return clients.map {
            mapOf<String, Any>("id" to it.id, "name" to it.name, "address" to it.address)
        }
    }

    /** Broadcaster rotated: tell every viewer the new size and wait for a fresh key frame. */
    fun onResize(w: Int, h: Int) {
        width = w
        height = h
        config = null
        for (c in clients) c.resize(w, h)
    }

    fun onConfig(data: ByteArray) {
        config = data
        for (c in clients) c.offerConfig(data)
    }

    fun onFrame(data: ByteArray, key: Boolean, ptsUs: Long) {
        if (paused || clients.isEmpty()) return
        val packet = Packet(if (key) 1 else 2, ptsUs, data)
        for (c in clients) c.offerFrame(packet)
    }

    fun viewerCount(): Int = clients.size

    fun takeSentBytes(): Long = sentBytes.getAndSet(0)

    fun stop() {
        closed = true
        try {
            serverSocket?.close()
        } catch (e: IOException) {
            // Ignore.
        }
        serverSocket = null
        try {
            udpSocket?.close()
        } catch (e: Exception) {
            // Ignore.
        }
        udpSocket = null
        // Release anyone still waiting for approval.
        for (p in pending.values) p.latch.countDown()
        for (c in clients) c.close()
        clients.clear()
    }

    private fun removeClient(client: Client) {
        if (clients.remove(client) && !closed) {
            KLog.add("server", "'${client.name}' left (${clients.size} watching)")
            onViewersChanged()
        }
    }

    private inner class Client(
        val id: Int,
        val name: String,
        val address: String,
        private val socket: Socket,
        private val cipher: SessionCipher
    ) {
        private val queue = LinkedBlockingQueue<Packet>(MAX_QUEUE_PACKETS)

        @Volatile
        var writeStartedMs = 0L

        fun depth(): Int = queue.size

        /** Secret the viewer repeats in its datagrams. It travels encrypted inside packet 9. */
        val token: ByteArray = ByteArray(UdpVideo.TOKEN_BYTES).also { SecureRandom().nextBytes(it) }

        @Volatile
        var udpAddr: InetSocketAddress? = null

        @Volatile
        private var lastHeardMs = System.currentTimeMillis()

        @Volatile
        private var useUdp = false
        private var lastKeyRequestMs = 0L
        private val sender = UdpVideo.Sender(cipher, 1024)

        fun matches(other: ByteArray): Boolean = MessageDigest.isEqual(token, other)

        fun heardFrom(from: InetSocketAddress) {
            udpAddr = from
            lastHeardMs = System.currentTimeMillis()
        }

        /** The viewer lost part of the picture and needs a fresh key frame. */
        fun requestKeyFrame() {
            val now = System.currentTimeMillis()
            if (now - lastKeyRequestMs < 400) return
            lastKeyRequestMs = now
            needsKey = true
            onNeedKeyFrame()
        }

        fun resend(frameId: Int, frag: Int): List<ByteArray> = sender.lookup(frameId, frag)

        fun sendDatagram(dg: ByteArray) {
            val addr = udpAddr ?: return
            try {
                udpSocket?.send(DatagramPacket(dg, dg.size, addr))
            } catch (e: IOException) {
                // Network briefly unavailable: the viewer will ask again.
            }
        }

        @Volatile
        private var needsKey = true

        @Volatile
        private var dead = false
        private val out: OutputStream = BufferedOutputStream(socket.getOutputStream(), 65536)

        fun start(cfg: ByteArray?) {
            if (cfg != null) queue.offer(Packet(0, 0L, cfg))
            Thread({ writeLoop() }, "kcast-writer").start()
            onNeedKeyFrame()
        }

        fun resize(w: Int, h: Int) {
            if (dead) return
            queue.clear()
            needsKey = true
            queue.offer(Packet(3, 0L, "$w $h".toByteArray()))
        }

        fun offerConfig(cfg: ByteArray) {
            if (!dead) queue.offer(Packet(0, 0L, cfg))
        }

        fun offerFrame(p: Packet) {
            if (dead) return
            if (needsKey && p.type != 1) return
            if (queue.remainingCapacity() == 0) {
                // Viewer is too slow: drop everything and resume at the next key frame.
                drops.incrementAndGet()
                needsKey = true
                queue.clear()
                config?.let { queue.offer(Packet(0, 0L, it)) }
                needsKey = true
                onNeedKeyFrame()
                return
            }
            if (p.type == 1) needsKey = false
            queue.offer(p)
        }

        private fun writeLoop() {
            try {
                val udpOn = udpSocket != null
                // The first encrypted packet tells the viewer the picture size
                // (and the secret it needs to reach us over UDP).
                val hello = if (udpOn) "$width $height ${Srp.hex(token)}" else "$width $height"
                send(Packet(9, 0L, hello.toByteArray()))
                if (udpOn) {
                    // Wait for the viewer's first datagram; it also shows where to send.
                    val deadline = System.currentTimeMillis() + UDP_HELLO_WAIT_MS
                    while (!dead && udpAddr == null && System.currentTimeMillis() < deadline) {
                        Thread.sleep(20)
                    }
                    useUdp = udpAddr != null
                    KLog.add("server", "'$name' video path: ${if (useUdp) "UDP" else "TCP (no UDP reply in 3 s)"}")
                    lastHeardMs = System.currentTimeMillis()
                    // Start clean: everything queued while waiting is old now.
                    needsKey = true
                    queue.clear()
                    config?.let { queue.offer(Packet(0, 0L, it)) }
                    onNeedKeyFrame()
                    if (useUdp) watchTcpClose()
                }
                while (!dead) {
                    if (useUdp && System.currentTimeMillis() - lastHeardMs > UDP_SILENCE_MS) break
                    val p = queue.poll(500, TimeUnit.MILLISECONDS)
                    if (p == null) {
                        if (useUdp) sendDatagram(UDP_KEEPALIVE)
                        continue
                    }
                    if ((p.type == 1 || p.type == 2) &&
                        System.currentTimeMillis() - p.bornMs > MAX_FRAME_AGE_MS
                    ) {
                        // Too old to be worth showing: skip ahead to a fresh key frame
                        // instead of letting the delay grow.
                        drops.incrementAndGet()
                        needsKey = true
                        queue.clear()
                        config?.let { queue.offer(Packet(0, 0L, it)) }
                        onNeedKeyFrame()
                        continue
                    }
                    if (useUdp) {
                        // Config and size changes ride inside key frames in UDP mode.
                        if (p.type == 1 || p.type == 2) sendFrameUdp(p)
                    } else {
                        send(p)
                    }
                }
            } catch (e: Exception) {
                // Viewer disconnected.
            }
            close()
            removeClient(this)
        }

        /** In UDP mode nothing is written to TCP, so watch it to notice a viewer that left. */
        private fun watchTcpClose() {
            Thread({
                try {
                    val ins = socket.getInputStream()
                    while (ins.read() >= 0) {
                        // Viewers send nothing here; just wait for the end.
                    }
                } catch (e: Exception) {
                    // Closed.
                }
                close()
            }, "kcast-tcp-watch").start()
        }

        /** Key frame unit: picture size, SPS/PPS and the frame, so the viewer can start from it alone. */
        private fun sendFrameUdp(p: Packet) {
            val plain: ByteArray = if (p.type == 1) {
                val cfg = config ?: ByteArray(0)
                val bb = ByteBuffer.allocate(8 + cfg.size + p.data.size)
                bb.putShort(width.toShort())
                bb.putShort(height.toShort())
                bb.putInt(cfg.size)
                bb.put(cfg)
                bb.put(p.data)
                bb.array()
            } else {
                p.data
            }
            val kind = if (p.type == 1) UdpVideo.KIND_KEY else UdpVideo.KIND_DELTA
            var bytes = 0L
            var n = 0
            for (dg in sender.pack(kind, p.pts, plain)) {
                sendDatagram(dg)
                bytes += dg.size
                // Do not push a whole key frame into the Wi-Fi driver at once.
                if (++n % 3 == 0) Thread.sleep(1)
            }
            sentBytes.addAndGet(bytes)
        }

        /** Encrypts and writes one packet. Runs only on this client's writer thread. */
        private fun send(p: Packet) {
            val sealed = cipher.seal(p.type, p.pts, p.data)
            val header = ByteBuffer.allocate(13)
            header.put(p.type.toByte())
            header.putInt(sealed.size)
            header.putLong(p.pts)
            writeStartedMs = System.currentTimeMillis()
            out.write(header.array())
            out.write(sealed)
            out.flush()
            writeStartedMs = 0L
            sentBytes.addAndGet((13 + sealed.size).toLong())
        }

        fun close() {
            dead = true
            try {
                socket.close()
            } catch (e: IOException) {
                // Ignore.
            }
        }
    }
}
