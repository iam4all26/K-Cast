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
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service that owns the MediaProjection session.
 *
 * Step 2: captures the screen into an ImageReader and counts frames, which
 * proves the capture pipeline works. The hardware encoder replaces the
 * ImageReader in the next step.
 */
class CaptureService : Service() {

    companion object {
        const val ACTION_START = "com.kainuwa.kcast_native.START"
        const val ACTION_STOP = "com.kainuwa.kcast_native.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        private const val CHANNEL_ID = "kcast_capture"
        private const val NOTIFICATION_ID = 7001
        private const val MAX_LONG_SIDE = 1280

        @Volatile
        var running = false

        @Volatile
        var width = 0

        @Volatile
        var height = 0

        @Volatile
        var lastError: String? = null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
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

            val size = captureSize()
            width = size.first
            height = size.second

            val thread = HandlerThread("kcast-capture")
            thread.start()
            bgThread = thread
            val handler = Handler(thread.looper)
            bgHandler = handler

            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader
            reader.setOnImageAvailableListener({ r ->
                val image = r.acquireLatestImage()
                if (image != null) {
                    image.close()
                    frames.incrementAndGet()
                }
            }, handler)

            val dpi = resources.displayMetrics.densityDpi
            virtualDisplay = mp.createVirtualDisplay(
                "KCast",
                width,
                height,
                dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null
            )

            running = true
            lastError = null
            frames.set(0)
            CaptureEvents.emit(
                mapOf("event" to "started", "width" to width, "height" to height)
            )

            val ticker = object : Runnable {
                override fun run() {
                    if (!running) return
                    val fps = frames.getAndSet(0)
                    CaptureEvents.emit(
                        mapOf(
                            "event" to "stats",
                            "fps" to fps,
                            "width" to width,
                            "height" to height
                        )
                    )
                    bgHandler?.postDelayed(this, 1000)
                }
            }
            statsRunnable = ticker
            handler.postDelayed(ticker, 1000)
        } catch (e: Exception) {
            fail("Screen capture failed: ${e.message}")
        }
    }

    /** Real display size, scaled so the long side is at most 1280 and both sides are even. */
    private fun captureSize(): Pair<Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val w = metrics.widthPixels
        val h = metrics.heightPixels
        val longSide = maxOf(w, h)
        val scale = if (longSide > MAX_LONG_SIDE) MAX_LONG_SIDE.toFloat() / longSide else 1f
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

        statsRunnable?.let { bgHandler?.removeCallbacks(it) }
        statsRunnable = null

        try {
            virtualDisplay?.release()
        } catch (e: Exception) {
            // Already released.
        }
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (e: Exception) {
            // Already closed.
        }
        imageReader = null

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

        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null

        width = 0
        height = 0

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
