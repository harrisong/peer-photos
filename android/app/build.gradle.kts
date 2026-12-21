plugins {
    id("com.android.application")
    kotlin("android")
    kotlin("plugin.serialization")
    id("org.jetbrains.kotlin.plugin.compose")
}
val installNetworking by tasks.registering(Exec::class) {
    workingDir(rootProject.file("network"))
    inputs.files(rootProject.file("network/package.json"), rootProject.file("network/package-lock.json"))
    outputs.dir(rootProject.file("network/node_modules"))
    commandLine("npm", "ci")
}
val buildNetworking by tasks.registering(Exec::class) {
    dependsOn(installNetworking)
    workingDir(rootProject.file("network"))
    inputs.files(rootProject.fileTree("network/src"), rootProject.file("network/build.mjs"), rootProject.file("network/licenses.mjs"), rootProject.file("network/package-lock.json"), rootProject.fileTree("licenses"), rootProject.file("LICENSE"))
    outputs.dir(rootProject.file("network/dist"))
    commandLine("npm", "run", "build")
}
val bundleNetworking by tasks.registering(Copy::class) {
    dependsOn(buildNetworking)
    from(rootProject.file("network/dist")); into(layout.buildDirectory.dir("generated/network-assets/trystero"))
}
android {
    namespace = "app.peerphotos"
    compileSdk = 35
    defaultConfig {
        applicationId = "app.peerphotos"
        minSdk = 26
        targetSdk = 35
        versionCode = 9
        versionName = "0.9.0"
        buildConfigField("boolean", "GITHUB_UPDATES", "false")
        manifestPlaceholders["githubBuild"] = providers.environmentVariable("GITHUB_RUN_NUMBER").orNull?.toIntOrNull() ?: 0
        manifestPlaceholders["appLabel"] = "PeerPhotos"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    sourceSets.getByName("androidTest").assets.srcDir(rootProject.file("protocol/fixtures"))
    sourceSets.getByName("main").assets.srcDir(rootProject.file("assets/semantic"))
    sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/network-assets"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    signingConfigs {
        getByName("debug") {
            providers.environmentVariable("PEERPHOTOS_DEBUG_KEYSTORE").orNull?.let { path ->
                storeFile = file(path)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }
    buildTypes {
        release { isMinifyEnabled = false }
        debug { buildConfigField("boolean", "GITHUB_UPDATES", "true") }
        create("syncTest") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".synctest"
            versionNameSuffix = "-synctest"
            manifestPlaceholders["appLabel"] = "PeerPhotos Sync Test"
            matchingFallbacks += listOf("debug")
        }
    }
}
tasks.named("preBuild") { dependsOn(bundleNetworking) }
dependencies {
    implementation(project(":core"))
    implementation("com.google.mediapipe:tasks-vision:0.10.32")
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    implementation("org.maplibre.gl:android-sdk:12.3.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.04.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
