package app.peerphotos

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import app.peerphotos.core.Photo
import app.peerphotos.core.FaceBox
import coil.compose.rememberAsyncImagePainter

@Composable fun FaceOriginalView(photo: Photo, library: Library, modifier: Modifier = Modifier) {
    ZoomImage(library.original(photo.info.id), photo.info.caption.ifBlank { photo.info.fileName }, modifier, photo.insights?.faces.orEmpty())
}

@Composable fun ZoomImage(source: Any, description: String, modifier: Modifier, faces: List<FaceBox> = emptyList()) {
    val painter = rememberAsyncImagePainter(source)
    var scale by remember(source) { mutableFloatStateOf(1f) }
    var x by remember(source) { mutableFloatStateOf(0f) }; var y by remember(source) { mutableFloatStateOf(0f) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val transform = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 5f)
        x = if (scale == 1f) 0f else (x + pan.x).coerceIn(-size.width * (scale - 1) / 2, size.width * (scale - 1) / 2)
        y = if (scale == 1f) 0f else (y + pan.y).coerceIn(-size.height * (scale - 1) / 2, size.height * (scale - 1) / 2)
    }
    Box(modifier.onSizeChanged { size = it }.transformable(state = transform, canPan = { scale > 1f })
        .graphicsLayer { scaleX = scale; scaleY = scale; translationX = x; translationY = y }) {
        Image(painter, description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Canvas(Modifier.fillMaxSize()) {
            val original = painter.intrinsicSize
            if (original.width.isFinite() && original.height.isFinite() && original.width > 0 && original.height > 0) {
                val fit = minOf(size.width / original.width, size.height / original.height)
                val width = original.width * fit; val height = original.height * fit; val left = (size.width - width) / 2; val top = (size.height - height) / 2
                for (face in faces) drawRect(Color(0xFF7CF9BE), Offset(left + (face.x * width).toFloat(), top + (face.y * height).toFloat()), Size((face.width * width).toFloat(), (face.height * height).toFloat()), style = Stroke(2.dp.toPx()))
            }
        }
    }
}
