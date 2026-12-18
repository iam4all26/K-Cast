package com.kainuwa.kcast_native

import java.io.IOException
import java.io.InputStream

/** Reads one text line (up to [max] bytes) from a stream. */
internal fun readLine(input: InputStream, max: Int = 128): String {
    val sb = StringBuilder()
    while (sb.length < max) {
        val b = input.read()
        if (b < 0) throw IOException("Connection closed")
        if (b == '\n'.code) return sb.toString().trim()
        sb.append(b.toChar())
    }
    throw IOException("Line too long")
}
