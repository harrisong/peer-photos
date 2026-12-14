package app.peerphotos

import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File

@Composable fun VideoOriginalView(file: File, active: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val view = remember(file.absolutePath) { VideoView(context).apply {
        setVideoURI(Uri.fromFile(file))
        setMediaController(MediaController(context).also { it.setAnchorView(this) })
        setOnPreparedListener { seekTo(1) }
    } }
    LaunchedEffect(active) { if (!active) view.pause() }
    DisposableEffect(view) { onDispose { view.stopPlayback() } }
    AndroidView(factory = { view }, modifier = modifier)
}
