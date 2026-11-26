package de.atvremote.protocol

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Something the Apple TV can fetch over HTTP from the phone. */
interface MediaSource {
    val mimeType: String
    /** Total length in bytes or -1 if unknown. */
    val length: Long
    fun open(offset: Long): InputStream
}

class BytesSource(override val mimeType: String, private val provider: () -> ByteArray?) : MediaSource {
    override val length: Long get() = provider()?.size?.toLong() ?: -1
    override fun open(offset: Long): InputStream {
        val d = provider() ?: throw IOException("nicht verfügbar")
        return d.inputStream().also { it.skip(offset) }
    }
    fun bytes() = provider()
}

/**
 * Tiny HTTP/1.1 server with Range support (needed by the Apple TV media player).
 */
class MediaServer(private val log: (String) -> Unit = {}) {
    private var server: ServerSocket? = null
    private val routes = ConcurrentHashMap<String, MediaSource>()
    private val dynamic = ConcurrentHashMap<String, (String) -> MediaSource?>()

    val port: Int get() = server?.localPort ?: 0

    fun start() {
        if (server != null) return
        val s = ServerSocket(0, 50, InetAddress.getByName("0.0.0.0"))
        server = s
        thread(name = "media-server", isDaemon = true) {
            while (!s.isClosed) {
                val c = try { s.accept() } catch (_: Exception) { break }
                thread(name = "media-conn", isDaemon = true) { handle(c) }
            }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        server = null
        routes.clear()
        dynamic.clear()
    }

    fun put(path: String, source: MediaSource) { routes[path] = source }

    /** Registers a handler for every path that starts with [prefix]. */
    fun putPrefix(prefix: String, handler: (String) -> MediaSource?) { dynamic[prefix] = handler }

    fun remove(path: String) { routes.remove(path) }

    private fun find(path: String): MediaSource? =
        routes[path] ?: dynamic.entries.firstOrNull { path.startsWith(it.key) }?.value?.invoke(path)

    private fun handle(sock: Socket) {
        sock.use { c ->
            c.soTimeout = 30_000
            val input = BufferedInputStream(c.getInputStream())
            val out = c.getOutputStream()
            try {
                while (true) {
                    val requestLine = readLine(input) ?: return
                    if (requestLine.isBlank()) continue
                    val headers = HashMap<String, String>()
                    while (true) {
                        val l = readLine(input) ?: return
                        if (l.isEmpty()) break
                        val i = l.indexOf(':')
                        if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                    }
                    val parts = requestLine.split(" ")
                    val method = parts.getOrNull(0) ?: return
                    val path = (parts.getOrNull(1) ?: "/").substringBefore('?')
                    log("HTTP $method $path ${headers["range"] ?: ""}")
                    serve(method, path, headers, out)
                    if (headers["connection"].equals("close", true)) return
                }
            } catch (_: SocketException) {
            } catch (_: IOException) {
            }
        }
    }

    private fun serve(method: String, path: String, headers: Map<String, String>, out: OutputStream) {
        val src = find(path)
        if (src == null) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray()); out.flush(); return
        }
        val total = src.length
        var start = 0L
        var end = if (total > 0) total - 1 else -1
        val range = headers["range"]
        var partial = false
        if (range != null && total > 0 && range.startsWith("bytes=")) {
            val spec = range.removePrefix("bytes=").substringBefore(',')
            val a = spec.substringBefore('-')
            val b = spec.substringAfter('-')
            if (a.isEmpty()) {
                start = maxOf(0, total - (b.toLongOrNull() ?: 0))
            } else {
                start = a.toLongOrNull() ?: 0
                if (b.isNotEmpty()) end = minOf(total - 1, b.toLongOrNull() ?: end)
            }
            if (start >= total) {
                out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$total\r\nContent-Length: 0\r\n\r\n".toByteArray())
                out.flush(); return
            }
            partial = true
        }
        val sb = StringBuilder()
        sb.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
        sb.append("Content-Type: ${src.mimeType}\r\n")
        sb.append("Accept-Ranges: bytes\r\n")
        sb.append("Cache-Control: no-cache\r\n")
        if (partial) sb.append("Content-Range: bytes $start-$end/$total\r\n")
        val len = if (total > 0) end - start + 1 else -1
        if (len >= 0) sb.append("Content-Length: $len\r\n") else sb.append("Connection: close\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray())
        if (method == "HEAD") { out.flush(); return }
        src.open(start).use { ins ->
            val buf = ByteArray(64 * 1024)
            var remaining = len
            while (remaining != 0L) {
                val want = if (remaining < 0) buf.size else minOf(buf.size.toLong(), remaining).toInt()
                val r = ins.read(buf, 0, want)
                if (r < 0) break
                out.write(buf, 0, r)
                if (remaining > 0) remaining -= r
            }
        }
        out.flush()
        if (len < 0) throw IOException("close")
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
            if (sb.length > 8192) throw IOException("Zeile zu lang")
        }
    }
}
