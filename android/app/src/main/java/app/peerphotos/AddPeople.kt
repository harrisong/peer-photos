package app.peerphotos

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.peerphotos.core.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable fun AddPeopleDialog(album: Album, dismiss: () -> Unit, share: (String) -> Unit, setup: () -> Unit) {
    val link = remember(album) { Invites.webLink(album) }
    val clipboard = LocalClipboardManager.current
    var showQR by remember { mutableStateOf(false) }
    var qr by remember(link) { mutableStateOf<Bitmap?>(null) }
    var qrError by remember(link) { mutableStateOf(false) }
    LaunchedEffect(link, showQR) { if (showQR) {
        qr = withContext(Dispatchers.Default) { runCatching {
            val matrix = QRCodeWriter().encode(link, BarcodeFormat.QR_CODE, 900, 900, mapOf(EncodeHintType.MARGIN to 4))
            val pixels = IntArray(matrix.width * matrix.height) { if (matrix[it % matrix.width, it / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE }
            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        }.getOrNull() }; qrError = qr == null
    } }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Add people · ${album.state.title}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Send an invitation. They open it and tap Join. Photos sync automatically while your apps are open.")
            if (album.trystero == null && album.webrtc == null && album.relay == null) Button(onClick = setup) { Text("Set up internet sharing") }
            else Text(if (album.trystero != null) "Trystero discovery included ✓" else if (album.webrtc?.localOnly == true) "Offline Wi-Fi connection included ✓" else "Internet connection included ✓", color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = setup) { Text("Edit connection settings") }
            Button(onClick = { share(link) }, modifier = Modifier.fillMaxWidth()) { Text("Share invitation") }
            Row { TextButton(onClick = { clipboard.setText(AnnotatedString(link)) }) { Text("Copy link") }; TextButton(onClick = { showQR = !showQR }) { Text(if (showQR) "Hide QR code" else "Show QR code") } }
            if (showQR) { qr?.let { Image(it.asImageBitmap(), "Album invitation QR code", Modifier.fillMaxWidth().aspectRatio(1f)) }; if (qrError) Text("These connection settings are too large for a QR code. Use Share invitation or Copy link.") }
            Text("People & devices", style = MaterialTheme.typography.titleSmall)
            Text("This device · You")
            album.peers.values.sortedByDescending { it.lastSeen }.forEach { peer -> Text("${peer.name} · Last synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(peer.lastSeen))}", style = MaterialTheme.typography.bodySmall) }
            Text("Anyone with the invitation can join, contribute and invite others.", style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text("Done") } })
}
