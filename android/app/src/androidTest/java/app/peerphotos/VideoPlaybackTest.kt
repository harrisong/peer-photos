package app.peerphotos

import android.Manifest
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.VideoView
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Rule
import org.junit.Test

class VideoPlaybackTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun activeVideoAdvancesAndInactiveVideoPauses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val clip = File.createTempFile("playback", ".mp4", context.cacheDir)
        try {
            instrumentation.context.assets.open("viewer-playback.mp4").use { input ->
                clip.outputStream().use(input::copyTo)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val active = mutableStateOf(true)
                scenario.onActivity { activity -> activity.setContent {
                    VideoOriginalView(Uri.fromFile(clip), active.value, Modifier.fillMaxSize())
                } }
                fun awaitPlayer(condition: (VideoView) -> Boolean) {
                    compose.waitUntil(timeoutMillis = 15_000) {
                        var matches = false
                        scenario.onActivity { matches = findPlayer(it.window.decorView)?.let(condition) == true }
                        matches
                    }
                }
                awaitPlayer { it.isPlaying && it.currentPosition > 100 }
                compose.runOnIdle { active.value = false }
                awaitPlayer { !it.isPlaying }
                compose.runOnIdle { active.value = true }
                awaitPlayer { it.isPlaying && it.currentPosition > 500 }
            }
        } finally { clip.delete() }
    }

    private fun findPlayer(view: View): VideoView? = when (view) {
        is VideoView -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { findPlayer(view.getChildAt(it)) }
        else -> null
    }
}
