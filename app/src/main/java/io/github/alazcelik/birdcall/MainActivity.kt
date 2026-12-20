package io.github.alazcelik.birdcall

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import io.github.alazcelik.birdcall.ui.AppNavigation
import io.github.alazcelik.birdcall.ui.theme.BirdCallTheme

class MainActivity : ComponentActivity() {
    /** Record to open, e.g. after tapping a threatened-species alert. */
    private val pendingEntry = mutableStateOf<Long?>(null)
    /** Box capture to open, after tapping a box alert. */
    private val pendingBoxCapture = mutableStateOf<Long?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            pendingEntry.value = entryFrom(intent)
            pendingBoxCapture.value = boxCaptureFrom(intent)
        }
        setContent {
            BirdCallTheme {
                AppNavigation(
                    pendingEntry = pendingEntry.value, onPendingHandled = { pendingEntry.value = null },
                    pendingBoxCapture = pendingBoxCapture.value, onPendingBoxHandled = { pendingBoxCapture.value = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        entryFrom(intent)?.let { pendingEntry.value = it }
        boxCaptureFrom(intent)?.let { pendingBoxCapture.value = it }
    }

    private fun entryFrom(intent: Intent?): Long? =
        intent?.getLongExtra(EXTRA_ENTRY, -1L)?.takeIf { it > 0 }

    private fun boxCaptureFrom(intent: Intent?): Long? =
        intent?.getLongExtra(EXTRA_BOX_CAPTURE, -1L)?.takeIf { it > 0 }

    companion object {
        const val EXTRA_ENTRY = "entry"
        const val EXTRA_BOX_CAPTURE = "box_capture"
    }
}
