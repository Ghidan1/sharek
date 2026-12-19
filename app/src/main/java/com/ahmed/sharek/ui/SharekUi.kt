package com.ahmed.sharek.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ahmed.sharek.PickedFile
import com.ahmed.sharek.Screen
import com.ahmed.sharek.SharekViewModel
import com.ahmed.sharek.core.Direction
import com.ahmed.sharek.core.HostMode
import com.ahmed.sharek.core.formatEta
import com.ahmed.sharek.core.formatSize
import com.ahmed.sharek.core.formatSpeed
import com.ahmed.sharek.core.parseSharekUrl
import com.ahmed.sharek.qrBitmap
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val Navy = Color(0xFF0A192F)
val CardBg = Color(0xFF12263F)
val Green = Color(0xFF22C55E)
val Blue = Color(0xFF3B82F6)
val Muted = Color(0xFF94A3B8)
val Amber = Color(0xFFFBBF24)

@Composable
fun SharekTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Green, background = Navy, surface = CardBg,
            onBackground = Color(0xFFE6EDF7), onSurface = Color(0xFFE6EDF7),
        ),
        content = content,
    )
}

@Composable
fun SharekApp(vm: SharekViewModel) {
    val direction = if (vm.arabic) LayoutDirection.Rtl else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Box(Modifier.fillMaxSize().background(Navy)) {
            when (vm.screen) {
                Screen.HOME -> HomeScreen(vm)
                Screen.HOST_SEND -> HostScreen(vm, HostMode.SEND)
                Screen.HOST_RECEIVE -> HostScreen(vm, HostMode.RECEIVE)
                Screen.CONNECT -> ConnectScreen(vm)
                Screen.PEER -> PeerScreen(vm)
                Screen.HISTORY -> HistoryScreen(vm)
                Screen.HELP -> HelpScreen(vm)
            }
            vm.pendingOffer?.let { offer ->
                AlertDialog(
                    onDismissRequest = { vm.resolveOffer(false) },
                    title = { Text(vm.t("طلب استلام", "Incoming files")) },
                    text = {
                        Column {
                            Text("${offer.sender} ${vm.t("عاوز يبعت لك:", "wants to send you:")}")
                            offer.files.forEach {
                                Text("• ${it.name} (${formatSize(it.size)})")
                            }
                            Text(
                                vm.t("هتتحفظ في التنزيلات/Sharek", "Saved to Downloads/Sharek"),
                                color = Muted, fontSize = 13.sp,
                            )
                        }
                    },
                    confirmButton = {
                        Button(onClick = { vm.resolveOffer(true) }) { Text(vm.t("اقبل", "Accept")) }
                    },
                    dismissButton = {
                        TextButton(onClick = { vm.resolveOffer(false) }) { Text(vm.t("ارفض", "Reject")) }
                    },
                )
            }
        }
    }
}

fun SharekViewModel.t(ar: String, en: String) = if (arabic) ar else en

