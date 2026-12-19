package com.ahmed.sharek

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.ahmed.sharek.core.Sink
import com.ahmed.sharek.core.safeFileName
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface

data class PickedFile(val uri: Uri, val name: String, val size: Long, val mime: String)

fun queryPickedFile(context: Context, uri: Uri): PickedFile {
    var name = "file"
    var size = -1L
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (c.moveToFirst()) {
            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val si = c.getColumnIndex(OpenableColumns.SIZE)
            if (ni >= 0) name = c.getString(ni) ?: name
            if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
        }
    }
    val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
    return PickedFile(uri, safeFileName(name), size, mime)
}

/** Save into Downloads/Sharek via MediaStore — no storage permission needed (API 29+). */
fun openDownloadsSink(context: Context, rawName: String, mime: String): Sink? {
    val name = safeFileName(rawName)
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, name)
        put(MediaStore.Downloads.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Sharek")
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
    val output = resolver.openOutputStream(uri) ?: run {
        resolver.delete(uri, null, null); return null
    }
    return Sink(
        output = output,
        commit = {
            try { output.close() } catch (_: Exception) {}
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        },
        abort = {
            try { output.close() } catch (_: Exception) {}
            resolver.delete(uri, null, null)
        },
    )
}

/** Best LAN/hotspot IPv4 of this phone, or null if not on any network. */
fun localIpAddress(): String? {
    val candidates = mutableListOf<Pair<Int, String>>()
    try {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        for (iface in interfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            val name = iface.name.lowercase()
            val score = when {
                name.startsWith("wlan") -> 0
                name.startsWith("ap") || name.startsWith("swlan") || name.contains("hotspot") -> 1
                name.startsWith("eth") -> 2
                name.startsWith("rmnet") || name.startsWith("ccmni") -> 9 // mobile data: useless for LAN
                else -> 5
            }
            for (addr in iface.inetAddresses) {
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    candidates.add(score to (addr.hostAddress ?: continue))
                }
            }
        }
    } catch (_: Exception) {
    }
    return candidates.sortedBy { it.first }.firstOrNull { it.first < 9 }?.second
}

fun qrBitmap(text: String, sizePx: Int = 720): Bitmap? = try {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx)
    val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.RGB_565)
    for (x in 0 until sizePx) for (y in 0 until sizePx) {
        bmp.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
    }
    bmp
} catch (_: Exception) {
    null
}
