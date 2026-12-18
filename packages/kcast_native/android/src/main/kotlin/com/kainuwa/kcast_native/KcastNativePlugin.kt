package com.kainuwa.kcast_native

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import io.flutter.view.TextureRegistry
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

/** Bridges Flutter to the native broadcast and viewer engines. */
class KcastNativePlugin :
    FlutterPlugin,
    MethodChannel.MethodCallHandler,
    ActivityAware,
    PluginRegistry.ActivityResultListener,
    PluginRegistry.RequestPermissionsResultListener {

    companion object {
        private const val CAPTURE_REQUEST = 7301
        private const val NOTIFICATION_REQUEST = 7302
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var methodChannel: MethodChannel? = null
    private var eventChannel: EventChannel? = null
    private var appContext: Context? = null
    private var textures: TextureRegistry? = null
    private var activityBinding: ActivityPluginBinding? = null
    private var pendingCapture: MethodChannel.Result? = null
    private var pendingNotification: MethodChannel.Result? = null
    private var pendingArgs: Map<*, *>? = null

    private var viewer: ViewerSession? = null
    private var browser: ServiceBrowser? = null
    private var textureEntry: TextureRegistry.SurfaceTextureEntry? = null
    private var viewerSurface: Surface? = null

    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        appContext = binding.applicationContext
        try {
            val pi = binding.applicationContext.packageManager.getPackageInfo(binding.applicationContext.packageName, 0)
            KLog.add("app", "K-Cast ${pi.versionName} (build ${buildNumber(pi)}) on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        } catch (e: Exception) {
            KLog.add("app", "started on ${Build.MODEL}")
        }
        textures = binding.textureRegistry
        methodChannel = MethodChannel(binding.binaryMessenger, "com.kainuwa.cast/capture").also {
            it.setMethodCallHandler(this)
        }
        eventChannel = EventChannel(binding.binaryMessenger, "com.kainuwa.cast/capture_events").also {
            it.setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink?) {
                    CaptureEvents.sink = events
                }

                override fun onCancel(arguments: Any?) {
                    CaptureEvents.sink = null
                }
            })
        }
    }

    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        disconnectViewer()
        browser?.stop()
        browser = null
        methodChannel?.setMethodCallHandler(null)
        eventChannel?.setStreamHandler(null)
        methodChannel = null
        eventChannel = null
        CaptureEvents.sink = null
        textures = null
        appContext = null
    }

    override fun onAttachedToActivity(binding: ActivityPluginBinding) {
        attach(binding)
    }

    override fun onDetachedFromActivityForConfigChanges() {
        detach()
    }

    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) {
        attach(binding)
    }

    override fun onDetachedFromActivity() {
        detach()
    }

    private fun attach(binding: ActivityPluginBinding) {
        activityBinding = binding
        binding.addActivityResultListener(this)
        binding.addRequestPermissionsResultListener(this)
    }

    private fun detach() {
        activityBinding?.removeActivityResultListener(this)
        activityBinding?.removeRequestPermissionsResultListener(this)
        activityBinding = null
    }

    override fun onMethodCall(call: MethodCall, result: MethodChannel.Result) {
        when (call.method) {
            "requestNotificationPermission" -> requestNotificationPermission(result)
            "startCapture" -> startCapture(call, result)
            "stopCapture" -> {
                val context = appContext
                if (context != null && CaptureService.running) {
                    val intent = Intent(context, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_STOP
                    }
                    context.startService(intent)
                }
                result.success(true)
            }
            "setPaused" -> {
                CaptureService.instance?.setPaused(call.argument<Boolean>("paused") == true)
                result.success(true)
            }
            "status" -> result.success(
                mapOf(
                    "capturing" to CaptureService.running,
                    "width" to CaptureService.width,
                    "height" to CaptureService.height,
                    "viewers" to CaptureService.viewers,
                    "port" to CaptureService.port,
                    "admissionOpen" to CaptureService.admissionOpen,
                    "pin" to (CaptureService.pin ?: ""),
                    "quality" to CaptureService.qualityName,
                    "fps" to CaptureService.fpsValue,
                    "requireApproval" to CaptureService.approvalRequired,
                    "error" to CaptureService.lastError
                )
            )
            "localAddresses" -> result.success(localAddresses())
            "setQuality" -> {
                val q = call.argument<String>("quality") ?: "720p"
                val f = call.argument<Int>("fps") ?: 30
                CaptureService.instance?.setQuality(q, f)
                result.success(true)
            }
            "setRequireApproval" -> {
                CaptureService.instance?.setRequireApproval(call.argument<Boolean>("value") ?: true)
                result.success(true)
            }
            "renewPin" -> result.success(CaptureService.instance?.renewPin())
            "appVersion" -> {
                val ctx = appContext
                if (ctx == null) {
                    result.success(null)
                } else {
                    try {
                        val info = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                        result.success(
                            mapOf(
                                "name" to (info.versionName ?: ""),
                                "code" to buildNumber(info)
                            )
                        )
                    } catch (e: Exception) {
                        result.success(null)
                    }
                }
            }
            "openUrl" -> {
                val url = call.argument<String>("url")
                val act = activityBinding?.activity
                if (url != null && url.startsWith("https://") && act != null) {
                    try {
                        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        result.success(true)
                    } catch (e: Exception) {
                        result.success(false)
                    }
                } else {
                    result.success(false)
                }
            }
            "getLog" -> result.success(KLog.text())
            "clearLog" -> {
                KLog.clear()
                result.success(true)
            }
            "log" -> {
                KLog.add(call.argument<String>("tag") ?: "app", call.argument<String>("message") ?: "")
                result.success(true)
            }
            "getPref" -> {
                val key = call.argument<String>("key")
                val prefs = appContext?.getSharedPreferences("kcast_prefs", Context.MODE_PRIVATE)
                result.success(if (key == null) null else prefs?.getString(key, null))
            }
            "setPref" -> {
                val key = call.argument<String>("key")
                val value = call.argument<String>("value")
                val prefs = appContext?.getSharedPreferences("kcast_prefs", Context.MODE_PRIVATE)
                if (key != null && value != null) prefs?.edit()?.putString(key, value)?.apply()
                result.success(true)
            }
            "keepScreenOn" -> {
                val window = activityBinding?.activity?.window
                if (window != null) {
                    if (call.argument<Boolean>("on") == true) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
                result.success(true)
            }
            "deviceName" -> result.success("${Build.MANUFACTURER} ${Build.MODEL}".trim())
            "startDiscovery" -> {
                startDiscovery()
                result.success(true)
            }
            "stopDiscovery" -> {
                browser?.stop()
                browser = null
                result.success(true)
            }
            "approveViewer" -> {
                CaptureService.instance?.decide(call.argument<Int>("id") ?: -1, true)
                result.success(true)
            }
            "rejectViewer" -> {
                CaptureService.instance?.decide(call.argument<Int>("id") ?: -1, false)
                result.success(true)
            }
            "removeViewer" -> {
                CaptureService.instance?.removeViewer(call.argument<Int>("id") ?: -1)
                result.success(true)
            }
            "setAdmission" -> {
                CaptureService.instance?.setAdmissionOpen(call.argument<Boolean>("open") != false)
                result.success(true)
            }
            "listViewers" -> result.success(
                CaptureService.instance?.viewerList() ?: emptyList<Map<String, Any>>()
            )
            "connectViewer" -> connectViewer(call, result)
            "disconnectViewer" -> {
                disconnectViewer()
                result.success(true)
            }
            else -> result.notImplemented()
        }
    }

    @Suppress("DEPRECATION")
    private fun buildNumber(info: android.content.pm.PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    }

    private fun startDiscovery() {
        val context = appContext ?: return
        browser?.stop()
        val b = ServiceBrowser(
            context,
            { name, host, port, pinRequired ->
                CaptureEvents.emit(
                    mapOf(
                        "event" to "discovered",
                        "name" to name,
                        "host" to host,
                        "port" to port,
                        "pinRequired" to pinRequired
                    )
                )
            },
            { name -> CaptureEvents.emit(mapOf("event" to "lost", "name" to name)) }
        )
        browser = b
        b.start()
    }

    private fun localAddresses(): List<String> {
        val found = ArrayList<String>()
        try {
            for (ni in Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name.lowercase()
                // Skip mobile-data interfaces.
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("v4-") || name.startsWith("tun")
                ) continue
                for (addr in Collections.list(ni.inetAddresses)) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress
                        if (host != null) found.add(host)
                    }
                }
            }
        } catch (e: Exception) {
            // Return what we have.
        }
        return found
    }

    private fun requestNotificationPermission(result: MethodChannel.Result) {
        val activity = activityBinding?.activity
        if (activity == null) {
            result.error("no_activity", "No active screen.", null)
            return
        }
        if (Build.VERSION.SDK_INT < 33 ||
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            result.success(true)
            return
        }
        pendingNotification?.success(false)
        pendingNotification = result
        activity.requestPermissions(
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            NOTIFICATION_REQUEST
        )
    }

    private fun startCapture(call: MethodCall, result: MethodChannel.Result) {
        val activity = activityBinding?.activity
        if (activity == null) {
            result.error("no_activity", "No active screen.", null)
            return
        }
        if (CaptureService.running) {
            result.success(true)
            return
        }
        CaptureService.lastError = null
        pendingArgs = call.arguments as? Map<*, *>
        val manager =
            activity.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        pendingCapture?.success(false)
        pendingCapture = result
        activity.startActivityForResult(manager.createScreenCaptureIntent(), CAPTURE_REQUEST)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != CAPTURE_REQUEST) return false
        val result = pendingCapture
        pendingCapture = null
        val args = pendingArgs
        pendingArgs = null
        val context = appContext
        if (resultCode == Activity.RESULT_OK && data != null && context != null) {
            val intent = Intent(context, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(CaptureService.EXTRA_DATA, data)
                putExtra(CaptureService.EXTRA_QUALITY, (args?.get("quality") as? String) ?: "720p")
                putExtra(CaptureService.EXTRA_FPS, (args?.get("fps") as? Number)?.toInt() ?: 30)
                putExtra(
                    CaptureService.EXTRA_REQUIRE_APPROVAL,
                    (args?.get("requireApproval") as? Boolean) ?: true
                )
                putExtra(
                    CaptureService.EXTRA_MAX_VIEWERS,
                    (args?.get("maxViewers") as? Number)?.toInt() ?: 10
                )
                putExtra(CaptureService.EXTRA_USE_PIN, (args?.get("usePin") as? Boolean) ?: true)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            result?.success(true)
        } else {
            result?.success(false)
        }
        return true
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ): Boolean {
        if (requestCode != NOTIFICATION_REQUEST) return false
        val result = pendingNotification
        pendingNotification = null
        result?.success(
            grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        )
        return true
    }

    // ---- Viewer side ----

    private fun connectViewer(call: MethodCall, result: MethodChannel.Result) {
        val host = call.argument<String>("host")
        val port = call.argument<Int>("port")
        val pin = call.argument<String>("pin") ?: ""
        val deviceName = call.argument<String>("name") ?: "Android device"
        val registry = textures
        if (host == null || port == null || registry == null) {
            result.success(mapOf("error" to "Missing connection details."))
            return
        }
        disconnectViewer()

        val prefs = appContext?.getSharedPreferences("kcast_prefs", Context.MODE_PRIVATE)
        val savedGood = prefs?.getString("dec_good", null)
        val savedBad = (prefs?.getString("dec_bad", null) ?: "").split(",").filter { it.isNotEmpty() }
        KLog.add("viewer", "connecting to $host:$port")
        val session = ViewerSession(host, port, pin, deviceName, { message ->
            mainHandler.post {
                viewer = null
                releaseTexture()
                CaptureEvents.emit(mapOf("event" to "viewer_closed", "message" to message))
            }
        }, { w, h ->
            mainHandler.post {
                try {
                    textureEntry?.surfaceTexture()?.setDefaultBufferSize(w, h)
                } catch (e: Exception) {
                    // Texture already released.
                }
                CaptureEvents.emit(
                    mapOf("event" to "viewer_size", "width" to w, "height" to h)
                )
            }
        }, { text, shown, lag ->
            mainHandler.post {
                CaptureEvents.emit(
                    mapOf(
                        "event" to "viewer_debug",
                        "message" to text,
                        "width" to shown,
                        "height" to lag
                    )
                )
            }
        }, savedGood, savedBad.toSet(), { decoder, worked ->
            // Remember which decoder works on this device, so joining is quick next time.
            val bad = (prefs?.getString("dec_bad", null) ?: "").split(",").filter { it.isNotEmpty() }.toMutableSet()
            if (worked) {
                bad.remove(decoder)
                prefs?.edit()?.putString("dec_good", decoder)?.apply()
            } else {
                bad.add(decoder)
            }
            prefs?.edit()?.putString("dec_bad", bad.joinToString(","))?.apply()
        })
        Thread({
            val error = session.connect()
            KLog.add("viewer", if (error == null) "joined: broadcast is ${session.width}x${session.height}" else "could not join: $error")
            mainHandler.post {
                if (error != null) {
                    result.success(mapOf("error" to error))
                } else {
                    try {
                        val entry = registry.createSurfaceTexture()
                        entry.surfaceTexture().setDefaultBufferSize(session.width, session.height)
                        val surface = Surface(entry.surfaceTexture())
                        textureEntry = entry
                        viewerSurface = surface
                        session.start(surface)
                        viewer = session
                        result.success(
                            mapOf(
                                "textureId" to entry.id(),
                                "width" to session.width,
                                "height" to session.height
                            )
                        )
                    } catch (e: Exception) {
                        session.close()
                        releaseTexture()
                        result.success(
                            mapOf("error" to "Could not start the video decoder: ${e.message}")
                        )
                    }
                }
            }
        }, "kcast-viewer-connect").start()
    }

    private fun disconnectViewer() {
        viewer?.close()
        viewer = null
        releaseTexture()
    }

    private fun releaseTexture() {
        try {
            viewerSurface?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        viewerSurface = null
        try {
            textureEntry?.release()
        } catch (e: Exception) {
            // Ignore.
        }
        textureEntry = null
    }
}
