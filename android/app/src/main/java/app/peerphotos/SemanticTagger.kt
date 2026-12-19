package app.peerphotos

import android.content.Context
import android.graphics.BitmapFactory
import android.location.Location
import app.peerphotos.core.GeoPoint
import app.peerphotos.core.SemanticTags
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.Closeable
import java.io.File
import java.util.Locale
import kotlin.math.floor

internal class SemanticTagger(private val context: Context) : Closeable {
    private var detector: ObjectDetector? = null
    private data class City(val lat: Double, val lon: Double, val name: String, val country: String)
    private val cities by lazy {
        context.assets.open("cities.tsv").bufferedReader().useLines { lines -> lines.mapNotNull { line ->
            val parts = line.split('\t'); if (parts.size != 4) return@mapNotNull null
            City(parts[0].toDouble(), parts[1].toDouble(), parts[2], parts[3])
        }.groupBy { floor(it.lat).toInt() } }
    }
    private fun nearbyCity(point: GeoPoint): String? {
        val band = floor(point.latitude).toInt(); val result = FloatArray(1)
        var nearest = 25000f; var match: City? = null
        for (key in band - 1..band + 1) for (city in cities[key].orEmpty()) {
            Location.distanceBetween(point.latitude, point.longitude, city.lat, city.lon, result)
            if (result[0] < nearest) { nearest = result[0]; match = city }
        }
        return match?.let { "${it.name}, ${Locale.Builder().setRegion(it.country).build().displayCountry}" }
    }
    fun analyze(file: File, point: GeoPoint?): SemanticTags {
        val model = detector ?: ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("objects.tflite").build())
            .setScoreThreshold(0.45f).setMaxResults(12).build()).also { detector = it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1; while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888 }))
        try {
            val image = BitmapImageBuilder(bitmap).build()
            try {
                val labels = model.detect(image).detections().flatMap { it.categories() }.map { it.categoryName() }.filter { it.isNotBlank() && it != "???" }.distinct()
                return SemanticTags(labels, point?.let(::nearbyCity))
            } finally { image.close() }
        } finally { if (!bitmap.isRecycled) bitmap.recycle() }
    }
    override fun close() { detector?.close() }
}
