package app.peerphotos.core

import kotlinx.serialization.Serializable

/** Derived locally from the original. These fields never become inventory metadata. */
@Serializable data class GeoPoint(val latitude: Double, val longitude: Double, val altitude: Double? = null) {
    fun valid() = latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0 && (altitude == null || altitude.isFinite())
}
@Serializable data class FaceBox(val x: Double, val y: Double, val width: Double, val height: Double) {
    fun valid() = listOf(x, y, width, height).all { it.isFinite() } && x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= 1.000001 && y + height <= 1.000001
}
@Serializable data class MediaInsights(val version: Int = 1, val location: GeoPoint? = null, val faces: List<FaceBox> = emptyList(), val error: String? = null, val nearbyCity: String? = null)

@Serializable data class SemanticTags(val objects: List<String>, val nearbyCity: String? = null)
