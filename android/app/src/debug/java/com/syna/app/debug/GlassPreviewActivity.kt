package com.syna.app.debug

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.syna.app.ui.glass.GlassPreviewApp

/**
 * Debug-only, side-by-side installable preview of the Liquid Glass prototype.
 *
 * Launch with:
 *   adb shell am start -n com.syna.app.glass/com.syna.app.debug.GlassPreviewActivity
 */
class GlassPreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The prototype is for review on a desk; keep it awake. FLAG_SECURE is
        // intentionally not set so reviewers can capture screenshots.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            GlassPreviewApp()
        }
    }
}
