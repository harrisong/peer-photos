package app.peerphotos.core

import kotlinx.serialization.Serializable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.math.sqrt

const val FACE_EMBEDDING_MODEL = "faceapi-128-v1"
@Serializable data class Person(val id: String, val name: String = "", val createdAt: Long = System.currentTimeMillis())
@Serializable data class IndexedFace(val id: String, val box: FaceBox, val personId: String, val embedding: String? = null, val manual: Boolean = false)
@Serializable data class FaceIndex(val generation: String = newId(), val model: String = FACE_EMBEDDING_MODEL, val faces: List<IndexedFace>, val status: String = "pending", val error: String? = null)

/** Local, user-correctable identity groups. Never included in shared inventories. */
object People {
    fun embedding(encoded: String?): DoubleArray? = runCatching {
        require(encoded?.length == 684)
        val bytes = Base64.getDecoder().decode(encoded); require(bytes.size == 512)
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        DoubleArray(128) { buffer.float.toDouble() }.also { vector -> require(vector.all { it.isFinite() && kotlin.math.abs(it) <= 2 } && vector.sumOf { it * it } in 0.01..64.0) }
    }.getOrNull()
    private fun distance(a: DoubleArray, b: DoubleArray) = sqrt(a.indices.sumOf { (a[it] - b[it]) * (a[it] - b[it]) })
    fun bestMatch(vector: DoubleArray, samples: Map<String, List<DoubleArray>>, excluded: Set<String> = emptySet()): String? {
        val ranked = samples.filterKeys { it !in excluded }.mapNotNull { (id, examples) ->
            examples.take(8).map { distance(vector, it) }.sorted().take(3).takeIf { it.isNotEmpty() }?.let { id to (it.first() + it.average()) / 2 }
        }.sortedWith(compareBy<Pair<String, Double>> { it.second }.thenBy { it.first })
        val best = ranked.firstOrNull() ?: return null
        return best.first.takeIf { best.second <= 0.50 && (ranked.size == 1 || ranked[1].second - best.second >= 0.06) }
    }
    fun prepare(catalog: Catalog, photoId: String): Catalog {
        val photo = catalog.photos[photoId] ?: return catalog
        if (photo.faceIndex != null || photo.trashedAt != null) return catalog
        val faces = photo.insights?.faces.orEmpty().filter { it.valid() }.take(32).map { IndexedFace(newId(), it, newId()) }
        if (faces.isEmpty()) return catalog
        return catalog.copy(people = catalog.people + faces.associate { it.personId to Person(it.personId) }, photos = catalog.photos + (photoId to photo.copy(faceIndex = FaceIndex(faces = faces))))
    }
    fun apply(catalog: Catalog, photoId: String, generation: String, descriptors: Map<String, String?>, error: String? = null): Catalog {
        val photo = catalog.photos[photoId] ?: return catalog; val index = photo.faceIndex ?: return catalog
        if (index.generation != generation || index.model != FACE_EMBEDDING_MODEL || index.status != "pending" || photo.trashedAt != null) return catalog
        val samples = mutableMapOf<String, MutableList<DoubleArray>>()
        catalog.photos.values.filter { it.info.id != photoId && it.trashedAt == null && it.faceIndex?.model == FACE_EMBEDDING_MODEL }.flatMap { it.faceIndex!!.faces }
            .sortedWith(compareByDescending<IndexedFace> { it.manual }.thenBy { it.id }).forEach { face ->
                if (face.personId in catalog.people) embedding(face.embedding)?.let { vector -> samples.getOrPut(face.personId) { mutableListOf() }.let { if (it.size < 8) it.add(vector) } }
            }
        val used = index.faces.filter { it.manual || it.embedding != null }.map { it.personId }.toMutableSet()
        val faces = index.faces.map { face ->
            val encoded = descriptors[face.id] ?: face.embedding
            val vector = embedding(encoded)
            val person = if (face.manual || face.embedding != null || vector == null) face.personId else bestMatch(vector, samples, used) ?: face.personId
            used.add(person)
            face.copy(embedding = encoded.takeIf { vector != null }, personId = person)
        }
        return prune(catalog.copy(photos = catalog.photos + (photoId to photo.copy(faceIndex = index.copy(faces = faces, status = if (error == null) "ready" else "error", error = error?.limited(300))))))
    }
    fun consolidateDuplicates(catalog: Catalog): Catalog {
        val groups = catalog.photos.values.flatMap { photo -> photo.faceIndex?.faces.orEmpty().map { photo to it } }.groupBy { it.second.personId }
        val samples = mutableMapOf<String, List<DoubleArray>>()
        val updated = catalog.photos.toMutableMap()
        for ((id, rows) in groups.entries.sortedWith(compareByDescending<Map.Entry<String, List<Pair<Photo, IndexedFace>>>> { it.value.size }.thenBy { it.key })) {
            if (!catalog.people[id]?.name.isNullOrEmpty() || rows.any { it.second.manual }) continue
            val vectors = rows.sortedBy { it.second.id }.asSequence().filter { (photo, _) -> photo.trashedAt == null && photo.faceIndex?.model == FACE_EMBEDDING_MODEL && photo.faceIndex.status == "ready" }
                .mapNotNull { embedding(it.second.embedding) }.toList()
            if (vectors.isEmpty()) continue
            if (vectors.size == rows.size) {
                val excluded = rows.flatMap { updated.getValue(it.first.info.id).faceIndex!!.faces }.map { it.personId }.toSet()
                val match = bestMatch(vectors.first(), samples, excluded)
                if (match != null && vectors.drop(1).all { bestMatch(it, samples, excluded) == match }) {
                    for ((original, face) in rows) {
                        val photo = updated.getValue(original.info.id)
                        val index = requireNotNull(photo.faceIndex)
                        updated[photo.info.id] = photo.copy(faceIndex = index.copy(faces = index.faces.map { if (it.id == face.id) it.copy(personId = match) else it }))
                    }
                    continue
                }
            }
            samples[id] = vectors.take(8)
        }
        return prune(catalog.copy(photos = updated))
    }
    fun rename(catalog: Catalog, personId: String, name: String): Catalog {
        val person = requireNotNull(catalog.people[personId]) { "Person no longer exists" }; require(name.trim().isNotEmpty()) { "Enter a name" }
        return catalog.copy(people = catalog.people + (personId to person.copy(name = name.trim().limited(80))), photos = catalog.photos.mapValues { (_, photo) ->
            photo.copy(faceIndex = photo.faceIndex?.let { index -> index.copy(faces = index.faces.map { if (it.personId == personId) it.copy(manual = true) else it }) })
        })
    }
    fun assign(catalog: Catalog, photoId: String, faceId: String, personId: String?, name: String = ""): Catalog {
        val photo = requireNotNull(catalog.photos[photoId]) { "Photo no longer exists" }; val index = requireNotNull(photo.faceIndex)
        require(index.faces.any { it.id == faceId }) { "Face no longer exists" }
        val target = personId?.let { requireNotNull(catalog.people[it]) { "Person no longer exists" } } ?: Person(newId(), name.trim().limited(80))
        return prune(catalog.copy(people = catalog.people + (target.id to target), photos = catalog.photos + (photoId to photo.copy(faceIndex = index.copy(faces = index.faces.map { if (it.id == faceId) it.copy(personId = target.id, manual = true) else it })))))
    }
    fun merge(catalog: Catalog, source: String, target: String): Catalog {
        require(source != target && source in catalog.people && target in catalog.people)
        return catalog.copy(people = catalog.people - source, photos = catalog.photos.mapValues { (_, photo) -> photo.copy(faceIndex = photo.faceIndex?.let { index -> index.copy(faces = index.faces.map { if (it.personId == source || it.personId == target) it.copy(personId = target, manual = true) else it }) }) })
    }
    fun retry(catalog: Catalog, photoId: String): Catalog {
        val photo = catalog.photos[photoId] ?: return catalog; val index = photo.faceIndex ?: return prepare(catalog, photoId)
        return catalog.copy(photos = catalog.photos + (photoId to photo.copy(faceIndex = index.copy(generation = newId(), status = "pending", error = null))))
    }
    fun prune(catalog: Catalog): Catalog {
        val used = catalog.photos.values.flatMap { it.faceIndex?.faces.orEmpty() }.map { it.personId }.toSet()
        return catalog.copy(people = catalog.people.filterValues { it.name.isNotBlank() || it.id in used })
    }
}
