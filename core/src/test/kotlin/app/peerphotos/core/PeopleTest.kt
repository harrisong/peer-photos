package app.peerphotos.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.test.*

class PeopleTest {
    private fun vector(value: Float) = Base64.getEncoder().encodeToString(ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(128) { putFloat(value) } }.array())
    private fun photo(id: String, faces: Int = 1) = Photo(PhotoInfo(id, "person.jpg", "image/jpeg", 100, 100, 3, 1700000000000), 1, insights = MediaInsights(faces = List(faces) { FaceBox(it * 0.3, 0.1, 0.2, 0.2) }))
    @Test fun `automatic groups reject ambiguous matches and malformed vectors`() {
        val a = People.embedding(vector(0.1f))!!; val b = People.embedding(vector(0.11f))!!
        assertEquals("person-a", People.bestMatch(a, mapOf("person-a" to listOf(a))))
        assertNull(People.bestMatch(People.embedding(vector(0.105f))!!, mapOf("person-a" to listOf(a), "person-b" to listOf(b))))
        assertNull(People.bestMatch(a, mapOf("person-a" to listOf(a)), setOf("person-a")))
        assertNull(People.embedding(vector(Float.NaN))); assertNull(People.embedding(vector(0f))); assertNull(People.embedding("invalid"))
    }
    @Test fun `names and corrections win over late matching and deleted generations`() {
        val a = "a".repeat(64); val b = "b".repeat(64)
        var catalog = Catalog(photos = mapOf(a to photo(a), b to photo(b)))
        catalog = People.prepare(catalog, a); val first = catalog.photos[a]!!.faceIndex!!
        catalog = People.apply(catalog, a, first.generation, mapOf(first.faces[0].id to vector(0.1f)))
        val person = catalog.photos[a]!!.faceIndex!!.faces[0].personId
        catalog = People.rename(catalog, person, "Casey")
        catalog = People.prepare(catalog, b); val second = catalog.photos[b]!!.faceIndex!!
        catalog = People.apply(catalog, b, second.generation, mapOf(second.faces[0].id to vector(0.11f)))
        assertEquals(person, catalog.photos[b]!!.faceIndex!!.faces[0].personId)
        catalog = People.assign(catalog, b, second.faces[0].id, null, "Robin")
        val corrected = catalog.photos[b]!!.faceIndex!!.faces[0].personId
        catalog = People.retry(catalog, b); val retry = catalog.photos[b]!!.faceIndex!!
        catalog = People.apply(catalog, b, retry.generation, mapOf(second.faces[0].id to vector(0.1f)))
        assertEquals(corrected, catalog.photos[b]!!.faceIndex!!.faces[0].personId)
        catalog = People.merge(catalog, corrected, person)
        assertEquals(person, catalog.photos[b]!!.faceIndex!!.faces[0].personId)
        val removed = catalog.copy(photos = catalog.photos - b)
        assertEquals(removed, People.apply(removed, b, retry.generation, mapOf(second.faces[0].id to vector(0.1f))))
        assertEquals("Casey", catalog.people[person]?.name)
    }
    @Test fun `existing automatic duplicates consolidate across photos`() {
        var catalog = Catalog(photos = mapOf("a" to photo("a"), "b" to photo("b")))
        for (id in listOf("a", "b")) {
            catalog = People.prepare(catalog, id)
            val p = catalog.photos.getValue(id); val index = p.faceIndex!!
            catalog = catalog.copy(photos = catalog.photos + (id to p.copy(faceIndex = index.copy(status = "ready", faces = index.faces.map { it.copy(embedding = vector(0.1f)) }))))
        }
        assertEquals(2, catalog.people.size)
        assertEquals(1, People.consolidateDuplicates(catalog).people.size)
    }
    @Test fun `distinct faces in one photo are not automatically collapsed`() {
        val id = "a".repeat(64); val prepared = People.prepare(Catalog(photos = mapOf(id to photo(id, 2))), id)
        val index = prepared.photos[id]!!.faceIndex!!
        val result = People.apply(prepared, id, index.generation, index.faces.associate { it.id to vector(0.1f) })
        assertEquals(2, result.photos[id]!!.faceIndex!!.faces.map { it.personId }.distinct().size)
        val renamed = People.rename(prepared, index.faces[0].personId, "Named before matching")
        val after = People.apply(renamed, id, index.generation, index.faces.associate { it.id to vector(0.1f) })
        assertEquals("Named before matching", after.people[after.photos[id]!!.faceIndex!!.faces[0].personId]?.name)
    }
    @Test fun `merging pending groups protects both sides from late matching`() {
        var catalog = Catalog(photos = listOf("a", "b", "c").associateWith { photo(it) })
        catalog = People.prepare(catalog, "c"); val reference = catalog.photos["c"]!!.faceIndex!!
        catalog = People.apply(catalog, "c", reference.generation, mapOf(reference.faces[0].id to vector(0.1f)))
        catalog = People.prepare(People.prepare(catalog, "a"), "b")
        val a = catalog.photos["a"]!!.faceIndex!!; val b = catalog.photos["b"]!!.faceIndex!!; val target = b.faces[0].personId
        catalog = People.merge(catalog, a.faces[0].personId, target)
        for ((id, index) in listOf("a" to a, "b" to b)) catalog = People.apply(catalog, id, index.generation, mapOf(index.faces[0].id to vector(0.1f)))
        assertEquals(target, catalog.photos["a"]!!.faceIndex!!.faces[0].personId)
        assertEquals(target, catalog.photos["b"]!!.faceIndex!!.faces[0].personId)
    }
}
