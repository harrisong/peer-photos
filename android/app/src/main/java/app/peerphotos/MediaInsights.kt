package app.peerphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.PointF
import android.media.FaceDetector
import androidx.exifinterface.media.ExifInterface
import app.peerphotos.core.*
import java.io.File
import kotlinx.coroutines.*

// Version 2 records the offline city lookup, including when no city was in range.
private const val CITY_LOOKUP_VERSION = 2

/** One bounded on-device analysis at a time; originals and shared metadata are untouched. */
class InsightIndexer(private val context: Context, private val library: Library, private val recognizer: FaceRecognizer) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Synchronized fun start() {
        if (job != null) return
        recognizer.start()
        job = scope.launch {
            val tagger = SemanticTagger(context)
            val failedTags = mutableSetOf<String>()
            try {
                library.state.collect { catalog ->
                    for (photo in catalog.photos.values) {
                        ensureActive()
                        if (photo.info.isVideo || photo.trashedAt != null || !library.hasPhoto(photo.info.id)) continue
                        try {
                            val previous = photo.insights
                            if (previous == null || (previous.version < CITY_LOOKUP_VERSION && previous.location != null)) {
                                val insights = previous ?: analyzeImage(library.original(photo.info.id))
                                val city = insights.location?.takeIf { it.valid() }?.let { photo.semanticTags?.nearbyCity ?: tagger.nearbyCity(it) }
                                val indexed = insights.copy(version = CITY_LOOKUP_VERSION, nearbyCity = city)
                                library.changePhoto(photo.info.id) { current -> if (current.insights == previous) current.copy(insights = indexed) else current }
                            }
                            val current = library.state.value.photos[photo.info.id] ?: continue
                            if (current.insights?.faces?.isNotEmpty() == true && current.faceIndex == null) library.prepareFaces(photo.info.id)
                            val index = library.state.value.photos[photo.info.id]?.faceIndex
                            if (index?.model == FACE_EMBEDDING_MODEL && index.status == "pending") {
                                val descriptors = mutableMapOf<String, String?>(); var failure: String? = null
                                for (face in index.faces) {
                                    ensureActive()
                                    if (face.embedding != null) continue
                                    try { descriptors[face.id] = recognizer.describe(library.original(photo.info.id), face.box) }
                                    catch (error: Exception) { ensureActive(); failure = "Face matching unavailable. Retry when the app model is ready."; break }
                                }
                                ensureActive(); library.applyFaceEmbeddings(photo.info.id, index.generation, descriptors, failure)
                            }
                            if (current.semanticTags == null && photo.info.id !in failedTags) {
                                try {
                                    val tags = tagger.analyze(library.thumbnail(photo.info.id))
                                    ensureActive(); library.changePhoto(photo.info.id) { if (it.semanticTags == null && it.trashedAt == null) it.copy(semanticTags = tags) else it }
                                } catch (e: Exception) { ensureActive(); failedTags.add(photo.info.id) }
                            }
                        } catch (error: Exception) { if (error is CancellationException) throw error; delay(1000) }
                        yield()
                    }
                }
            } finally { tagger.close() }
        }
    }
    @Synchronized fun stop() { job?.cancel(); job = null; recognizer.stop() }
}

fun analyzeImage(file: File): MediaInsights {
    val exif = runCatching { ExifInterface(file) }.getOrNull()
    val location = runCatching { exif?.latLong?.let { coordinates -> GeoPoint(coordinates[0], coordinates[1], exif.getAltitude(Double.NaN).takeIf { it.isFinite() }) }?.takeIf { it.valid() } }.getOrNull()
    var source: Bitmap? = null; var upright: Bitmap? = null; var scaled: Bitmap? = null; var rgb: Bitmap? = null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Face detection is unavailable for this image format" }
        var sample = 1; while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        source = requireNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }))
        val matrix = Matrix().apply { if (exif?.isFlipped == true) postScale(-1f, 1f); postRotate((exif?.rotationDegrees ?: 0).toFloat()) }
        upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        val ratio = minOf(1.0, 1000.0 / maxOf(upright.width, upright.height))
        val width = maxOf(2, (upright.width * ratio).toInt() / 2 * 2); val height = maxOf(1, (upright.height * ratio).toInt())
        scaled = Bitmap.createScaledBitmap(upright, width, height, true); rgb = scaled.copy(Bitmap.Config.RGB_565, false)
        val faces = arrayOfNulls<FaceDetector.Face>(32); val count = FaceDetector(width, height, faces.size).findFaces(rgb, faces)
        val boxes = (0 until count).mapNotNull { index -> faces[index]?.let { face ->
            if (face.confidence() < FaceDetector.Face.CONFIDENCE_THRESHOLD) return@let null
            val center = PointF(); face.getMidPoint(center); val eyes = face.eyesDistance()
            val left = ((center.x - eyes * 1.25) / width).coerceIn(0.0, 1.0); val top = ((center.y - eyes * 1.1) / height).coerceIn(0.0, 1.0)
            val right = ((center.x + eyes * 1.25) / width).coerceIn(left, 1.0); val bottom = ((center.y + eyes * 1.9) / height).coerceIn(top, 1.0)
            FaceBox(left, top, right - left, bottom - top).takeIf { it.valid() }
        } }
        MediaInsights(location = location, faces = boxes)
    } catch (error: Exception) { MediaInsights(location = location, error = error.message ?: "Face detection could not read this image") }
    finally { listOfNotNull(source, upright, scaled, rgb).distinct().forEach { it.recycle() } }
}
