package com.kainuwa.kcast_native

import android.os.Handler
import android.os.Looper
import io.flutter.plugin.common.EventChannel

/** Delivers native capture events to Flutter on the main thread. */
object CaptureEvents {
    @Volatile
    var sink: EventChannel.EventSink? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    fun emit(event: Map<String, Any?>) {
        mainHandler.post { sink?.success(event) }
    }
}
