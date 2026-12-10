package com.syna.app.ui

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/**
 * Covers the app until the device screen lock is confirmed.
 *
 * The device credential is the only unlock factor; Syna has no recovery key or
 * server-side password that could bypass the local lock.
 */
@Composable
fun AppLockScreen(
    onUnlocked: () -> Unit,
    onDisableLock: () -> Unit,
) {
    val context = LocalContext.current
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    val visuals = LocalSynaVisuals.current
    val attempts = remember(context) {
        com.syna.app.security.AppLockAttemptStore(context)
    }
    var error by remember { mutableStateOf<String?>(null) }
    var prompted by remember { mutableStateOf(false) }
    var promptUnavailable by remember { mutableStateOf(false) }
    var throttle by remember { mutableStateOf(attempts.load()) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            error = null
            attempts.recordSuccess()
            throttle = com.syna.app.security.AppLockThrottleState()
            onUnlocked()
        } else {
            // A dismissed/cancelled prompt counts as a failed attempt. Android
            // already throttles the credential itself; this adds a cooldown on
            // cancel-and-retry so a short PIN cannot be guessed by repetition.
            throttle = attempts.recordFailure()
            error = if (throttle.isLockedOut(System.currentTimeMillis())) {
                "Too many attempts. Try again in " +
                    com.syna.app.ui.next.state.home.formatLockout(
                        (throttle.remainingMs(System.currentTimeMillis()) / 1000).toInt(),
                    ) + "."
            } else {
                "Syna stays locked until the device screen lock is confirmed."
            }
        }
    }
    val secure = keyguard?.isDeviceSecure == true
    val prompt = {
        val now = System.currentTimeMillis()
        val fresh = com.syna.app.security.AppLockThrottle.afterCooldown(throttle, now)
        if (fresh != throttle) {
            throttle = fresh
            attempts.clear()
        }
        when {
            !com.syna.app.security.AppLockThrottle.canAttempt(fresh, now) -> {
                error = "Too many attempts. Try again in " +
                    com.syna.app.ui.next.state.home.formatLockout(
                        (fresh.remainingMs(now) / 1000).toInt(),
                    ) + "."
            }
            !secure -> {
                error = "This device has no screen lock. Set one in system settings, or disable App lock."
            }
            else -> {
                val activity = context.findActivity()
                val intent = runCatching {
                    keyguard?.createConfirmDeviceCredentialIntent(
                        "Unlock Syna",
                        "Confirm your device screen lock",
                    )
                }.getOrNull()
                if (activity == null || intent == null) {
                    promptUnavailable = true
                    error = "The device screen lock could not be opened. Open device security " +
                        "settings, or disable App lock to regain access."
                } else {
                    promptUnavailable = false
                    error = null
                    launcher.launch(intent)
                }
            }
        }
    }
    LaunchedEffect(secure) {
        if (secure && !prompted) {
            prompted = true
            prompt()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        BrandMark(size = 62.dp)
        Spacer(Modifier.height(22.dp))
        Text(
            "Syna is locked",
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Confirm your device screen lock to show messages and contacts.",
            style = MaterialTheme.typography.bodyMedium,
            color = visuals.mutedText,
            textAlign = TextAlign.Center,
        )
        error?.let {
            Spacer(Modifier.height(14.dp))
            InlineNotice(text = it, tone = NoticeTone.ERROR)
        }
        Spacer(Modifier.height(22.dp))
        SynaPrimaryButton(
            text = "Unlock",
            onClick = prompt,
            modifier = Modifier.fillMaxWidth(),
        )
        if (!secure || promptUnavailable) {
            Spacer(Modifier.height(12.dp))
            TextButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_SECURITY_SETTINGS)
                    runCatching { context.startActivity(intent) }
                },
            ) {
                Text("Open device security settings")
            }
            TextButton(onClick = onDisableLock) {
                Text("Disable App lock", color = visuals.danger)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Host activity used for lifecycle and ViewModel access from Compose. */
internal fun Context.findHostActivity(): Activity? = findActivity()

/**
 * Pure app-lock lifecycle policy.
 *
 * Kept separate from Compose so rotation/fold/theme recreation and background
 * timeout behaviour can be unit tested. A configuration change is never a
 * background timeout; the credential prompt's own ON_STOP is ignored by the
 * short unlock grace period.
 */
internal object AppLockPolicy {
    const val UNLOCK_GRACE_MS = 1_500L

    fun shouldRecordBackground(enabled: Boolean, changingConfigurations: Boolean): Boolean =
        enabled && !changingConfigurations

    fun shouldLockAfterBackground(
        nowElapsed: Long,
        leftAtElapsed: Long,
        unlockedAtElapsed: Long,
        timeoutMs: Long,
        enabled: Boolean,
    ): Boolean {
        if (!enabled || leftAtElapsed <= 0L) return false
        if (nowElapsed < leftAtElapsed) return false
        if (unlockedAtElapsed > 0L && nowElapsed - unlockedAtElapsed <= UNLOCK_GRACE_MS) {
            return false
        }
        return timeoutMs <= 0L || nowElapsed - leftAtElapsed >= timeoutMs
    }
}
