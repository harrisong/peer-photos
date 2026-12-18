package app.peerphotos

import android.net.Uri
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

@Composable fun VideoOriginalView(uri: Uri, active: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    key(uri) {
        val view = remember { VideoView(context).apply {
            setMediaController(MediaController(context))
            setVideoURI(uri)
        } }
        AndroidView(factory = { view }, modifier = modifier)
        LaunchedEffect(active) {
            if (active) view.start() else view.pause()
        }
        DisposableEffect(view) { onDispose { view.stopPlayback() } }
    }
}
