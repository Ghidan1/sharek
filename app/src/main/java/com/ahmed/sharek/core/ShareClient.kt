package com.ahmed.sharek.core

import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class PeerInfo(val device: String, val mode: HostMode, val files: List<OfferedFileMeta>)
data class OfferedFileMeta(val id: Int, val name: String, val size: Long, val mime: String)

data class UploadSource(
    val name: String,
    val size: Long,
    val mime: String,
    val open: () -> InputStream?,
)

/** Phone-to-phone client: talks to another Sharek phone's embedded server. */
class ShareClient(val baseUrl: String, val token: String) {
    private fun url(path: String) = URL("$baseUrl$path?t=${URLEncoder.encode(token, "UTF-8")}")

    private fun connect(path: String, method: String = "GET"): HttpURLConnection =
        (url(path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 120_000
            setRequestProperty("Connection", "close")
        }

    fun info(): PeerInfo {
        val conn = connect("/api/info")
        val body = conn.inputStream.readBytes().toString(Charsets.UTF_8)
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
        val files = MiniJson.objects(body, "files").map {
            OfferedFileMeta(
                MiniJson.long(it, "id")?.toInt() ?: 0,
                MiniJson.str(it, "name") ?: "file",
                MiniJson.long(it, "size") ?: -1,
                MiniJson.str(it, "mime") ?: "application/octet-stream",
            )
        }
        return PeerInfo(
            MiniJson.str(body, "device") ?: "?",
            if (MiniJson.str(body, "mode") == "SEND") HostMode.SEND else HostMode.RECEIVE,
            files,
        )
    }

    /** Download one offered file into [sink], streaming. Returns bytes received. */
    fun download(file: OfferedFileMeta, sink: Sink, onProgress: (Long) -> Unit): Long {
        val conn = connect("/download/${file.id}")
        if (conn.responseCode !in 200..299) error("HTTP ${conn.responseCode}")
        var ok = false
        try {
            val copied = conn.inputStream.use { input ->
                copyStreaming(input, sink.output) { done -> onProgress(done) }
            }
            sink.output.flush()
            if (file.size >= 0 && copied != file.size) error("incomplete: $copied/${file.size}")
            sink.commit()
            ok = true
            return copied
        } finally {
            if (!ok) try { sink.abort() } catch (_: Exception) {}
            conn.disconnect()
        }
    }

    /** Ask peer to accept files; returns offer id. Poll [offerStatus] until decided. */
    fun createOffer(sender: String, files: List<UploadSource>): String {
        val filesJson = files.joinToString(",") {
            """{"name":"${MiniJson.esc(it.name)}","size":${it.size}}"""
        }
        val body = """{"sender":"${MiniJson.esc(sender)}","files":[$filesJson]}"""
        val conn = connect("/api/offer", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        val resp = conn.inputStream.readBytes().toString(Charsets.UTF_8)
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
        return MiniJson.str(resp, "offerId") ?: error("no offer id")
    }

    fun offerStatus(offerId: String): OfferStatus {
        val conn = connect("/api/offer/$offerId")
        val body = conn.inputStream.readBytes().toString(Charsets.UTF_8)
        return when (MiniJson.str(body, "status")) {
            "ACCEPTED" -> OfferStatus.ACCEPTED
            "REJECTED" -> OfferStatus.REJECTED
            else -> OfferStatus.PENDING
        }
    }

    /** Upload files for an accepted offer, streaming multipart. Progress = cumulative bytes sent. */
    fun upload(offerId: String, files: List<UploadSource>, onProgress: (Long, Long) -> Unit) {
        val boundary = "----SharekBoundary" + System.nanoTime().toString(16)
        val parts = files.map { f ->
            val head = "--$boundary\r\nContent-Disposition: form-data; name=\"files\"; " +
                "filename=\"${f.name.replace("\"", "_")}\"\r\n" +
                "Content-Type: ${f.mime.ifBlank { "application/octet-stream" }}\r\n\r\n"
            head.toByteArray(Charsets.UTF_8)
        }
        val tail = "--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val crlf = "\r\n".toByteArray(Charsets.UTF_8)
        val total = parts.sumOf { it.size.toLong() } +
            files.sumOf { maxOf(it.size, 0) } +
            crlf.size.toLong() * files.size + tail.size

        val conn = (URL("$baseUrl/upload?t=${URLEncoder.encode(token, "UTF-8")}&offer=$offerId")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 300_000
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            setRequestProperty("Connection", "close")
            setFixedLengthStreamingMode(total)
        }
        var sent = 0L
        conn.outputStream.use { out ->
            files.forEachIndexed { i, f ->
                out.write(parts[i]); sent += parts[i].size
                val input = f.open() ?: error("cannot open ${f.name}")
                input.use { stream ->
                    copyStreaming(stream, out) { done -> onProgress(sent + done, total) }
                }
                sent += maxOf(f.size, 0)
                out.write(crlf); sent += crlf.size
                onProgress(sent, total)
            }
            out.write(tail)
            out.flush()
        }
        val code = conn.responseCode
        conn.inputStream.readBytes()
        if (code != 200) error("HTTP $code")
        onProgress(total, total)
    }

    fun sendText(sender: String, text: String) {
        val body = """{"sender":"${MiniJson.esc(sender)}","text":"${MiniJson.esc(text)}"}"""
        val conn = connect("/api/text", "POST")
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        conn.outputStream.use { it.write(bytes) }
        conn.inputStream.readBytes()
        if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
    }

    fun peerText(): String {
        val conn = connect("/api/text")
        val body = conn.inputStream.readBytes().toString(Charsets.UTF_8)
        return MiniJson.str(body, "text") ?: ""
    }
}

/** Parse a scanned/typed Sharek URL into (baseUrl, token), or null. */
fun parseSharekUrl(raw: String): Pair<String, String>? {
    val text = raw.trim()
    val token = Regex("[?&]t=([A-Za-z0-9]+)").find(text)?.groupValues?.get(1) ?: return null
    val base = Regex("^(https?://[^/?#]+)").find(text)?.groupValues?.get(1) ?: return null
    return base to token.uppercase()
}
