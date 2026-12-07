package com.syna.app.ui.next.preview

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge

/**
 * Debug-only gallery for the new UI foundation.
 *
 * Launch:
 *   adb shell am start -n com.syna.app.glass/com.syna.app.ui.next.preview.NextGalleryActivity
 *
 * Optional state extras for screenshots:
 *   --es appearance PURE_PAPER
 *   --es accent AURORA
 *   --ef fontScale 2.0
 *   --ez reducedMotion true
 *
 * FLAG_SECURE is deliberately not set: this is a design gallery and reviewers
 * must be able to capture it. FLAG_KEEP_SCREEN_ON keeps a desk review alive.
 */
class NextGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val appearance = intent.getStringExtra(EXTRA_APPEARANCE)
        val accent = intent.getStringExtra(EXTRA_ACCENT)
        val fontScale = intent.getFloatExtra(EXTRA_FONT_SCALE, 0f).takeIf { it > 0f }
        val reducedMotion = intent.getBooleanExtra(EXTRA_REDUCED_MOTION, false)
        setContent {
            NextGallery(
                initialAppearanceName = appearance,
                initialAccentName = accent,
                initialFontScale = fontScale,
                initialReducedMotion = reducedMotion,
            )
        }
    }

    companion object {
        const val EXTRA_APPEARANCE = "appearance"
        const val EXTRA_ACCENT = "accent"
        const val EXTRA_FONT_SCALE = "fontScale"
        const val EXTRA_REDUCED_MOTION = "reducedMotion"
    }
}
