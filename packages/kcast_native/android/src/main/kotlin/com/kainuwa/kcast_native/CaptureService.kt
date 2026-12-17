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
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_FPS = "fps"
        const val EXTRA_MAX_VIEWERS = "max_viewers"
        const val EXTRA_PIN = "pin"

        const val STREAM_PORT = 47800

        private const val CHANNEL_ID = "kcast_capture"
        private const val NOTIFICATION_ID = 7001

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
    private var statsRunnable: Runnable? = null
    private val frames = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startCapture(intent)
            ACTION_STOP -> stopCapture()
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

    private fun startCapture(intent: Intent) {
        if (running) return

        // A foreground service must call startForeground quickly, so do it first.
        createChannel()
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
        val pin = intent.getStringExtra(EXTRA_PIN)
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

            val srv = StreamServer(
                STREAM_PORT,
                width,
                height,
                pin,
                maxViewers,
                { count ->
                    viewers = count
                    CaptureEvents.emit(mapOf("event" to "viewers", "viewers" to count))
                },
                { encoder?.requestKeyFrame() }
            )
            srv.start()
            server = srv
            port = srv.boundPort

            val enc = VideoEncoder(width, height, bitrate, fps, object : VideoEncoder.Listener {
                override fun onConfig(data: ByteArray) {
                    srv.onConfig(data)
                }

                override fun onFrame(data: ByteArray, keyFrame: Boolean, ptsUs: Long) {
                    frames.incrementAndGet()
                    srv.onFrame(data, keyFrame, ptsUs)
                }

                override fun onError(message: String) {
                    mainHandler.post { fail(message) }
                }
            })
            val surface = enc.start()
            encoder = enc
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
            CaptureEvents.emit(
                mapOf("event" to "started", "width" to width, "height" to height)
            )

            val ticker = object : Runnable {
                override fun run() {
                    if (!running) return
                    val fps2 = frames.getAndSet(0)
                    val kbps = ((server?.takeSentBytes() ?: 0L) * 8L / 1000L).toInt()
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
                    mainHandler.postDelayed(this, 1000)
                }
            }
            statsRunnable = ticker
            mainHandler.postDelayed(ticker, 1000)
        } catch (e: Exception) {
            fail("Broadcast failed to start: ${e.message}")
        }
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

        if (wasRunning) {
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

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "K-Cast broadcast",
                NotificationManager.IMPORTANCE_LOW
            )
            channel.description = "Shown while K-Cast is sharing your screen"
            manager.createNotificationChannel(channel)
        }
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)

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
}
