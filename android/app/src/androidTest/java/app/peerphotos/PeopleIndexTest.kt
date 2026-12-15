package app.peerphotos

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.peerphotos.core.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PeopleIndexTest {
    @Test fun bundledRecognitionGroupsFacesAndKeepsNamesAfterReopening() {
        val instrumentation = InstrumentationRegistry.getInstrumentation(); val context = instrumentation.targetContext
        val directory = File(context.cacheDir, "people-test-${newId()}"); val library = Library(context, File(directory, "vault"))
        val recognizer = FaceRecognizer(context); recognizer.start()
        try {
            val ids = mutableListOf<String>()
            for (name in listOf("face-gps.jpg", "face-gps-rotated.jpg", "other-face.jpg")) {
                val bytes = instrumentation.context.assets.open(name).use { it.readBytes() }; val id = Crypto.hash(bytes); ids.add(id)
                library.savePhoto(PhotoInfo(id, name, "image/jpeg", 512, 512, bytes.size, 1700000000000), bytes, library.state.value.device)
                val insights = analyzeImage(library.original(id)); assertTrue(insights.faces.isNotEmpty())
                library.changePhoto(id) { it.copy(insights = insights) }; library.prepareFaces(id)
                val index = library.state.value.photos[id]!!.faceIndex!!
                val descriptors = index.faces.associate { it.id to recognizer.describe(library.original(id), it.box) }
                assertTrue(descriptors.values.all { People.embedding(it) != null })
                library.applyFaceEmbeddings(id, index.generation, descriptors, null)
            }
            val first = library.state.value.photos[ids[0]]!!.faceIndex!!.faces[0]
            val second = library.state.value.photos[ids[1]]!!.faceIndex!!.faces[0]
            assertEquals(first.personId, second.personId)
            assertNotEquals(first.personId, library.state.value.photos[ids[2]]!!.faceIndex!!.faces[0].personId)
            library.renamePerson(first.personId, "Casey")
            val reopened = Library(context, File(directory, "vault")); assertEquals("Casey", reopened.state.value.people[first.personId]?.name)
            library.assignFace(ids[1], second.id, null, "Robin")
            assertNotEquals(first.personId, library.state.value.photos[ids[1]]!!.faceIndex!!.faces[0].personId)
        } finally { recognizer.stop(); directory.deleteRecursively() }
    }
}
