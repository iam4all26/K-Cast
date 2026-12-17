package com.kainuwa.kcast_native

import java.io.BufferedOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Phone-hosted fan-out. The encoder output is produced once and the same
 * bytes are queued for every connected viewer.
 *
 * Protocol (TCP):
 *   viewer -> "KCAST1 <pin>\n"
 *   server -> "OK <width> <height>\n"  or  "ERR pin\n" / "ERR full\n"
 *   then packets: type(1) length(4) ptsUs(8) payload
 *   type 0 = SPS/PPS config, 1 = key frame, 2 = delta frame
 */
class StreamServer(
    private val port: Int,
    private val width: Int,
    private val height: Int,
    private val pin: String?,
    private val maxViewers: Int,
    private val onViewerCount: (Int) -> Unit,
    private val onNeedKeyFrame: () -> Unit
) {
    @Volatile
    var boundPort: Int = 0

    @Volatile
    var paused: Boolean = false

    private var serverSocket: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Client>()
    private val admitLock = Any()

    @Volatile
    private var config: ByteArray? = null

    @Volatile
    private var closed = false
    private val sentBytes = AtomicLong(0)

    private class Packet(val type: Int, val pts: Long, val data: ByteArray)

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

    private fun handle(socket: Socket) {
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 5000
            val line = readLine(socket.getInputStream())
            val out = socket.getOutputStream()
            if (!line.startsWith("KCAST1")) {
                socket.close()
                return
            }
            val given = line.removePrefix("KCAST1").trim()
            if (pin != null && !MessageDigest.isEqual(pin.toByteArray(), given.toByteArray())) {
                Thread.sleep(1000) // Slows down PIN guessing.
                out.write("ERR pin\n".toByteArray())
                out.flush()
                socket.close()
                return
            }
            val client = Client(socket)
            var accepted = false
            synchronized(admitLock) {
                if (clients.size < maxViewers) {
                    clients.add(client)
                    accepted = true
                }
            }
            if (!accepted) {
                out.write("ERR full\n".toByteArray())
                out.flush()
                socket.close()
                return
            }
            out.write("OK $width $height\n".toByteArray())
            out.flush()
            socket.soTimeout = 0
            onViewerCount(clients.size)
            client.start(config)
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (x: IOException) {
                // Ignore.
            }
        }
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
        for (c in clients) c.close()
        clients.clear()
    }

    private fun removeClient(client: Client) {
        if (clients.remove(client) && !closed) {
            onViewerCount(clients.size)
        }
    }

    private inner class Client(private val socket: Socket) {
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
