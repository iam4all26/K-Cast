package com.kainuwa.kcast_native

import android.util.Log
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * Small in-memory diagnostic log that can be viewed and copied inside the app.
 * Never write PINs, keys or other secrets here.
 */
object KLog {
    private const val MAX_LINES = 1500
    private val lines = ArrayDeque<String>()
    private val format = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun add(tag: String, message: String) {
        val line = "${format.format(Date())} [$tag] $message"
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        try {
            Log.d("KCast/$tag", message)
        } catch (e: Exception) {
            // Not running on a device (tests).
        }
    }

    @Synchronized
    fun text(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
    }
}
