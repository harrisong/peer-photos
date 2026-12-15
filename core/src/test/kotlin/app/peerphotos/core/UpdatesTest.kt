package app.peerphotos.core

import kotlin.test.*

class UpdatesTest {
    private val installed = AppIdentity("app.peerphotos", 7, 33, setOf("aa".repeat(32)), 26)
    private val artifact = UpdateArtifact("app.peerphotos", 7, "0.7.0", 34, "PeerPhotos.apk", "ab".repeat(32), 1024)
    @Test fun `uses package version and CI build rather than release timestamp or tag ordering`() {
        assertTrue(UpdatePolicy.isNewer(artifact, installed))
        assertFalse(UpdatePolicy.isNewer(artifact.copy(buildNumber = 33), installed))
        assertFalse(UpdatePolicy.isNewer(artifact.copy(versionCode = 6, buildNumber = 9999), installed))
        assertTrue(UpdatePolicy.isNewer(artifact.copy(versionCode = 8, buildNumber = 1), installed))
        assertFalse(UpdatePolicy.isNewer(artifact.copy(packageName = "app.peerphotos.synctest"), installed))
    }
    @Test fun `verifies installed signing identity and actual APK metadata before installation`() {
        val update = AppUpdate("android-build-34", artifact)
        val apk = installed.copy(buildNumber = 34)
        UpdatePolicy.verify(update, apk, installed, 35)
        for (invalid in listOf(apk.copy(signers = emptySet()), apk.copy(signers = setOf("bb".repeat(32))), apk.copy(packageName = "app.peerphotos.synctest"), apk.copy(versionCode = 8), apk.copy(buildNumber = 35), apk.copy(minSdk = 36))) {
            assertFails { UpdatePolicy.verify(update, invalid, installed, 35) }
        }
        assertFails { UpdatePolicy.verify(update, apk, apk, 35) }
    }
    @Test fun `rejects unsafe paths mismatched variants hashes and unreasonable sizes`() {
        AppUpdate("android-build-34", artifact).validate()
        artifact.copy(packageName = "app.peerphotos.synctest", fileName = "PeerPhotos-Sync-Test.apk").validate()
        for (invalid in listOf(artifact.copy(fileName = "../PeerPhotos.apk"), artifact.copy(packageName = "other.app"), artifact.copy(fileName = "PeerPhotos-Sync-Test.apk"), artifact.copy(size = 0), artifact.copy(size = 301L * 1024 * 1024), artifact.copy(sha256 = "invalid"))) assertFails { invalid.validate() }
        assertFails { AppUpdate("../../latest", artifact).validate() }
        assertFails { AppUpdate("android-build-35", artifact).validate() }
    }
}
