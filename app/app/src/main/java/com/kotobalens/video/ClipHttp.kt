package com.kotobalens.video

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Plain HTTP to the clip on your own network (its video page on port 81, live video on 82), over a direct
 * socket so the rest of the app stays HTTPS-only. Works whether the clip is on your home Wi-Fi or on the
 * phone's own hotspot: the socket goes through whichever of the phone's networks the clip's address is on.
 */
object ClipHttp {
    class Response(val code: Int, val headers: Map<String, String>, val body: InputStream, private val socket: Socket) : AutoCloseable {
        fun header(name: String) = headers[name.lowercase()]
        /** The stated body length, -1 if none was given; null if the header is malformed. */
        val length: Long? get() = HttpLimits.parseContentLength(header("content-length"))
        override fun close() { runCatching { socket.close() } }
    }

    /** True if a VPN is on: it carries all traffic, so the phone can't reach the clip on your own network. */
    fun vpnOn(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return false
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrDefault(false)

    /** The phone network the clip's address belongs to (null: let Android route it, e.g. the phone's hotspot). */
    fun networkFor(ctx: Context, ip: String): Network? = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val target = InetAddress.getByName(ip) as? Inet4Address ?: return null
        @Suppress("DEPRECATION")
        cm.allNetworks.firstOrNull { n ->
            cm.getLinkProperties(n)?.linkAddresses?.any { la ->
                val a = la.address as? Inet4Address ?: return@any false
                samePrefix(a.address, target.address, la.prefixLength)
            } == true
        }
    }.getOrNull()

    private fun samePrefix(a: ByteArray, b: ByteArray, bits: Int): Boolean {
        var left = bits
        for (i in 0 until 4) {
            if (left <= 0) return true
            val mask = if (left >= 8) 0xFF else (0xFF shl (8 - left)) and 0xFF
            if ((a[i].toInt() and mask) != (b[i].toInt() and mask)) return false
            left -= 8
        }
        return true
    }

    /** Sends a request and reads the status line and headers. The caller reads the body and closes. */
    fun request(ctx: Context, ip: String, port: Int, method: String, path: String, extraHeaders: Map<String, String> = emptyMap(),
                connectMs: Int = 4000, readMs: Int = 15000, payload: ByteArray? = null,
                sent: ((Long, Long) -> Unit)? = null): Response {
        val so = Socket()
        try {
            networkFor(ctx, ip)?.bindSocket(so)
            so.connect(InetSocketAddress(ip, port), connectMs)
            so.soTimeout = readMs
            so.receiveBufferSize = 512 * 1024
            val sb = StringBuilder("$method $path HTTP/1.1\r\nHost: $ip:$port\r\nConnection: close\r\n")
            for ((k, v) in extraHeaders) sb.append(k).append(": ").append(v).append("\r\n")
            if (method == "POST") sb.append("Content-Length: ${payload?.size ?: 0}\r\n")
            sb.append("\r\n")
            so.getOutputStream().apply {
                write(sb.toString().toByteArray())
                if (payload != null) {                    // in pieces, so progress can be shown
                    var o = 0
                    while (o < payload.size) {
                        val n = minOf(16384, payload.size - o)
                        write(payload, o, n); o += n
                        sent?.invoke(o.toLong(), payload.size.toLong())
                    }
                }
                flush()
            }
            val inp = BufferedInputStream(so.getInputStream(), 256 * 1024)
            val status = readLine(inp) ?: throw java.io.IOException("No answer from the clip")
            val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            val headers = HashMap<String, String>()
            while (true) {
                val l = readLine(inp) ?: break
                if (l.isEmpty()) break
                val c = l.indexOf(':')
                if (c > 0) headers[l.substring(0, c).trim().lowercase()] = l.substring(c + 1).trim()
            }
            val body: InputStream = if (headers["transfer-encoding"]?.contains("chunked", true) == true) ChunkedInput(inp) else inp
            return Response(code, headers, body, so)
        } catch (e: Exception) {
            runCatching { so.close() }
            throw e
        }
    }

    /** A GET whose body is read in full, but never more than [max] bytes (HttpLimits). */
    fun get(ctx: Context, ip: String, port: Int, path: String, readMs: Int = 15000, max: Long = HttpLimits.MAX_LIST,
            connectMs: Int = 4000): Pair<Int, ByteArray> =
        request(ctx, ip, port, "GET", path, connectMs = connectMs, readMs = readMs).use { r ->
            val len = HttpLimits.parseContentLength(r.header("content-length")) ?: throw java.io.IOException("Bad Content-Length")
            r.code to HttpLimits.readBody(r.body, if (r.body is ChunkedInput) -1 else len, max)
        }

    /** One header or body line, without the line break. Null at the end of the stream. */
    fun readLine(inp: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = inp.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 8192) return sb.toString()
        }
    }

    /** Reads an HTTP "chunked" body as one plain stream. */
    private class ChunkedInput(private val inp: InputStream) : InputStream() {
        private var left = 0
        private var done = false
        private fun next(): Boolean {
            if (done) return false
            if (left > 0) return true
            var line = readLine(inp) ?: run { done = true; return false }
            if (line.isEmpty()) line = readLine(inp) ?: run { done = true; return false }
            val size = line.substringBefore(';').trim().toLongOrNull(16)
                ?: throw java.io.IOException("Bad chunk size from the clip")
            if (size < 0 || size > Int.MAX_VALUE) throw java.io.IOException("Bad chunk size from the clip")
            left = size.toInt()
            if (left == 0) { done = true; return false }
            return true
        }
        override fun read(): Int {
            if (!next()) return -1
            val c = inp.read()
            if (c >= 0) left--
            return c
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!next()) return -1
            val n = inp.read(b, off, minOf(len, left))
            if (n > 0) left -= n
            return n
        }
    }
}
