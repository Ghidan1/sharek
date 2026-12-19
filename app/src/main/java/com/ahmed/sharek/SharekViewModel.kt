package com.ahmed.sharek

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ahmed.sharek.core.Direction
import com.ahmed.sharek.core.HistoryEntry
import com.ahmed.sharek.core.HostMode
import com.ahmed.sharek.core.IncomingOffer
import com.ahmed.sharek.core.OfferStatus
import com.ahmed.sharek.core.OfferedFile
import com.ahmed.sharek.core.PeerInfo
import com.ahmed.sharek.core.ShareClient
import com.ahmed.sharek.core.ShareServer
import com.ahmed.sharek.core.Sink
import com.ahmed.sharek.core.SpeedMeter
import com.ahmed.sharek.core.Tokens
import com.ahmed.sharek.core.UploadSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, HOST_SEND, HOST_RECEIVE, CONNECT, PEER, HISTORY, HELP }

data class TransferState(
    val label: String = "",
    val done: Long = 0,
    val total: Long = -1,
    val speed: Double = 0.0,
    val etaSec: Long = -1,
    val active: Boolean = false,
    val finishedMessage: String? = null,
)

class SharekViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("sharek", Context.MODE_PRIVATE)

    var screen by mutableStateOf(Screen.HOME)
    var arabic by mutableStateOf(prefs.getBoolean("arabic", true))
        private set
    var deviceName by mutableStateOf(prefs.getString("device_name", null) ?: defaultDeviceName())
        private set

    val history = mutableStateListOf<HistoryEntry>()
    val receivedTexts = mutableStateListOf<Pair<String, String>>() // sender -> text

    // hosting
    var server: ShareServer? = null
        private set
    var hostUrl by mutableStateOf<String?>(null)
        private set
    var hostCode by mutableStateOf("")
        private set
    var hostError by mutableStateOf<String?>(null)
        private set
    val picked = mutableStateListOf<PickedFile>()
    var pendingOffer by mutableStateOf<IncomingOffer?>(null)
        private set
    var outgoingText by mutableStateOf("")
        private set

    // client (connecting to another phone)
    var peer by mutableStateOf<PeerInfo?>(null)
        private set
    var peerBase by mutableStateOf("")
        private set
    private var peerToken = ""
    var connectError by mutableStateOf<String?>(null)
        private set
    var connecting by mutableStateOf(false)
        private set

    var transfer by mutableStateOf(TransferState())
        private set
    private var meter = SpeedMeter()
    private var meterBase = 0L

    init {
        loadHistory()
    }

    private fun defaultDeviceName(): String {
        val model = android.os.Build.MODEL ?: "Android"
        return "جهاز $model"
    }

    fun updateArabic(value: Boolean) {
        arabic = value
        prefs.edit().putBoolean("arabic", value).apply()
    }

    fun updateDeviceName(name: String) {
        deviceName = name.ifBlank { defaultDeviceName() }
        prefs.edit().putString("device_name", deviceName).apply()
        server?.deviceName = deviceName
    }

    // ------------------------------------------------------------- history

    private fun loadHistory() {
        val raw = prefs.getString("history", "") ?: ""
        history.clear()
        history.addAll(raw.split("\n").mapNotNull { HistoryEntry.parse(it) })
    }

    private fun addHistory(entry: HistoryEntry) {
        viewModelScope.launch(Dispatchers.Main) {
            history.add(0, entry)
            while (history.size > 100) history.removeAt(history.lastIndex)
            prefs.edit().putString("history", history.joinToString("\n") { it.serialize() }).apply()
        }
    }

    fun clearHistory() {
        history.clear()
        prefs.edit().remove("history").apply()
    }

    // ------------------------------------------------------------- hosting

    fun addPicked(uris: List<Uri>) {
        val ctx = getApplication<Application>()
        for (uri in uris) {
            val pf = queryPickedFile(ctx, uri)
            if (picked.none { it.uri == uri }) picked.add(pf)
        }
    }

    fun removePicked(file: PickedFile) {
        picked.remove(file)
        refreshOffered()
    }

    private fun offeredFiles(): List<OfferedFile> {
        val ctx = getApplication<Application>()
        return picked.mapIndexed { i, pf ->
            OfferedFile(i, pf.name, pf.size, pf.mime) {
                try { ctx.contentResolver.openInputStream(pf.uri) } catch (_: Exception) { null }
            }
        }
    }

    private fun refreshOffered() {
        server?.offeredFiles = offeredFiles()
    }

    fun updateOutgoingText(text: String) {
        outgoingText = text
        server?.outgoingText = text
    }

    fun startHosting(mode: HostMode) {
        stopHosting()
        hostError = null
        val ip = localIpAddress()
        if (ip == null) {
            hostError = "no-network"
            return
        }
        val token = Tokens.newToken()
        val ctx = getApplication<Application>()
        val srv = ShareServer(
            deviceName = deviceName,
            mode = mode,
            token = token,
            offeredFiles = if (mode == HostMode.SEND) offeredFiles() else emptyList(),
            outgoingText = outgoingText,
            callbacks = object : com.ahmed.sharek.core.ServerCallbacks {
                override fun onDownloadProgress(file: OfferedFile, done: Long, peer: String) {
                    updateTransfer(file.name, done, file.size)
                }
                override fun onDownloadDone(file: OfferedFile, peer: String, success: Boolean) {
                    finishTransfer(file.name, success)
                    addHistory(HistoryEntry(System.currentTimeMillis(), Direction.SENT, peer, file.name, file.size, success))
                }
                override fun onOffer(offer: IncomingOffer) {
                    viewModelScope.launch(Dispatchers.Main) { pendingOffer = offer }
                }
                override fun onUploadProgress(fileName: String, done: Long, approxTotal: Long, peer: String) {
                    updateTransfer(fileName, done, -1)
                }
                override fun onUploadDone(fileName: String, size: Long, peer: String, success: Boolean) {
                    finishTransfer(fileName, success)
                    addHistory(HistoryEntry(System.currentTimeMillis(), Direction.RECEIVED, peer, fileName, size, success))
                }
                override fun onText(sender: String, text: String) {
                    viewModelScope.launch(Dispatchers.Main) { receivedTexts.add(0, sender to text) }
                }
                override fun openSink(fileName: String, mime: String): Sink? =
                    openDownloadsSink(ctx, fileName, mime)
            },
        )
        try {
            val port = srv.start()
            server = srv
            hostCode = token
            hostUrl = "http://$ip:$port/?t=$token"
            TransferService.start(ctx)
            screen = if (mode == HostMode.SEND) Screen.HOST_SEND else Screen.HOST_RECEIVE
        } catch (e: Exception) {
            hostError = e.message ?: "server-error"
        }
    }

    fun stopHosting() {
        server?.stop()
        server = null
        hostUrl = null
        pendingOffer = null
        TransferService.stop(getApplication())
    }

    fun resolveOffer(accept: Boolean) {
        val offer = pendingOffer ?: return
        server?.resolveOffer(offer.id, accept)
        pendingOffer = null
        if (!accept) {
            offer.files.forEach {
                addHistory(HistoryEntry(System.currentTimeMillis(), Direction.RECEIVED, offer.sender, it.name, it.size, false))
            }
        }
    }

    // ------------------------------------------------------------- client

    fun connectTo(baseUrl: String, token: String) {
        connecting = true
        connectError = null
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val client = ShareClient(baseUrl, token)
                val info = client.info()
                withContext(Dispatchers.Main) {
                    peer = info
                    peerBase = baseUrl
                    peerToken = token
                    connecting = false
                    screen = Screen.PEER
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    connecting = false
                    connectError = e.message ?: "connect-failed"
                }
            }
        }
    }

    fun downloadFromPeer(fileId: Int) {
        val info = peer ?: return
        val file = info.files.firstOrNull { it.id == fileId } ?: return
        val ctx = getApplication<Application>()
        meter = SpeedMeter(); meterBase = 0
        transfer = TransferState(label = file.name, total = file.size, active = true)
        viewModelScope.launch(Dispatchers.IO) {
            var success = false
            try {
                val sink = openDownloadsSink(ctx, file.name, file.mime) ?: error("cannot save")
                ShareClient(peerBase, peerToken).download(file, sink) { done ->
                    updateTransfer(file.name, done, file.size)
                }
                success = true
            } catch (_: Exception) {
            }
            finishTransfer(file.name, success)
            addHistory(HistoryEntry(System.currentTimeMillis(), Direction.RECEIVED, info.device, file.name, file.size, success))
        }
    }

    fun uploadToPeer(uris: List<Uri>) {
        val info = peer ?: return
        val ctx = getApplication<Application>()
        val sources = uris.map { uri ->
            val pf = queryPickedFile(ctx, uri)
            UploadSource(pf.name, pf.size, pf.mime) {
                try { ctx.contentResolver.openInputStream(uri) } catch (_: Exception) { null }
            }
        }
        if (sources.isEmpty()) return
        meter = SpeedMeter(); meterBase = 0
        transfer = TransferState(label = sources.first().name, total = sources.sumOf { maxOf(it.size, 0) }, active = true)
        viewModelScope.launch(Dispatchers.IO) {
            var success = false
            try {
                val client = ShareClient(peerBase, peerToken)
                val offerId = client.createOffer(deviceName, sources)
                var status = OfferStatus.PENDING
                var waited = 0
                while (status == OfferStatus.PENDING && waited < 120) {
                    delay(1000); waited++
                    status = client.offerStatus(offerId)
                }
                if (status != OfferStatus.ACCEPTED) error("rejected-or-timeout")
                client.upload(offerId, sources) { sent, total ->
                    updateTransfer(sources.first().name, sent, total)
                }
                success = true
            } catch (_: Exception) {
            }
            finishTransfer(sources.first().name, success)
            sources.forEach {
                addHistory(HistoryEntry(System.currentTimeMillis(), Direction.SENT, info.device, it.name, it.size, success))
            }
        }
    }

    fun sendTextToPeer(text: String) {
        if (text.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            try { ShareClient(peerBase, peerToken).sendText(deviceName, text) } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------- transfer UI state

    private fun updateTransfer(label: String, done: Long, total: Long) {
        meter.add(System.currentTimeMillis(), done)
        val speed = meter.bytesPerSecond()
        val eta = if (total > 0) meter.etaSeconds(done, total) else -1
        viewModelScope.launch(Dispatchers.Main) {
            transfer = TransferState(label, done, total, speed, eta, active = true)
        }
    }

    private fun finishTransfer(label: String, success: Boolean) {
        viewModelScope.launch(Dispatchers.Main) {
            transfer = transfer.copy(
                active = false,
                finishedMessage = if (success) "done:$label" else "failed:$label",
            )
        }
    }

    override fun onCleared() {
        stopHosting()
        super.onCleared()
    }
}
