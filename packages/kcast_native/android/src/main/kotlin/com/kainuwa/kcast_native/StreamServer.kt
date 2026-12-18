package com.kainuwa.kcast_native

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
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
 * Protocol (TCP):
 *   viewer -> "KCAST2 <pin or -> <device name>\n"
 *   server -> "OK <width> <height>\n"  or  "ERR pin|full|closed|denied\n"
 *   then packets: type(1) length(4) ptsUs(8) payload
 *   type 0 = SPS/PPS config, 1 = key frame, 2 = delta frame
 */
class StreamServer(
    private val port: Int,
    width: Int,
    height: Int,
    private val pin: String?,
    private val maxViewers: Int,
    private val requireApproval: Boolean,
    private val onViewersChanged: () -> Unit,
    private val onNeedKeyFrame: () -> Unit,
    private val onRequest: (id: Int, name: String, address: String) -> Unit,
    private val onRequestEnd: (id: Int) -> Unit
) {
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

    private class Packet(val type: Int, val pts: Long, val data: ByteArray)

    private class Pending {
        val latch = CountDownLatch(1)

        @Volatile
        var approved = false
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
        Thread({ acceptLoop(listening) }, "kcast-accept").start()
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
            socket.soTimeout = 5000
            val line = readLine(socket.getInputStream())
            if (!line.startsWith("KCAST2 ")) {
                socket.close()
                return
            }
            val rest = line.removePrefix("KCAST2 ")
            val space = rest.indexOf(' ')
            val givenPin = if (space < 0) rest else rest.substring(0, space)
            val name = cleanName(if (space < 0) "" else rest.substring(space + 1))

            val expected = pin
            if (expected != null &&
                !MessageDigest.isEqual(expected.toByteArray(), givenPin.toByteArray())
            ) {
                Thread.sleep(1000) // Slows down PIN guessing.
                refuse(socket, "pin")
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

            val address = socket.inetAddress?.hostAddress ?: "unknown"
            val id = nextId.incrementAndGet()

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

            val client = Client(id, name, address, socket)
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
            val out = socket.getOutputStream()
            out.write("OK $width $height\n".toByteArray())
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
        // Release anyone still waiting for approval.
        for (p in pending.values) p.latch.countDown()
        for (c in clients) c.close()
        clients.clear()
    }

    private fun removeClient(client: Client) {
        if (clients.remove(client) && !closed) {
            onViewersChanged()
        }
    }

    private inner class Client(
        val id: Int,
        val name: String,
        val address: String,
        private val socket: Socket
    ) {
        private val queue = LinkedBlockingQueue<Packet>(90)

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
                while (!dead) {
                    val p = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                    val header = ByteBuffer.allocate(13)
                    header.put(p.type.toByte())
                    header.putInt(p.data.size)
                    header.putLong(p.pts)
                    out.write(header.array())
                    out.write(p.data)
                    out.flush()
                    sentBytes.addAndGet((13 + p.data.size).toLong())
                }
            } catch (e: Exception) {
                // Viewer disconnected.
            }
            close()
            removeClient(this)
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
