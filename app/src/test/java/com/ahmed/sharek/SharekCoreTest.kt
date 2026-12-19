package com.ahmed.sharek

import com.ahmed.sharek.core.Direction
import com.ahmed.sharek.core.HistoryEntry
import com.ahmed.sharek.core.HostMode
import com.ahmed.sharek.core.IncomingOffer
import com.ahmed.sharek.core.MiniJson
import com.ahmed.sharek.core.OfferStatus
import com.ahmed.sharek.core.OfferedFile
import com.ahmed.sharek.core.ShareClient
import com.ahmed.sharek.core.ShareServer
import com.ahmed.sharek.core.Sink
import com.ahmed.sharek.core.SpeedMeter
import com.ahmed.sharek.core.Tokens
import com.ahmed.sharek.core.UploadSource
import com.ahmed.sharek.core.parseSharekUrl
import com.ahmed.sharek.core.safeFileName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.random.Random

class SharekCoreTest {

    @Test fun tokenMatchesOnlyExact() {
        val t = Tokens.newToken()
        assertEquals(12, t.length)
        assertTrue(Tokens.matches(t, t.lowercase()))
        assertFalse(Tokens.matches(t, Tokens.newToken()))
        assertFalse(Tokens.matches(t, null))
        assertFalse(Tokens.matches(t, ""))
    }

    @Test fun safeNamesBlockTraversal() {
        assertEquals("passwd", safeFileName("../../etc/passwd"))
        assertEquals("evil.txt", safeFileName("C:\\temp\\evil.txt"))
        assertEquals("file", safeFileName(".."))
        assertEquals("ملف.pdf", safeFileName("ملف.pdf"))
    }

    @Test fun historyRoundTrip() {
        val e = HistoryEntry(123L, Direction.RECEIVED, "Laptop", "فيديو.mp4", 456L, true)
        assertEquals(e, HistoryEntry.parse(e.serialize()))
        assertNull(HistoryEntry.parse("garbage"))
    }

    @Test fun speedAndEta() {
        val m = SpeedMeter()
        m.add(0, 0); m.add(1000, 10_000_000); m.add(2000, 20_000_000)
        assertEquals(10_000_000.0, m.bytesPerSecond(), 1.0)
        assertEquals(3L, m.etaSeconds(20_000_000, 50_000_000))
    }

    @Test fun jsonHelpers() {
        val json = """{"device":"جهاز أحمد","files":[{"id":0,"name":"a\"b.txt","size":42},{"id":1,"name":"c","size":7}]}"""
        assertEquals("جهاز أحمد", MiniJson.str(json, "device"))
        val objs = MiniJson.objects(json, "files")
        assertEquals(2, objs.size)
        assertEquals("a\"b.txt", MiniJson.str(objs[0], "name"))
        assertEquals(42L, MiniJson.long(objs[0], "size"))
    }

    @Test fun parseUrl() {
        val p = parseSharekUrl("http://192.168.1.5:8765/?t=ABCD2345EFGH")
        assertNotNull(p)
        assertEquals("http://192.168.1.5:8765", p!!.first)
        assertEquals("ABCD2345EFGH", p.second)
        assertNull(parseSharekUrl("hello"))
    }

    private class TestCallbacks : com.ahmed.sharek.core.ServerCallbacks {
        val uploads = mutableMapOf<String, ByteArrayOutputStream>()
        val texts = mutableListOf<Pair<String, String>>()
        @Volatile var offer: IncomingOffer? = null
        override fun onDownloadProgress(file: OfferedFile, done: Long, peer: String) {}
        override fun onDownloadDone(file: OfferedFile, peer: String, success: Boolean) {}
        override fun onOffer(offer: IncomingOffer) { this.offer = offer }
        override fun onUploadProgress(fileName: String, done: Long, approxTotal: Long, peer: String) {}
        override fun onUploadDone(fileName: String, size: Long, peer: String, success: Boolean) {}
        override fun onText(sender: String, text: String) { texts.add(sender to text) }
        override fun openSink(fileName: String, mime: String): Sink {
            val out = ByteArrayOutputStream()
            uploads[fileName] = out
            return Sink(out, {}, {})
        }
    }

    @Test fun serverClientDownloadUploadOfferText() {
        val payload = Random(7).nextBytes(300_000)
        val callbacks = TestCallbacks()
        val token = Tokens.newToken()
        val server = ShareServer(
            deviceName = "جهاز أحمد",
            mode = HostMode.SEND,
            token = token,
            offeredFiles = listOf(
                OfferedFile(0, "big.bin", payload.size.toLong(), "application/octet-stream") {
                    ByteArrayInputStream(payload)
                }
            ),
            callbacks = callbacks,
        )
        val port = server.start(18765)
        try {
            val base = "http://127.0.0.1:$port"
            // wrong token is rejected
            val bad = URL("$base/api/info?t=WRONGWRONG12").openConnection() as HttpURLConnection
            assertEquals(403, bad.responseCode)

            val client = ShareClient(base, token)
            val info = client.info()
            assertEquals("جهاز أحمد", info.device)
            assertEquals(1, info.files.size)

            // download streams exact bytes
            val sinkOut = ByteArrayOutputStream()
            val got = client.download(info.files[0], Sink(sinkOut, {}, {})) {}
            assertEquals(payload.size.toLong(), got)
            assertTrue(payload.contentEquals(sinkOut.toByteArray()))

            // range request (resume) returns the tail
            val rangeConn = URL("$base/download/0?t=$token").openConnection() as HttpURLConnection
            rangeConn.setRequestProperty("Range", "bytes=299990-")
            assertEquals(206, rangeConn.responseCode)
            val tail = rangeConn.inputStream.readBytes()
            assertEquals(10, tail.size)
            assertTrue(payload.copyOfRange(299990, payload.size).contentEquals(tail))

            // upload requires accepted offer
            val upData = Random(9).nextBytes(150_000)
            val source = UploadSource("up.bin", upData.size.toLong(), "application/octet-stream") {
                ByteArrayInputStream(upData)
            }
            val offerId = client.createOffer("Laptop", listOf(source))
            assertEquals(OfferStatus.PENDING, client.offerStatus(offerId))
            server.resolveOffer(offerId, true)
            assertEquals(OfferStatus.ACCEPTED, client.offerStatus(offerId))
            client.upload(offerId, listOf(source)) { _, _ -> }
            assertTrue(upData.contentEquals(callbacks.uploads["up.bin"]!!.toByteArray()))

            // rejected offer cannot upload
            val offer2 = client.createOffer("Laptop", listOf(source))
            server.resolveOffer(offer2, false)
            assertEquals(OfferStatus.REJECTED, client.offerStatus(offer2))

            // text both ways
            client.sendText("Laptop", "سلام https://example.com")
            assertEquals("سلام https://example.com", callbacks.texts.last().second)
            server.outgoingText = "من الموبايل"
            assertEquals("من الموبايل", client.peerText())

            // browser page served
            val page = URL("$base/?t=$token").openConnection() as HttpURLConnection
            assertEquals(200, page.responseCode)
            assertTrue(page.inputStream.readBytes().toString(Charsets.UTF_8).contains("شارِك"))
        } finally {
            server.stop()
        }
    }
}
