package com.ahmed.sharek.core

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.math.max

/** A file this phone offers for download. [open] must return a fresh stream each call. */
data class OfferedFile(
    val id: Int,
    val name: String,
    val size: Long,
    val mime: String,
    val open: () -> InputStream?,
)

data class OfferFileMeta(val name: String, val size: Long)

enum class OfferStatus { PENDING, ACCEPTED, REJECTED }

data class IncomingOffer(
    val id: String,
    val sender: String,
    val files: List<OfferFileMeta>,
    @Volatile var status: OfferStatus = OfferStatus.PENDING,
)

enum class Direction { SENT, RECEIVED }

data class HistoryEntry(
    val timeMs: Long,
    val direction: Direction,
    val peer: String,
    val fileName: String,
    val size: Long,
    val success: Boolean,
) {
    fun serialize(): String = listOf(
        timeMs.toString(), direction.name, peer.clean(), fileName.clean(),
        size.toString(), if (success) "1" else "0",
    ).joinToString(SEP)

    private fun String.clean() = replace(SEP, " ").replace("\n", " ")

    companion object {
        const val SEP = "\u001F"
        fun parse(line: String): HistoryEntry? {
            val p = line.split(SEP)
            if (p.size != 6) return null
            return try {
                HistoryEntry(
                    p[0].toLong(), Direction.valueOf(p[1]), p[2], p[3],
                    p[4].toLong(), p[5] == "1",
                )
            } catch (e: Exception) {
                null
            }
        }
    }
}

object Tokens {
    private val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789" // no confusing 0/O/1/I/L
    fun newToken(length: Int = 12): String {
        val rnd = SecureRandom()
        return buildString { repeat(length) { append(alphabet[rnd.nextInt(alphabet.length)]) } }
    }

    fun matches(expected: String, given: String?): Boolean {
        if (given.isNullOrEmpty() || expected.isEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            given.uppercase().toByteArray(Charsets.UTF_8),
        )
    }
}

/** Rolling speed + ETA estimator. Feed cumulative bytes; read smoothed bytes/sec. */
class SpeedMeter(private val windowMs: Long = 3000) {
    private val samples = ArrayDeque<Pair<Long, Long>>() // timeMs -> cumulative bytes

    @Synchronized
    fun add(timeMs: Long, cumulativeBytes: Long) {
        samples.addLast(timeMs to cumulativeBytes)
        while (samples.size > 2 && timeMs - samples.first().first > windowMs) samples.removeFirst()
    }

    @Synchronized
    fun bytesPerSecond(): Double {
        if (samples.size < 2) return 0.0
        val (t0, b0) = samples.first()
        val (t1, b1) = samples.last()
        val dt = (t1 - t0) / 1000.0
        if (dt <= 0) return 0.0
        return max(0.0, (b1 - b0) / dt)
    }

    fun etaSeconds(done: Long, total: Long): Long {
        val speed = bytesPerSecond()
        if (speed <= 0 || total <= done) return if (total <= done && total > 0) 0 else -1
        return ((total - done) / speed).toLong()
    }
}

fun formatSize(bytes: Long): String {
    if (bytes < 0) return "?"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}

fun formatSpeed(bytesPerSecond: Double): String =
    if (bytesPerSecond <= 0) "—" else formatSize(bytesPerSecond.toLong()) + "/s"

fun formatEta(seconds: Long): String = when {
    seconds < 0 -> "—"
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
    else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
}

/** Strip any path components from an uploaded filename (path-traversal guard). */
fun safeFileName(raw: String?): String {
    var name = (raw ?: "file").replace('\\', '/').substringAfterLast('/').trim()
    name = name.replace(Regex("[\\u0000-\\u001F]"), "_")
    if (name.isBlank() || name == "." || name == "..") name = "file"
    if (name.length > 180) {
        val dot = name.lastIndexOf('.')
        name = if (dot in 1..170) name.substring(0, 170) + name.substring(dot) else name.substring(0, 180)
    }
    return name
}

object MiniJson {
    fun esc(s: String): String = buildString {
        for (c in s) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }

    fun str(json: String, key: String): String? {
        val m = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(json) ?: return null
        return unesc(m.groupValues[1])
    }

    fun long(json: String, key: String): Long? =
        Regex("\"${Regex.escape(key)}\"\\s*:\\s*(-?\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()

    /** Extract objects of a top-level array field as raw JSON strings. */
    fun objects(json: String, key: String): List<String> {
        val start = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\\[").find(json) ?: return emptyList()
        var i = start.range.last + 1
        val out = mutableListOf<String>()
        while (i < json.length) {
            while (i < json.length && json[i] in " \t\r\n,") i++
            if (i >= json.length || json[i] == ']') break
            if (json[i] != '{') break
            var depth = 0; var inStr = false; var esc = false; val from = i
            while (i < json.length) {
                val c = json[i]
                if (esc) esc = false
                else if (c == '\\' && inStr) esc = true
                else if (c == '"') inStr = !inStr
                else if (!inStr && c == '{') depth++
                else if (!inStr && c == '}') { depth--; if (depth == 0) { i++; break } }
                i++
            }
            out.add(json.substring(from, i))
        }
        return out
    }

    private fun unesc(s: String): String {
        val sb = StringBuilder(); var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> if (i + 5 < s.length) {
                        sb.append(s.substring(i + 2, i + 6).toIntOrNull(16)?.toChar() ?: '?'); i += 6
                    } else { sb.append(n); i += 2 }
                    else -> { sb.append(n); i += 2 }
                }
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}

/** Copy exactly [count] bytes (or to EOF if count<0), reporting cumulative progress. Returns bytes copied. */
fun copyStreaming(
    input: InputStream,
    output: OutputStream,
    count: Long = -1,
    bufferSize: Int = 128 * 1024,
    onProgress: (Long) -> Unit = {},
): Long {
    val buf = ByteArray(bufferSize)
    var done = 0L
    while (count < 0 || done < count) {
        val want = if (count < 0) buf.size else minOf(buf.size.toLong(), count - done).toInt()
        val read = input.read(buf, 0, want)
        if (read < 0) break
        if (read == 0) continue
        output.write(buf, 0, read)
        done += read
        onProgress(done)
    }
    output.flush()
    return done
}