@Composable
private fun Page(title: String, vm: SharekViewModel, onBack: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                TextButton(onClick = onBack) { Text(vm.t("رجوع", "Back"), color = Green) }
            }
            Text(title, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
        }
        content()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun InfoCard(content: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = CardBg),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun HomeScreen(vm: SharekViewModel) {
    var editingName by remember { mutableStateOf(false) }
    var nameDraft by remember { mutableStateOf(vm.deviceName) }
    val pickFiles = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) { vm.addPicked(uris); vm.startHosting(HostMode.SEND) } }

    Page(vm.t("شارِك", "Sharek"), vm) {
        Text(vm.t("ملفاتك توصل من غير إنترنت", "Your files, no internet needed"), color = Muted)
        InfoCard {
            Text(vm.t("جهازك", "Your device"), color = Muted, fontSize = 13.sp)
            if (editingName) {
                OutlinedTextField(nameDraft, { nameDraft = it }, Modifier.fillMaxWidth(), singleLine = true)
                Button(onClick = { vm.updateDeviceName(nameDraft); editingName = false }) {
                    Text(vm.t("حفظ", "Save"))
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(vm.deviceName, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { nameDraft = vm.deviceName; editingName = true }) {
                        Text(vm.t("تعديل", "Edit"), color = Green)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { pickFiles.launch(arrayOf("*/*")) },
                modifier = Modifier.weight(1f).height(96.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Green, contentColor = Color(0xFF06281A)),
            ) { Text("↑\n${vm.t("إرسال", "Send")}", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            Button(
                onClick = { vm.startHosting(HostMode.RECEIVE) },
                modifier = Modifier.weight(1f).height(96.dp),
                shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
            ) { Text("↓\n${vm.t("استقبال", "Receive")}", fontSize = 20.sp, fontWeight = FontWeight.Bold) }
        }
        Button(
            onClick = { vm.screen = Screen.CONNECT },
            modifier = Modifier.fillMaxWidth().height(60.dp),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = CardBg, contentColor = Green),
        ) {
            Text(
                vm.t("اتصال بجهاز تاني (امسح QR)", "Connect to another device (scan QR)"),
                fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        }
        if (vm.hostError != null) {
            Text(
                vm.t(
                    "مش لاقي شبكة. وصّل الموبايل بالواي فاي أو شغّل الهوت سبوت وحاول تاني.",
                    "No network found. Join Wi-Fi or turn on hotspot, then try again.",
                ),
                color = Amber,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { vm.screen = Screen.HISTORY }, Modifier.weight(1f)) {
                Text(vm.t("السجل", "History"))
            }
            OutlinedButton(onClick = { vm.screen = Screen.HELP }, Modifier.weight(1f)) {
                Text(vm.t("مساعدة وإعدادات", "Help & settings"))
            }
        }
        if (vm.history.isNotEmpty()) {
            Text(vm.t("آخر عمليات النقل", "Recent transfers"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            vm.history.take(5).forEach { HistoryRow(vm, it) }
        }
        if (vm.receivedTexts.isNotEmpty()) {
            Text(vm.t("نصوص وصلتك", "Received texts"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            vm.receivedTexts.take(5).forEach { (sender, text) -> TextCard(vm, sender, text) }
        }
    }
}

@Composable
private fun TextCard(vm: SharekViewModel, sender: String, text: String) {
    val clipboard = LocalClipboardManager.current
    InfoCard {
        Text(sender, color = Muted, fontSize = 13.sp)
        Text(text)
        TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) {
            Text(vm.t("نسخ", "Copy"), color = Green)
        }
    }
}

@Composable
private fun HistoryRow(vm: SharekViewModel, entry: com.ahmed.sharek.core.HistoryEntry) {
    val time = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(entry.timeMs))
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(12.dp).clip(RoundedCornerShape(6.dp))
                    .background(if (entry.success) Green else Amber)
            )
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text(entry.fileName, fontWeight = FontWeight.Bold)
                Text(
                    "${if (entry.direction == Direction.SENT) vm.t("إرسال", "Sent") else vm.t("استقبال", "Received")}" +
                        " • ${entry.peer} • ${formatSize(entry.size)} • $time",
                    color = Muted, fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun TransferCard(vm: SharekViewModel) {
    val tr = vm.transfer
    if (!tr.active && tr.finishedMessage == null) return
    InfoCard {
        if (tr.active) {
            Text(tr.label, fontWeight = FontWeight.Bold)
            if (tr.total > 0) {
                LinearProgressIndicator(
                    progress = { (tr.done.toFloat() / tr.total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(10.dp),
                    color = Green,
                )
                Text(
                    "${formatSize(tr.done)} / ${formatSize(tr.total)} • ${formatSpeed(tr.speed)} • " +
                        "${vm.t("المتبقي", "ETA")} ${formatEta(tr.etaSec)}",
                    color = Muted, fontSize = 13.sp,
                )
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth().height(10.dp), color = Green)
                Text("${formatSize(tr.done)} • ${formatSpeed(tr.speed)}", color = Muted, fontSize = 13.sp)
            }
        } else {
            val msg = tr.finishedMessage ?: ""
            Text(
                if (msg.startsWith("done:")) vm.t("تم النقل ✅", "Transfer done ✅")
                else vm.t("النقل ما كملش ❌", "Transfer did not finish ❌"),
                fontWeight = FontWeight.Bold,
                color = if (msg.startsWith("done:")) Green else Amber,
            )
            Text(msg.substringAfter(':'), color = Muted, fontSize = 13.sp)
        }
    }
}

@Composable
private fun HostScreen(vm: SharekViewModel, mode: HostMode) {
    val clipboard = LocalClipboardManager.current
    var textDraft by remember { mutableStateOf(vm.outgoingText) }
    val pickMore = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) { vm.addPicked(uris); vm.startHosting(HostMode.SEND) } }

    Page(
        if (mode == HostMode.SEND) vm.t("إرسال", "Send") else vm.t("استقبال", "Receive"),
        vm,
        onBack = { vm.stopHosting(); vm.screen = Screen.HOME },
    ) {
        val url = vm.hostUrl
        if (url == null) {
            Text(vm.t("الجلسة وقفت.", "Session stopped."), color = Amber)
            Button(onClick = { vm.startHosting(mode) }) { Text(vm.t("ابدأ من جديد", "Start again")) }
            return@Page
        }
        InfoCard {
            Text(
                vm.t(
                    "الجهاز التاني يمسح الكود ده: موبايل فيه شارِك، أو لابتوب يفتح الكاميرا/المتصفح.",
                    "The other device scans this: a phone with Sharek, or a laptop camera/browser.",
                ),
                color = Muted,
            )
            val bmp = remember(url) { qrBitmap(url) }
            if (bmp != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bmp.asImageBitmap(), contentDescription = "QR",
                        modifier = Modifier.size(260.dp)
                            .clip(RoundedCornerShape(12.dp)).background(Color.White).padding(10.dp),
                    )
                }
            }
            Text(url, fontSize = 14.sp)
            Text("${vm.t("كود الجلسة", "Session code")}: ${vm.hostCode}", color = Muted, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(url)) }) {
                    Text(vm.t("نسخ العنوان", "Copy address"))
                }
                OutlinedButton(onClick = { vm.stopHosting(); vm.screen = Screen.HOME }) {
                    Text(vm.t("إيقاف الجلسة", "Stop session"), color = Amber)
                }
            }
            Text(
                vm.t(
                    "لازم الجهازين على نفس الواي فاي، أو اللابتوب يدخل على هوت سبوت الموبايل. سيب الشاشة دي مفتوحة لحد ما النقل يخلص.",
                    "Both devices must be on the same Wi-Fi, or the laptop joins the phone hotspot. Keep this screen open until done.",
                ),
                color = Muted, fontSize = 13.sp,
            )
        }

        if (mode == HostMode.SEND) {
            Text(vm.t("الملفات المعروضة", "Offered files"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            vm.picked.forEach { pf -> PickedRow(vm, pf) { vm.removePicked(pf); vm.startHosting(HostMode.SEND) } }
            OutlinedButton(onClick = { pickMore.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth()) {
                Text(vm.t("زوّد ملفات", "Add files"))
            }
        } else {
            InfoCard {
                Text(
                    vm.t(
                        "مستني حد يبعت لك. أي ملف هيوصلك هتظهر لك رسالة تأكيد قبل ما يتحفظ في التنزيلات/Sharek.",
                        "Waiting for someone to send. You'll confirm before anything is saved to Downloads/Sharek.",
                    ),
                    color = Muted,
                )
            }
        }

        TransferCard(vm)

        InfoCard {
            Text(vm.t("نص أو لينك للجهاز التاني", "Text or link for the other device"), fontWeight = FontWeight.Bold)
            OutlinedTextField(textDraft, { textDraft = it }, Modifier.fillMaxWidth(), minLines = 2)
            Button(onClick = { vm.updateOutgoingText(textDraft) }) {
                Text(vm.t("اعرضه على صفحة الجهاز التاني", "Show it on the other device"))
            }
        }
        if (vm.receivedTexts.isNotEmpty()) {
            Text(vm.t("نصوص وصلتك", "Received texts"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            vm.receivedTexts.take(5).forEach { (sender, text) -> TextCard(vm, sender, text) }
        }
    }
}

@Composable
private fun PickedRow(vm: SharekViewModel, pf: PickedFile, onRemove: () -> Unit) {
    InfoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(pf.name, fontWeight = FontWeight.Bold)
                Text(formatSize(pf.size), color = Muted, fontSize = 13.sp)
            }
            TextButton(onClick = onRemove) { Text("×", color = Amber, fontSize = 20.sp) }
        }
    }
}

@Composable
private fun ConnectScreen(vm: SharekViewModel) {
    var manual by remember { mutableStateOf("") }
    var manualCode by remember { mutableStateOf("") }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { result ->
        val content = result.contents
        if (content != null) {
            val parsed = parseSharekUrl(content)
            if (parsed != null) vm.connectTo(parsed.first, parsed.second)
        }
    }
    Page(vm.t("اتصال بجهاز", "Connect to a device"), vm, onBack = { vm.screen = Screen.HOME }) {
        InfoCard {
            Text(
                vm.t(
                    "امسح كود QR اللي ظاهر على الموبايل التاني في شاشة الإرسال أو الاستقبال.",
                    "Scan the QR shown on the other phone's Send or Receive screen.",
                ),
                color = Muted,
            )
            Button(
                onClick = {
                    scanner.launch(
                        ScanOptions().setPrompt(vm.t("امسح كود شارِك", "Scan Sharek QR"))
                            .setBeepEnabled(false).setOrientationLocked(false)
                    )
                },
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text(vm.t("امسح QR بالكاميرا", "Scan QR with camera"), fontWeight = FontWeight.Bold) }
            Text(
                vm.t("الكاميرا بتتستخدم للمسح بس.", "Camera is used only for scanning."),
                color = Muted, fontSize = 12.sp,
            )
        }
        InfoCard {
            Text(vm.t("أو دخّل العنوان يدويًا", "Or enter the address manually"), fontWeight = FontWeight.Bold)
            OutlinedTextField(
                manual, { manual = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(vm.t("العنوان، مثال 192.168.1.5:8765", "Address, e.g. 192.168.1.5:8765")) },
            )
            OutlinedTextField(
                manualCode, { manualCode = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(vm.t("كود الجلسة", "Session code")) },
            )
            Button(
                onClick = {
                    val addr = manual.trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
                    if (addr.isNotEmpty() && manualCode.isNotBlank()) {
                        vm.connectTo("http://$addr", manualCode.trim().uppercase())
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(vm.t("اتصال", "Connect")) }
        }
        if (vm.connecting) Text(vm.t("جارٍ الاتصال…", "Connecting…"), color = Muted)
        if (vm.connectError != null) {
            Text(
                vm.t(
                    "ما قدرتش أوصل. اتأكد إن الجهازين على نفس الواي فاي وإن الجلسة لسه شغالة على الجهاز التاني.",
                    "Couldn't connect. Check both devices are on the same Wi-Fi and the session is still running.",
                ),
                color = Amber,
            )
        }
    }
}

@Composable
private fun PeerScreen(vm: SharekViewModel) {
    val peer = vm.peer
    var textDraft by remember { mutableStateOf("") }
    val pickUpload = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> if (uris.isNotEmpty()) vm.uploadToPeer(uris) }

    Page(peer?.device ?: vm.t("جهاز", "Device"), vm, onBack = { vm.screen = Screen.HOME }) {
        if (peer == null) {
            Text(vm.t("مفيش جهاز متصل.", "No device connected."), color = Amber)
            return@Page
        }
        if (peer.mode == HostMode.SEND) {
            Text(vm.t("ملفات جاهزة للتنزيل", "Files ready to download"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            if (peer.files.isEmpty()) Text(vm.t("لا توجد ملفات.", "No files."), color = Muted)
            peer.files.forEach { file ->
                InfoCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(file.name, fontWeight = FontWeight.Bold)
                            Text(formatSize(file.size), color = Muted, fontSize = 13.sp)
                        }
                        Button(onClick = { vm.downloadFromPeer(file.id) }) {
                            Text(vm.t("تنزيل", "Download"))
                        }
                    }
                }
            }
            Text(
                vm.t("الملفات بتتحفظ في التنزيلات/Sharek.", "Files are saved to Downloads/Sharek."),
                color = Muted, fontSize = 13.sp,
            )
        } else {
            InfoCard {
                Text(
                    vm.t(
                        "الجهاز ده جاهز يستقبل منك. اختار ملفات وهيظهر له طلب تأكيد قبل الاستلام.",
                        "This device is ready to receive. Pick files; they'll confirm before accepting.",
                    ),
                    color = Muted,
                )
                Button(
                    onClick = { pickUpload.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
                ) { Text(vm.t("اختار ملفات وابعتها", "Pick files and send"), fontWeight = FontWeight.Bold) }
            }
        }
        TransferCard(vm)
        InfoCard {
            Text(vm.t("ابعت نص أو لينك", "Send a text or link"), fontWeight = FontWeight.Bold)
            OutlinedTextField(textDraft, { textDraft = it }, Modifier.fillMaxWidth(), minLines = 2)
            Button(onClick = { vm.sendTextToPeer(textDraft); textDraft = "" }) {
                Text(vm.t("إرسال النص", "Send text"))
            }
        }
    }
}

@Composable
private fun HistoryScreen(vm: SharekViewModel) {
    Page(vm.t("السجل", "History"), vm, onBack = { vm.screen = Screen.HOME }) {
        if (vm.history.isEmpty()) {
            Text(vm.t("لسه مفيش عمليات نقل.", "No transfers yet."), color = Muted)
        }
        vm.history.forEach { HistoryRow(vm, it) }
        if (vm.history.isNotEmpty()) {
            OutlinedButton(onClick = { vm.clearHistory() }) {
                Text(vm.t("امسح السجل", "Clear history"), color = Amber)
            }
        }
    }
}

@Composable
private fun HelpScreen(vm: SharekViewModel) {
    val context = LocalContext.current
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }
    Page(vm.t("مساعدة وإعدادات", "Help & settings"), vm, onBack = { vm.screen = Screen.HOME }) {
        InfoCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(vm.t("العربية", "Arabic"), Modifier.weight(1f), fontWeight = FontWeight.Bold)
                Switch(checked = vm.arabic, onCheckedChange = { vm.updateArabic(it) })
            }
            Text(
                vm.t("English / عربي — الواجهة بتتقلب مع اللغة.", "Arabic / English — layout flips with language."),
                color = Muted, fontSize = 13.sp,
            )
        }
        InfoCard {
            Text(vm.t("إزاي بيشتغل؟", "How it works"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                vm.t(
                    "موبايل لموبايل: واحد يدوس إرسال أو استقبال، والتاني يدوس اتصال ويمسح QR.\n" +
                        "موبايل للابتوب: اللابتوب يمسح QR بالكاميرا أو يفتح العنوان في المتصفح، من غير تثبيت أي حاجة.\n" +
                        "لازم الجهازين على نفس الواي فاي، أو اللابتوب/الموبايل التاني يدخل على هوت سبوت موبايلك.",
                    "Phone to phone: one taps Send or Receive, the other taps Connect and scans the QR.\n" +
                        "Phone to laptop: laptop scans the QR or opens the address in a browser, nothing to install.\n" +
                        "Both devices must share Wi-Fi, or join your phone hotspot.",
                ),
                color = Muted,
            )
        }
        InfoCard {
            Text(vm.t("عشان النقل ما يقطعش", "So transfers don't get killed"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                vm.t(
                    "أوبو/ColorOS ممكن يقفل التطبيقات في الخلفية. اسمح لشارِك بالشغل في الخلفية واستثنيه من توفير البطارية، وسيب شاشة النقل مفتوحة في الملفات الكبيرة.",
                    "OPPO/ColorOS may kill background apps. Allow Sharek to run in background, exempt it from battery saving, and keep the transfer screen open for big files.",
                ),
                color = Muted,
            )
            Button(onClick = {
                val pm = context.getSystemService(PowerManager::class.java)
                if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:${context.packageName}"))
                    )
                }
            }) { Text(vm.t("استثني شارِك من توفير البطارية", "Exempt Sharek from battery saving")) }
            OutlinedButton(onClick = { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
                Text(vm.t("اسمح بالإشعارات أثناء النقل", "Allow transfer notifications"))
            }
        }
        InfoCard {
            Text(vm.t("الأمان والصلاحيات", "Security & permissions"), fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(
                vm.t(
                    "كل جلسة لها كود سري في QR، ومحدش على الشبكة يقدر يوصل من غيره. الاستلام بيحتاج تأكيدك دايمًا. النقل على الشبكة المحلية من غير تشفير، فما تبعتش ملفات حساسة على واي فاي عام. الكاميرا للمسح بس، ومفيش صلاحية ملفات عامة: الاختيار من منتقي النظام والحفظ في التنزيلات/Sharek.",
                    "Each session has a secret code in the QR; nobody on the network gets in without it. Receiving always needs your confirmation. Local transfer is unencrypted, so avoid sensitive files on public Wi-Fi. Camera is scan-only, and there's no broad storage permission: picking via system picker, saving to Downloads/Sharek.",
                ),
                color = Muted,
            )
        }
    }
}
