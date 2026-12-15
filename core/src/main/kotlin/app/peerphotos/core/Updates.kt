package app.peerphotos.core

import kotlinx.serialization.Serializable

@Serializable data class UpdateIndex(val format: Int = 1, val artifacts: List<UpdateArtifact>)
@Serializable data class UpdateArtifact(
    val packageName: String, val versionCode: Long, val versionName: String,
    val buildNumber: Long, val fileName: String, val sha256: String, val size: Long,
) {
    fun validate() {
        require(packageName in setOf("app.peerphotos", "app.peerphotos.synctest"))
        require(fileName == if (packageName.endsWith(".synctest")) "PeerPhotos-Sync-Test.apk" else "PeerPhotos.apk")
        require(versionCode > 0 && buildNumber >= 0 && versionName.length in 1..80)
        require(size in 1..300L * 1024 * 1024); requireHash(sha256)
    }
}
@Serializable data class AppUpdate(val tag: String, val artifact: UpdateArtifact) {
    fun validate() { require(tag == "android-build-${artifact.buildNumber}"); artifact.validate() }
    val url get() = "https://github.com/harrisong/peer-photos/releases/download/$tag/${artifact.fileName}"
}
data class AppIdentity(val packageName: String, val versionCode: Long, val buildNumber: Long, val signers: Set<String>, val minSdk: Int)
object UpdatePolicy {
    fun isNewer(update: UpdateArtifact, installed: AppIdentity): Boolean = update.packageName == installed.packageName &&
        (update.versionCode > installed.versionCode || (update.versionCode == installed.versionCode && update.buildNumber > installed.buildNumber))
    fun verify(update: AppUpdate, archive: AppIdentity, installed: AppIdentity, sdk: Int) {
        update.validate()
        require(isNewer(update.artifact, installed)) { "This update is already installed or older" }
        require(archive.packageName == installed.packageName && archive.packageName == update.artifact.packageName) { "The update belongs to a different app" }
        require(archive.versionCode == update.artifact.versionCode && archive.buildNumber == update.artifact.buildNumber) { "APK version does not match the release manifest" }
        require(archive.signers.isNotEmpty() && archive.signers == installed.signers) { "The update uses a different signing key" }
        require(archive.minSdk <= sdk) { "This update needs a newer Android version" }
    }
}
