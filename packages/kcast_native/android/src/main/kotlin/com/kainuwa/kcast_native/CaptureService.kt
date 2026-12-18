package com.kainuwa.kcast_native

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Surface
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service that owns the broadcast:
 * MediaProjection -> VirtualDisplay -> one H.264 encoder -> StreamServer -> viewers.
 */
class CaptureService : Service() {

    companion object {
        const val ACTION_START = "com.kainuwa.kcast_native.START"
        const val ACTION_STOP = "com.kainuwa.kcast_native.STOP"
        const val ACTION_DECIDE = "com.kainuwa.kcast_native.DECIDE"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_FPS = "fps"
        const val EXTRA_MAX_VIEWERS = "max_viewers"
        const val EXTRA_USE_PIN = "use_pin"
        private const val PIN_LIFETIME_MS = 10 * 60 * 1000L
        const val EXTRA_REQUIRE_APPROVAL = "require_approval"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_APPROVE = "approve"

        const val STREAM_PORT = 47800

        private const val CHANNEL_ID = "kcast_capture"
        private const val REQUEST_CHANNEL_ID = "kcast_requests"
        private const val NOTIFICATION_ID = 7001
        private const val REQUEST_NOTIFICATION_BASE = 8000

        @Volatile
        var running = false

        @Volatile
        var width = 0

        @Volatile
        var height = 0

        @Volatile
        var viewers = 0

        @Volatile
        var port = 0

        @Volatile
        var admissionOpen = true

        @Volatile
        var pin: String? = null

        @Volatile
        var qualityName = "720p"

        @Volatile
        var fpsValue = 30

        @Volatile
        var approvalRequired = true

        @Volatile
        var lastError: String? = null

        @Volatile
        var instance: CaptureService? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: VideoEncoder? = null
    private var inputSurface: Surface? = null
    private var server: StreamServer? = null
    private var announcer: ServiceAnnouncer? = null
    private var statsRunnable: Runnable? = null
    private val frames = AtomicInteger(0)
    private var curBitrate = 0

    /** Bitrate actually in use: goes down when the Wi-Fi link is weak, back up when it recovers. */
    private var adaptiveBitrate = 0
    private var cleanTicks = 0
    private var wifiLock: WifiManager.WifiLock? = null
    private var curFps = 30
    private var curLongSide = 1280
    private var rotationRunnable: Runnable? = null
    private var pinRunnable: Runnable? = null
    private var logTick = 0
    private var pinEnabled = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startCapture(intent)
            ACTION_STOP -> stopCapture()
            ACTION_DECIDE -> {
                decide(
                    intent.getIntExtra(EXTRA_REQUEST_ID, -1),
                    intent.getBooleanExtra(EXTRA_APPROVE, false)
                )
                if (!running) stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (running) {
            stopCapture()
        }
        super.onDestroy()
    }

    /** Pauses or resumes sending frames to viewers (capture keeps running). */
    fun setPaused(paused: Boolean) {
        server?.paused = paused
        if (!paused) encoder?.requestKeyFrame()
    }

    fun decide(id: Int, approve: Boolean) {
        server?.decide(id, approve)
        cancelRequestNotification(id)
    }

    fun removeViewer(id: Int) {
        server?.removeViewer(id)
    }

    fun setAdmissionOpen(open: Boolean) {
        admissionOpen = open
        server?.admissionOpen = open
    }

    fun viewerList(): List<Map<String, Any>> = server?.viewerList() ?: emptyList()

    private fun startCapture(intent: Intent) {
        if (running) return
        KLog.add("cast", "starting broadcast")

        // A foreground service must call startForeground quickly, so do it first.
        createChannels()
        try {
            val notification = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            fail("Could not start the broadcast service: ${e.message}")
            return
        }

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_DATA)
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            fail("Screen capture permission was not granted.")
            return
        }

        val quality = intent.getStringExtra(EXTRA_QUALITY) ?: "720p"
        val fps = intent.getIntExtra(EXTRA_FPS, 30)
        val maxViewers = intent.getIntExtra(EXTRA_MAX_VIEWERS, 10)
        val usePin = intent.getBooleanExtra(EXTRA_USE_PIN, true)
        val startPin: String? = if (usePin) newPin() else null
        pin = startPin
        val requireApproval = intent.getBooleanExtra(EXTRA_REQUIRE_APPROVAL, true)
        val longSide: Int
        val bitrate: Int
        when (quality) {
            "480p" -> {
                longSide = 854
                bitrate = 1_500_000
            }
            "1080p" -> {
                longSide = 1920
                bitrate = 6_000_000
            }
            else -> {
                longSide = 1280
                bitrate = 3_000_000
            }
        }

