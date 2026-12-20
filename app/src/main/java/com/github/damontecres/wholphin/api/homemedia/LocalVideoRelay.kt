package com.github.damontecres.wholphin.api.homemedia

import okhttp3.Call
import java.io.Closeable
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/** One random loopback path per viewing. The player cannot choose the upstream URL or headers. */
internal class LocalVideoRelay(private val open: (String, String?) -> Call) : Closeable {
    private val path = "/" + ByteArray(24).also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) } + "/video"
    private val server = ServerSocket(0, 6, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${server.localPort}$path"
    private val pool = Executors.newFixedThreadPool(7)
    private val slots = Semaphore(6)
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val calls = ConcurrentHashMap.newKeySet<Call>()

    init {
        pool.execute {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: java.io.IOException) { break }
                if (!slots.tryAcquire()) { s.close(); continue }
                sockets.add(s)
                try {
                    pool.execute {
                        try { s.use { if (!server.isClosed) serve(it) } }
                        catch (_: java.io.IOException) { /* player seek/disconnect */ }
                        finally { sockets.remove(s); slots.release() }
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) { s.close(); break }
            }
        }
    }

    private fun line(input: InputStream): String {
        val b = StringBuilder()
        while (b.length <= 2048) {
            val ch = input.read()
            if (ch == 13 && input.read() == 10) return b.toString()
            if (ch !in 32..126) throw java.io.IOException("Invalid header")
            b.append(ch.toChar())
        }
        throw java.io.IOException("Oversized header")
    }

    private fun serve(s: Socket) {
        s.soTimeout = 5000
        val input = s.getInputStream().buffered()
        val out = s.getOutputStream()
        fun fail(code: Int) = out.write("HTTP/1.1 $code Error\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
        val parts = line(input).split(' ')
        if (parts.size != 3 || parts[1] != path || parts[0] !in listOf("GET","HEAD") ||
            parts[2] !in listOf("HTTP/1.0","HTTP/1.1")) return fail(404)
        var range: String? = null
        var count = 0
        while (true) {
            val h = line(input)
            if (h.isEmpty()) break
            if (++count > 48 || ':' !in h) return fail(400)
            val value = h.substringAfter(':').trim()
            when (h.substringBefore(':').lowercase()) {
                "host" -> if (value != url.substringAfter("//").substringBefore('/')) return fail(400)
                "range" -> {
                    if (range != null || !Regex("bytes=([0-9]{1,19}-[0-9]{0,19}|-[0-9]{1,19})").matches(value)) return fail(416)
                    range = value
                }
                "transfer-encoding" -> return fail(400)
                "content-length" -> if (value != "0") return fail(400)
            }
        }
        val call = open(parts[0], range)
        calls.add(call)
        try {
            if (server.isClosed) return
            val response = try { call.execute() } catch (_: java.io.IOException) { return fail(502) }
            response.use { r ->
                if (r.code != 200 && r.code != 206) return fail(if (r.code == 416) 416 else 502)
                val head = buildString {
                    append(if (r.code == 206) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                    for (name in listOf("Content-Type","Content-Length","Content-Range","Accept-Ranges")) {
                        r.header(name)?.let { append("$name: $it\r\n") }
                    }
                    append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
                }
                out.write(head.toByteArray())
                if (parts[0] == "GET") r.body?.byteStream()?.copyTo(out, 65536)
            }
        } finally { calls.remove(call) }
    }

    override fun close() {
        server.close()
        calls.forEach { it.cancel() }
        sockets.forEach { runCatching { it.close() } }
        pool.shutdownNow()
    }
}
