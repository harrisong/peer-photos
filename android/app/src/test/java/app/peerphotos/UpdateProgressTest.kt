package app.peerphotos

import app.peerphotos.core.AppUpdate
import app.peerphotos.core.UpdateArtifact
import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateProgressTest {
    @Test fun downloadProgressExposesAFractionToTheComposeIndicator() {
        val artifact = UpdateArtifact("app.peerphotos", 9, "0.9.0", 34, "PeerPhotos.apk", "ab".repeat(32), 1024)
        val state = UpdateState(phase = "downloading", update = AppUpdate("android-build-34", artifact))

        assertEquals(0f, state.progress, 0f)
        assertEquals(0.25f, state.copy(downloadedBytes = 256).progress, 0f)
        assertEquals(1f, state.copy(downloadedBytes = 1024).progress, 0f)
    }
}
