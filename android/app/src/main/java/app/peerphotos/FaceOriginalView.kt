package app.peerphotos

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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
    var translation by remember(source) { mutableStateOf(Offset.Zero) }
    Box(modifier.clipToBounds().pointerInput(source) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var ownsGesture = scale > 1f
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                // Claim a pinch before the parent pager interprets sideways motion as a drag.
                // Keep ownership until the last finger lifts, even after zooming back to fit.
                if (event.changes.count { it.pressed } >= 2) ownsGesture = true
                if (ownsGesture) {
                    val previousCenter = event.calculateCentroid(useCurrent = false)
                    if (previousCenter != Offset.Unspecified) {
                        val nextScale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                        val focus = previousCenter - Offset(size.width / 2f, size.height / 2f)
                        val offset = focus + (translation - focus) * (nextScale / scale) + event.calculatePan()
                        val maxX = size.width * (nextScale - 1f) / 2f
                        val maxY = size.height * (nextScale - 1f) / 2f
                        translation = Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
                        scale = nextScale
                    }
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        }
    }.graphicsLayer { scaleX = scale; scaleY = scale; translationX = translation.x; translationY = translation.y }) {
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
