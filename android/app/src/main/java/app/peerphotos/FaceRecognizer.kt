package app.peerphotos

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Base64
import androidx.exifinterface.media.ExifInterface
import app.peerphotos.core.*
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

class FaceRecognizer(context: Context) {
    private val runtime = TrysteroRuntime(context)
    fun start() = runtime.resume()
    fun stop() = runtime.close()
    fun describe(file: File, box: FaceBox): String? {
        val crop = faceCrop(file, box) ?: return null
        val id = newId(); val reply = CompletableFuture<String>()
        runtime.attach(id) { event -> when (event["type"]?.jsonPrimitive?.content) {
            "face-embedding" -> {
                val encoded = event["embedding"]?.jsonPrimitive?.content
                if (event["model"]?.jsonPrimitive?.content == FACE_EMBEDDING_MODEL && People.embedding(encoded) != null) reply.complete(encoded!!)
                else reply.completeExceptionally(IOException("Invalid face matching result"))
            }
            "error" -> reply.completeExceptionally(IOException(event["message"]?.jsonPrimitive?.content ?: "Face matching unavailable"))
        } }
        try {
            runtime.command(buildJsonObject { put("type", "embed-face"); put("id", id); put("data", Base64.encodeToString(crop, Base64.NO_WRAP)) })
            return reply.get(90, TimeUnit.SECONDS)
        } finally { runtime.detach(id) }
    }
}

fun faceCrop(file: File, box: FaceBox): ByteArray? {
    if (!box.valid()) return null
    var source: Bitmap? = null; var upright: Bitmap? = null; var crop: Bitmap? = null; var scaled: Bitmap? = null
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth < 1 || bounds.outHeight < 1) return null
        var sample = 1; while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
        source = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val exif = runCatching { ExifInterface(file) }.getOrNull()
        val matrix = Matrix().apply { if (exif?.isFlipped == true) postScale(-1f, 1f); postRotate((exif?.rotationDegrees ?: 0).toFloat()) }
        upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        val left = ((box.x - box.width * 0.1) * upright.width).toInt().coerceIn(0, upright.width - 1)
        val top = ((box.y - box.height * 0.1) * upright.height).toInt().coerceIn(0, upright.height - 1)
        val right = ((box.x + box.width * 1.1) * upright.width).toInt().coerceIn(left + 1, upright.width)
        val bottom = ((box.y + box.height * 1.1) * upright.height).toInt().coerceIn(top + 1, upright.height)
        if (right - left < 24 || bottom - top < 24) return null
        crop = Bitmap.createBitmap(upright, left, top, right - left, bottom - top)
        val ratio = minOf(1.0, 192.0 / maxOf(crop.width, crop.height))
        scaled = Bitmap.createScaledBitmap(crop, maxOf(24, (crop.width * ratio).toInt()), maxOf(24, (crop.height * ratio).toInt()), true)
        return ByteArrayOutputStream().use { output -> scaled.compress(Bitmap.CompressFormat.JPEG, 90, output); output.toByteArray().takeIf { it.size <= 65536 } }
    } finally { listOfNotNull(source, upright, crop, scaled).distinct().forEach { it.recycle() } }
}