        curBitrate = bitrate
        adaptiveBitrate = bitrate
        cleanTicks = 0
        curFps = fps
        curLongSide = longSide
        qualityName = quality
        fpsValue = fps
        approvalRequired = requireApproval
        pinEnabled = usePin

        try {
            val manager =
                getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp = manager.getMediaProjection(resultCode, data)
            if (mp == null) {
                fail("Android did not return a capture session.")
                return
            }
            projection = mp

            // Android 14+ requires a callback before creating the virtual display.
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    stopCapture()
                }
            }
            projectionCallback = callback
            mp.registerCallback(callback, mainHandler)

            val size = captureSize(longSide)
            width = size.first
            height = size.second

            admissionOpen = true
            val srv = StreamServer(
                STREAM_PORT,
                width,
                height,
                startPin,
                maxViewers,
                requireApproval,
                {
                    viewers = server?.viewerCount() ?: 0
                    CaptureEvents.emit(mapOf("event" to "viewers", "viewers" to viewers))
                },
                { encoder?.requestKeyFrame() },
                { id, name, address ->
                    CaptureEvents.emit(
                        mapOf(
                            "event" to "viewer_request",
                            "id" to id,
                            "name" to name,
                            "address" to address
                        )
                    )
                    showRequestNotification(id, name)
                },
                { id ->
                    cancelRequestNotification(id)
                    CaptureEvents.emit(mapOf("event" to "viewer_request_end", "id" to id))
                }
            )
            srv.start()
            server = srv
            port = srv.boundPort

            val ann = ServiceAnnouncer(applicationContext)
            ann.register("K-Cast ${Build.MODEL}", port, usePin)
            announcer = ann

            acquireWifiLock()

            val enc = buildEncoder(width, height)
            encoder = enc
            val surface = enc.start()
            inputSurface = surface

            val dpi = resources.displayMetrics.densityDpi
            virtualDisplay = mp.createVirtualDisplay(
                "KCast",
                width,
                height,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                surface,
                null,
                null
            )

            running = true
            instance = this
            lastError = null
            viewers = 0
            frames.set(0)
            KLog.add(
                "cast",
                "broadcast started: ${width}x$height, $qualityName, ${curFps} fps, ${curBitrate / 1000} kbps, PIN ${if (usePin) "on" else "off"}, approval ${if (requireApproval) "on" else "off"}"
            )
            CaptureEvents.emit(
                mapOf(
                    "event" to "started",
                    "width" to width,
                    "height" to height,
                    "pin" to (startPin ?: "")
                )
            )

            val ticker = object : Runnable {
                override fun run() {
                    if (!running) return
                    val fps2 = frames.getAndSet(0)
                    val kbps = ((server?.takeSentBytes() ?: 0L) * 8L / 1000L).toInt()
                    logTick++
                    if (logTick % 10 == 0) KLog.add("cast", "fps=$fps2 sent=${kbps} kbps viewers=$viewers")
                    CaptureEvents.emit(
                        mapOf(
                            "event" to "stats",
                            "fps" to fps2,
                            "width" to width,
                            "height" to height,
                            "kbps" to kbps,
                            "viewers" to viewers
                        )
                    )
                    adaptBitrate()
                    mainHandler.postDelayed(this, 1000)
                }
            }
            statsRunnable = ticker
            mainHandler.postDelayed(ticker, 1000)

            val rotation = object : Runnable {
                override fun run() {
                    if (!running) return
                    checkRotation()
                    mainHandler.postDelayed(this, 500)
                }
            }
            rotationRunnable = rotation
            mainHandler.postDelayed(rotation, 500)

            if (usePin) {
                // Pairing PINs expire: a fresh one every ten minutes.
                val renew = object : Runnable {
                    override fun run() {
                        if (!running) return
                        val fresh = newPin()
                        pin = fresh
                        server?.setPin(fresh)
                        CaptureEvents.emit(mapOf("event" to "pin", "pin" to fresh))
                        mainHandler.postDelayed(this, PIN_LIFETIME_MS)
                    }
                }
                pinRunnable = renew
                mainHandler.postDelayed(renew, PIN_LIFETIME_MS)
            }
        } catch (e: Exception) {
            fail("Broadcast failed to start: ${e.message}")
        }
    }

    /**
     * Encoder whose output is only forwarded while it is the current encoder, so
     * late frames from an old encoder never reach viewers after a rotation.
     */
    private fun buildEncoder(w: Int, h: Int): VideoEncoder {
        val holder = arrayOfNulls<VideoEncoder>(1)
        val enc = VideoEncoder(w, h, adaptiveBitrate, curFps, object : VideoEncoder.Listener {
            override fun onConfig(data: ByteArray) {
                if (encoder === holder[0]) server?.onConfig(data)
            }

            override fun onFrame(data: ByteArray, keyFrame: Boolean, ptsUs: Long) {
                if (encoder !== holder[0]) return
                frames.incrementAndGet()
                server?.onFrame(data, keyFrame, ptsUs)
            }

            override fun onError(message: String) {
                if (encoder === holder[0]) mainHandler.post { fail(message) }
            }
        })
        holder[0] = enc
        return enc
    }

    /**
     * Runs once a second. If viewers fall behind (frames dropped or a growing queue)
     * the bitrate goes down quickly; when the link is clean again it climbs back slowly.
     */
    private fun adaptBitrate() {
        val srv = server ?: return
        val drops = srv.takeDrops()
        val depth = srv.maxQueueDepth()
        val retx = srv.takeRetransmits()
        val floor = maxOf(250_000, curBitrate / 8)
        var next = adaptiveBitrate
        if (drops > 0) {
            next = (adaptiveBitrate * 0.6).toInt()
            cleanTicks = 0
        } else if (depth >= 10 || retx >= 15) {
            next = (adaptiveBitrate * 0.85).toInt()
            cleanTicks = 0
        } else {
            cleanTicks++
            if (cleanTicks >= 6 && adaptiveBitrate < curBitrate) {
                next = (adaptiveBitrate * 1.1).toInt()
                cleanTicks = 3
            }
        }
        next = next.coerceIn(floor, curBitrate)
        if (next != adaptiveBitrate) {
            adaptiveBitrate = next
            encoder?.setBitrate(next)
        }
    }

    /** Keeps the Wi-Fi radio awake and in low-latency mode while broadcasting. */
    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wm.createWifiLock(mode, "kcast:broadcast")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (e: Exception) {
            wifiLock = null
        }
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            // Ignore.
        }
        wifiLock = null
    }

    /** When the broadcaster rotates the phone, resize the capture and tell every viewer. */
    private fun checkRotation() {
        val size = captureSize(curLongSide)
        if (size.first == width && size.second == height) return
        applyEncoder(size)
    }

    private fun qualityParams(q: String): Pair<Int, Int> = when (q) {
        "480p" -> Pair(854, 1_500_000)
        "1080p" -> Pair(1920, 6_000_000)
        else -> Pair(1280, 3_000_000)
    }

    /** Changes quality and frame rate while broadcasting. Viewers keep watching. */
    fun setQuality(q: String, newFps: Int) {
        if (!running) return
        val p = qualityParams(q)
        curLongSide = p.first
        curBitrate = p.second
        adaptiveBitrate = p.second
        cleanTicks = 0
        curFps = newFps.coerceIn(5, 60)
        qualityName = q
        fpsValue = curFps
        KLog.add("cast", "quality changed: $q, $curFps fps")
        applyEncoder(captureSize(curLongSide))
    }

    /** Switches the join approval on or off for devices that join from now on. */
    fun setRequireApproval(value: Boolean) {
        approvalRequired = value
        KLog.add("cast", "approve each viewer: ${if (value) "on" else "off"}")
        server?.requireApproval = value
    }

    /** Makes a fresh PIN right away. Returns it, or null when no PIN is used. */
    fun renewPin(): String? {
        if (!running || !pinEnabled) return null
        val fresh = newPin()
        pin = fresh
        server?.setPin(fresh)
        KLog.add("cast", "new PIN made on request")
        CaptureEvents.emit(mapOf("event" to "pin", "pin" to fresh))
        pinRunnable?.let {
            mainHandler.removeCallbacks(it)
            mainHandler.postDelayed(it, PIN_LIFETIME_MS)
        }
        return fresh
    }

    /** Replaces the encoder (new size, quality or frame rate) and tells every viewer. */
    private fun applyEncoder(size: Pair<Int, Int>) {
        val vd = virtualDisplay ?: return
        val oldEncoder = encoder
        val oldSurface = inputSurface
        try {
            width = size.first
            height = size.second
            // Viewers hear about the new size before any frame of the new encoder.
            server?.onResize(width, height)
            val enc = buildEncoder(width, height)
            encoder = enc
            val surface = enc.start()
            inputSurface = surface
            vd.resize(width, height, resources.displayMetrics.densityDpi)
            vd.setSurface(surface)
            try {
                oldEncoder?.stop()
            } catch (e: Exception) {
                // Ignore.
            }
            try {
                oldSurface?.release()
            } catch (e: Exception) {
                // Ignore.
            }
            KLog.add("cast", "picture size changed to ${width}x$height")
            CaptureEvents.emit(
                mapOf("event" to "resized", "width" to width, "height" to height)
            )
        } catch (e: Exception) {
            fail("Could not adjust the broadcast: ${e.message}")
        }
    }

    private fun newPin(): String {
        val n = java.security.SecureRandom().nextInt(900000) + 100000
        return n.toString()
    }

    /** Real display size scaled so the long side fits [maxLongSide]; both sides even. */
    private fun captureSize(maxLongSide: Int): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val longSide = maxOf(w, h)
        val scale = if (longSide > maxLongSide) maxLongSide.toFloat() / longSide else 1f
        val outW = (w * scale).toInt() and 1.inv()
        val outH = (h * scale).toInt() and 1.inv()
        return Pair(maxOf(outW, 2), maxOf(outH, 2))
    }

    private fun fail(message: String) {
        KLog.add("cast", "ERROR: $message")
        lastError = message
        CaptureEvents.emit(mapOf("event" to "error", "message" to message))
        stopCapture()
    }

    private fun stopCapture() {
        val wasRunning = running
        running = false
        instance = null

        statsRunnable?.let { mainHandler.removeCallbacks(it) }
        statsRunnable = null
        rotationRunnable?.let { mainHandler.removeCallbacks(it) }
        rotationRunnable = null
        pinRunnable?.let { mainHandler.removeCallbacks(it) }
        pinRunnable = null
        pin = null

        try {
            announcer?.unregister()
        } catch (e: Exception) {
            // Ignore.
        }
        announcer = null
        releaseWifiLock()

        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            // Already released.
        }
        virtualDisplay = null

        try {
            server?.stop()
        } catch (e: Exception) {
            // Ignore.
        }
        server = null

        try {
            encoder?.stop()
        } catch (e: Exception) {
            // Ignore.
        }
        encoder = null

        try {
            inputSurface?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        inputSurface = null

        val mp = projection
        val cb = projectionCallback
        projection = null
        projectionCallback = null
        if (mp != null) {
            try {
                if (cb != null) mp.unregisterCallback(cb)
                mp.stop()
            } catch (e: Exception) {
                // Already stopped.
            }
        }

        width = 0
        height = 0
        viewers = 0
        port = 0
        admissionOpen = true

        if (wasRunning) {
            KLog.add("cast", "broadcast stopped")
            CaptureEvents.emit(mapOf("event" to "stopped"))
        }

        if (Build.VERSION.SDK_INT >= 24) {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "K-Cast broadcast",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Shown while K-Cast is sharing your screen"
            manager.createNotificationChannel(channel)

            val requests = NotificationChannel(
                REQUEST_CHANNEL_ID,
                "K-Cast join requests",
                NotificationManager.IMPORTANCE_HIGH
            )
            requests.description = "Asks you to approve devices that want to watch"
            manager.createNotificationChannel(requests)
        }
    }

    private fun pendingFlags(): Int {
        return PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val flags = pendingFlags()

        val stopIntent = Intent(this, CaptureService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(this, 1, stopIntent, flags)

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val openPending = if (launchIntent != null) {
            PendingIntent.getActivity(this, 2, launchIntent, flags)
        } else {
            null
        }

        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("K-Cast is sharing your screen")
            .setContentText("Tap Stop to end the broadcast.")
            .setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
        if (openPending != null) {
            builder.setContentIntent(openPending)
        }
        return builder.build()
    }

    private fun decisionIntent(id: Int, approve: Boolean): PendingIntent {
        val intent = Intent(this, CaptureService::class.java)
        intent.action = ACTION_DECIDE
        intent.putExtra(EXTRA_REQUEST_ID, id)
        intent.putExtra(EXTRA_APPROVE, approve)
        val code = 100 + id * 2 + (if (approve) 1 else 0)
        return PendingIntent.getService(this, code, intent, pendingFlags())
    }

    /** Lets the broadcaster approve or reject while using another app. */
    @Suppress("DEPRECATION")
    private fun showRequestNotification(id: Int, name: String) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                Notification.Builder(this, REQUEST_CHANNEL_ID)
            } else {
                Notification.Builder(this)
            }
            builder
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("$name wants to watch your screen")
                .setContentText("Approve to let this device see your screen.")
                .setAutoCancel(true)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    "Reject",
                    decisionIntent(id, false)
                )
                .addAction(android.R.drawable.ic_media_play, "Approve", decisionIntent(id, true))
            if (Build.VERSION.SDK_INT < 26) {
                builder.setPriority(Notification.PRIORITY_HIGH)
            }
            manager.notify(REQUEST_NOTIFICATION_BASE + id, builder.build())
        } catch (e: Exception) {
            // Notifications not allowed: the in-app dialog still works.
        }
    }

    private fun cancelRequestNotification(id: Int) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(REQUEST_NOTIFICATION_BASE + id)
        } catch (e: Exception) {
            // Ignore.
        }
    }
}
