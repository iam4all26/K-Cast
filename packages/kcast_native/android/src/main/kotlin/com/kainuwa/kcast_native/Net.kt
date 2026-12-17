package com.kainuwa.kcast_native

import java.io.IOException
import java.io.InputStream

/** Reads one text line (up to 128 bytes) from a stream. */
internal fun readLine(input: InputStream): String {
    val sb = StringBuilder()
    while (sb.length < 128) {
        val b = input.read()
        if (b < 0) throw IOException("Connection closed")
        if (b == '\n'.code) return sb.toString().trim()
        sb.append(b.toChar())
    }
    throw IOException("Line too long")
}
