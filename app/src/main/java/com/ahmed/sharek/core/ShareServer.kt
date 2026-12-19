package com.ahmed.sharek.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread

enum class HostMode { SEND, RECEIVE }

class Sink(val output: OutputStream, val commit: () -> Unit, val abort: () -> Unit)

interface ServerCallbacks {
    fun onDownloadProgress(file: OfferedFile, done: Long, peer: String)
    fun onDownloadDone(file: OfferedFile, peer: String, success: Boolean)
    fun onOffer(offer: IncomingOffer)
    fun onUploadProgress(fileName: String, done: Long, approxTotal: Long, peer: String)
    fun onUploadDone(fileName: String, size: Long, peer: String, success: Boolean)
    fun onText(sender: String, text: String)
    fun openSink(fileName: String, mime: String): Sink?
}

/**
 * Minimal embedded HTTP/1.1 server (no external deps), streaming both ways.
 * Every route requires the session token (?t=...). One request per connection.
 */
class ShareServer(
    @Volatile var deviceName: String,
    val mode: HostMode,
    val token: String,
    @Volatile var offeredFiles: List<OfferedFile> = emptyList(),
    @Volatile var outgoingText: String = "",
    private val callbacks: ServerCallbacks,
) {
    private var socket: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "sharek-conn").apply { isDaemon = true } }
    @Volatile var running = false
        private set
    var port: Int = -1
        private set

    private val offers = ConcurrentHashMap<String, IncomingOffer>()
    private var offerSeq = 0

    fun start(preferredPort: Int = 8765): Int {
        var lastError: Exception? = null
        for (p in preferredPort..preferredPort + 10) {
            try {
                socket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", p))
                }
                port = p
                break
            } catch (e: Exception) {
                lastError = e
            }
        }
        if (socket == null) {
            socket = ServerSocket(0)
            port = socket!!.localPort
        }
        running = true
        thread(name = "sharek-accept", isDaemon = true) {
            while (running) {
                try {
                    val client = socket!!.accept()
                    pool.execute { handle(client) }
                } catch (e: Exception) {
                    if (running) Thread.sleep(50)
                }
            }
        }
        return port
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        socket = null
        pool.shutdownNow()
    }

    fun resolveOffer(id: String, accept: Boolean) {
        offers[id]?.status = if (accept) OfferStatus.ACCEPTED else OfferStatus.REJECTED
    }

    // ------------------------------------------------------------------ HTTP

    private class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: InputStream,
        val peer: String,
    )

    private fun handle(client: Socket) {
        try {
            client.soTimeout = 120_000
            client.tcpNoDelay = true
            val input = BufferedInputStream(client.getInputStream(), 64 * 1024)
            val output = client.getOutputStream()
            val req = readRequest(input, client.inetAddress?.hostAddress ?: "?") ?: run {
                client.close(); return
            }
            route(req, output)
            output.flush()
        } catch (_: Exception) {
            // peer went away mid-transfer; progress callbacks already reflect it
        } finally {
            try { client.close() } catch (_: Exception) {}
        }
    }

    private fun readRequest(input: BufferedInputStream, peer: String): Request? {
        val head = ByteArrayOutputStream()
        var matched = 0
        val end = byteArrayOf(13, 10, 13, 10)
        while (head.size() < 64 * 1024) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            matched = if (b.toByte() == end[matched]) matched + 1 else if (b == 13) 1 else 0
            if (matched == 4) break
        }
        val lines = head.toString(Charsets.UTF_8.name()).split("\r\n")
        val first = lines.firstOrNull()?.split(" ") ?: return null
        if (first.size < 2) return null
        val method = first[0].uppercase()
        val target = first[1]
        val path = target.substringBefore('?')
        val query = parseQuery(target.substringAfter('?', ""))
        val headers = HashMap<String, String>()
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
        }
        return Request(method, path, query, headers, input, peer)
    }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.contains('=') }.associate {
            URLDecoder.decode(it.substringBefore('='), "UTF-8") to
                URLDecoder.decode(it.substringAfter('='), "UTF-8")
        }

    private fun route(req: Request, out: OutputStream) {
        if (!Tokens.matches(token, req.query["t"])) {
            respondText(out, 403, "Forbidden — wrong or expired session code.")
            return
        }
        when {
            req.method == "GET" && req.path == "/" ->
                respondBytes(out, 200, "text/html; charset=utf-8", WebPage.html.toByteArray(Charsets.UTF_8))
            req.method == "GET" && req.path == "/api/info" -> respondJson(out, 200, infoJson())
            req.method == "GET" && req.path.startsWith("/download/") -> download(req, out)
            req.method == "POST" && req.path == "/api/offer" -> createOffer(req, out)
            req.method == "GET" && req.path.startsWith("/api/offer/") -> offerStatus(req, out)
            req.method == "POST" && req.path == "/upload" -> upload(req, out)
            req.method == "POST" && req.path == "/api/text" -> receiveText(req, out)
            req.method == "GET" && req.path == "/api/text" ->
                respondJson(out, 200, """{"text":"${MiniJson.esc(outgoingText)}"}""")
            else -> respondText(out, 404, "Not found")
        }
    }

    private fun infoJson(): String {
        val files = offeredFiles.joinToString(",") {
            """{"id":${it.id},"name":"${MiniJson.esc(it.name)}","size":${it.size},"mime":"${MiniJson.esc(it.mime)}"}"""
        }
        return """{"app":"sharek","device":"${MiniJson.esc(deviceName)}","mode":"${mode.name}","files":[$files]}"""
    }

    private fun download(req: Request, out: OutputStream) {
        val id = req.path.removePrefix("/download/").toIntOrNull()
        val file = offeredFiles.firstOrNull { it.id == id }
        if (file == null) { respondText(out, 404, "File not offered"); return }
        val input = file.open()
        if (input == null) { respondText(out, 500, "Cannot open file"); return }
        input.use { stream ->
            var start = 0L
            var end = file.size - 1
            var partial = false
            val range = req.headers["range"]
            if (range != null && range.startsWith("bytes=")) {
                val spec = range.removePrefix("bytes=").substringBefore(',')
                val s = spec.substringBefore('-').toLongOrNull()
                val e = spec.substringAfter('-', "").toLongOrNull()
                if (s != null && s in 0 until maxOf(file.size, 1)) {
                    start = s
                    if (e != null && e >= s) end = minOf(e, file.size - 1)
                    partial = true
                }
            }
            val length = if (file.size == 0L) 0 else end - start + 1
            val encoded = URLEncoder.encode(file.name, "UTF-8").replace("+", "%20")
            val head = StringBuilder()
            head.append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
            head.append("Content-Type: ${file.mime.ifBlank { "application/octet-stream" }}\r\n")
            head.append("Content-Length: $length\r\n")
            head.append("Content-Disposition: attachment; filename*=UTF-8''$encoded\r\n")
            head.append("Accept-Ranges: bytes\r\n")
            if (partial) head.append("Content-Range: bytes $start-$end/${file.size}\r\n")
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.UTF_8))
            skipFully(stream, start)
            var success = false
            try {
                val copied = copyStreaming(stream, out, length) { done ->
                    callbacks.onDownloadProgress(file, start + done, req.peer)
                }
                success = copied == length
            } catch (_: Exception) {
                success = false
            }
            callbacks.onDownloadDone(file, req.peer, success)
        }
    }

    private fun skipFully(input: InputStream, count: Long) {
        var left = count
        val buf = ByteArray(64 * 1024)
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped > 0) { left -= skipped; continue }
            val read = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (read < 0) break
            left -= read
        }
    }

    private fun readBodyText(req: Request, maxBytes: Int = 256 * 1024): String {
        val len = req.headers["content-length"]?.toLongOrNull() ?: 0
        val take = minOf(len, maxBytes.toLong()).toInt()
        val buf = ByteArray(take)
        var done = 0
        while (done < take) {
            val r = req.body.read(buf, done, take - done)
            if (r < 0) break
            done += r
        }
        return String(buf, 0, done, Charsets.UTF_8)
    }

    private fun createOffer(req: Request, out: OutputStream) {
        val json = readBodyText(req)
        val sender = MiniJson.str(json, "sender")?.take(60)?.ifBlank { null } ?: req.peer
        val files = MiniJson.objects(json, "files").map {
            OfferFileMeta(safeFileName(MiniJson.str(it, "name")), MiniJson.long(it, "size") ?: -1)
        }
        if (files.isEmpty()) { respondJson(out, 400, """{"error":"no files"}"""); return }
        val id = synchronized(this) { (++offerSeq).toString() }
        val offer = IncomingOffer(id, sender, files)
        offers[id] = offer
        callbacks.onOffer(offer)
        respondJson(out, 200, """{"offerId":"$id","status":"PENDING"}""")
    }

    private fun offerStatus(req: Request, out: OutputStream) {
        val id = req.path.removePrefix("/api/offer/")
        val offer = offers[id]
        if (offer == null) { respondJson(out, 404, """{"status":"UNKNOWN"}"""); return }
        respondJson(out, 200, """{"status":"${offer.status.name}"}""")
    }

    private fun receiveText(req: Request, out: OutputStream) {
        val json = readBodyText(req)
        val sender = MiniJson.str(json, "sender")?.take(60)?.ifBlank { null } ?: req.peer
        val text = MiniJson.str(json, "text")?.take(4000) ?: ""
        if (text.isNotBlank()) callbacks.onText(sender, text)
        respondJson(out, 200, """{"ok":true}""")
    }

    private fun upload(req: Request, out: OutputStream) {
        val offer = offers[req.query["offer"] ?: ""]
        if (offer == null || offer.status != OfferStatus.ACCEPTED) {
            respondJson(out, 403, """{"error":"offer not accepted"}""")
            return
        }
        val contentType = req.headers["content-type"] ?: ""
        val boundary = contentType.substringAfter("boundary=", "").trim().trim('"')
        if (boundary.isEmpty()) { respondJson(out, 400, """{"error":"no boundary"}"""); return }
        val total = req.headers["content-length"]?.toLongOrNull() ?: -1
        val reader = MultipartReader(req.body, boundary)
        var received = 0
        try {
            while (true) {
                val part = reader.nextPart() ?: break
                if (part.fileName != null) {
                    val name = safeFileName(part.fileName)
                    val sink = callbacks.openSink(name, part.contentType)
                    if (sink == null) {
                        reader.copyPartTo(NullOutputStream) {}
                        callbacks.onUploadDone(name, 0, offer.sender, false)
                    } else {
                        var ok = false
                        var size = 0L
                        try {
                            size = reader.copyPartTo(sink.output) { done ->
                                callbacks.onUploadProgress(name, done, total, offer.sender)
                            }
                            sink.output.flush()
                            sink.commit()
                            ok = true
                        } catch (e: Exception) {
                            try { sink.abort() } catch (_: Exception) {}
                        }
                        if (ok) received++
                        callbacks.onUploadDone(name, size, offer.sender, ok)
                    }
                } else {
                    val value = ByteArrayOutputStream()
                    reader.copyPartTo(value) {}
                    if (part.fieldName == "text") {
                        val text = value.toString(Charsets.UTF_8.name()).take(4000)
                        if (text.isNotBlank()) callbacks.onText(offer.sender, text)
                    }
                }
            }
        } catch (_: Exception) {
            // connection dropped; per-file callbacks already fired
        }
        respondJson(out, 200, """{"ok":true,"received":$received}""")
    }

    private object NullOutputStream : OutputStream() {
        override fun write(b: Int) {}
        override fun write(b: ByteArray, off: Int, len: Int) {}
    }

    // ------------------------------------------------------------- responses

    private fun respondBytes(out: OutputStream, code: Int, type: String, body: ByteArray) {
        val reason = mapOf(200 to "OK", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found", 500 to "Error")[code] ?: "OK"
        out.write(
            ("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
        )
        out.write(body)
    }

    private fun respondText(out: OutputStream, code: Int, text: String) =
        respondBytes(out, code, "text/plain; charset=utf-8", text.toByteArray(Charsets.UTF_8))

    private fun respondJson(out: OutputStream, code: Int, json: String) =
        respondBytes(out, code, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
}

/** Streaming multipart/form-data reader: never holds a whole file in memory. */
class MultipartReader(private val input: InputStream, boundary: String) {
    private val delimiter = "\r\n--$boundary".toByteArray(Charsets.UTF_8)
    private val firstBoundary = "--$boundary".toByteArray(Charsets.UTF_8)
    private var started = false
    private var finished = false
    private var pending = ByteArray(0) // bytes read past a delimiter (start of next part headers)

    class Part(val fieldName: String?, val fileName: String?, val contentType: String)

    /** Advance to next part; returns its headers, or null at end. Body is read via [copyPartTo]. */
    fun nextPart(): Part? {
        if (finished) return null
        if (!started) {
            // skip preamble up to first boundary line
            val line = readLineRaw() ?: run { finished = true; return null }
            if (!line.startsWith(firstBoundary)) {
                // tolerate preamble lines
                var l: ByteArray? = line
                while (l != null && !l.startsWith(firstBoundary)) l = readLineRaw()
                if (l == null) { finished = true; return null }
                if (l.isFinalBoundary(firstBoundary)) { finished = true; return null }
            } else if (line.isFinalBoundary(firstBoundary)) {
                finished = true; return null
            }
            started = true
        } else {
            // pending holds bytes after delimiter: either "--\r\n" (end) or "\r\n" then headers
            if (pending.size >= 2 && pending[0] == '-'.code.toByte() && pending[1] == '-'.code.toByte()) {
                finished = true; return null
            }
            // strip leading CRLF
            pending = when {
                pending.size >= 2 && pending[0] == 13.toByte() && pending[1] == 10.toByte() ->
                    pending.copyOfRange(2, pending.size)
                pending.isNotEmpty() && pending[0] == 10.toByte() -> pending.copyOfRange(1, pending.size)
                else -> pending
            }
        }
        // read headers until blank line, starting from pending
        val head = ByteArrayOutputStream()
        head.write(pending); pending = ByteArray(0)
        while (!head.endsWithCrlfCrlf()) {
            val b = input.read()
            if (b < 0) { finished = true; return null }
            head.write(b)
            if (head.size() > 64 * 1024) { finished = true; return null }
        }
        val text = head.toString(Charsets.UTF_8.name())
        var field: String? = null
        var file: String? = null
        var type = "application/octet-stream"
        for (line in text.split("\r\n")) {
            val lower = line.lowercase()
            if (lower.startsWith("content-disposition:")) {
                field = Regex("""name="([^"]*)"""").find(line)?.groupValues?.get(1)
                file = Regex("""filename="([^"]*)"""").find(line)?.groupValues?.get(1)
                    ?.let { decodeFileName(it) }
                if (file != null && file.isEmpty()) file = null
            } else if (lower.startsWith("content-type:")) {
                type = line.substringAfter(':').trim()
            }
        }
        return Part(field, file, type)
    }

    /** Stream current part body to [out] until the boundary. Returns bytes written. */
    fun copyPartTo(out: OutputStream, onProgress: (Long) -> Unit): Long {
        var written = 0L
        var carry = ByteArray(0)
        val chunk = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(chunk)
            if (read < 0) {
                if (carry.isNotEmpty()) { out.write(carry); written += carry.size }
                finished = true
                break
            }
            val data = carry + chunk.copyOf(read)
            val idx = indexOf(data, delimiter)
            if (idx >= 0) {
                if (idx > 0) { out.write(data, 0, idx); written += idx; onProgress(written) }
                pending = data.copyOfRange(idx + delimiter.size, data.size)
                break
            }
            val keep = delimiter.size - 1
            if (data.size > keep) {
                val safe = data.size - keep
                out.write(data, 0, safe)
                written += safe
                onProgress(written)
                carry = data.copyOfRange(safe, data.size)
            } else {
                carry = data
            }
        }
        out.flush()
        return written
    }

    private fun readLineRaw(): ByteArray? {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toByteArray()
            if (b == 10) break
            if (b != 13) buf.write(b)
            if (buf.size() > 8192) break
        }
        return buf.toByteArray()
    }

    private fun decodeFileName(raw: String): String {
        // Browsers send UTF-8 filenames; some send RFC5987 filename* (handled loosely).
        return try {
            String(raw.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        } catch (_: Exception) {
            raw
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private fun ByteArray.isFinalBoundary(boundary: ByteArray): Boolean =
        size >= boundary.size + 2 && this[boundary.size] == '-'.code.toByte() &&
            this[boundary.size + 1] == '-'.code.toByte()

    private fun ByteArrayOutputStream.endsWithCrlfCrlf(): Boolean {
        val b = toByteArray()
        return b.size >= 4 && b[b.size - 4] == 13.toByte() && b[b.size - 3] == 10.toByte() &&
            b[b.size - 2] == 13.toByte() && b[b.size - 1] == 10.toByte()
    }

    private fun indexOf(data: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || data.size < needle.size) return -1
        outer@ for (i in 0..data.size - needle.size) {
            for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
