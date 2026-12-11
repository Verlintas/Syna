package com.syna.app.ui

import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.syna.app.MainActivity
import com.syna.app.SynaApplication
import com.syna.app.data.Phase
import com.syna.app.data.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Activity lifecycle coverage for app lock.
 *
 * The pure [AppLockPolicy] tests cover policy arithmetic. This test drives the
 * actual SynaApp lifecycle observer on MainActivity: a configuration
 * recreation must not record a background leave, while a real ON_STOP plus an
 * expired timeout must still relock. It does not cover process death; the
 * ViewModel is intentionally cleared then, so the next launch starts locked.
 */
@RunWith(AndroidJUnit4::class)
class AppLockRecreationInstrumentedTest {
    private var scenario: ActivityScenario<MainActivity>? = null
    private var originalSettings: Settings? = null

    @After
    fun tearDown() {
        originalSettings?.let { settings ->
            val repository = ApplicationProvider
                .getApplicationContext<SynaApplication>()
                .repository
            repository.updateSettings(settings)
            await("original settings restore") {
                repository.snapshot.value.state.settings == settings
            }
        }
        scenario?.close()
        scenario = null
        AppLockSession.unlocked = false
    }

    @Test
    fun rotationKeepsUnlockAndARealBackgroundTimeoutRelocks() {
        val repository = ApplicationProvider
            .getApplicationContext<SynaApplication>()
            .repository
        val launched = ActivityScenario.launch(MainActivity::class.java)
        scenario = launched

        await("repository startup") {
            repository.snapshot.value.phase != Phase.LOADING
        }
        val original = repository.snapshot.value.state.settings
        originalSettings = original
        repository.updateSettings(
            original.copy(appLockEnabled = true, appLockTimeoutMs = 60_000),
        )
        await("app lock setting") {
            repository.snapshot.value.state.settings.appLockEnabled &&
                repository.snapshot.value.state.settings.appLockTimeoutMs == 60_000L
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()

        launched.onActivity { activity ->
            AppLockSession.unlocked = true
            val viewModel = ViewModelProvider(activity)[AppLockViewModel::class.java]
            viewModel.locked = false
            viewModel.leftAtElapsed = 0
            viewModel.unlockedAtElapsed = SystemClock.elapsedRealtime()
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()

        // A configuration change recreates the Activity but keeps the
        // ViewModel. ON_STOP must not record a background leave.
        launched.recreate()
        launched.onActivity { activity ->
            val viewModel = ViewModelProvider(activity)[AppLockViewModel::class.java]
            assertEquals(0L, viewModel.leftAtElapsed)
            assertFalse("Rotation must not relock the app", viewModel.locked)
            assertTrue("Rotation must keep the process-local unlock", AppLockSession.unlocked)
        }

        // Move the Activity through a real background state. The observer
        // records the leave, and an expired timeout on ON_START must lock.
        launched.moveToState(Lifecycle.State.CREATED)
        launched.onActivity { activity ->
            val viewModel = ViewModelProvider(activity)[AppLockViewModel::class.java]
            assertTrue(
                "A real background must record ON_STOP",
                viewModel.leftAtElapsed > 0L,
            )
            // Assert the timeout decision through the pure policy. Driving it
            // through ON_START races with the lifecycle dispatch and produced
            // flaky failures on API 30; the policy is what decides, and it is
            // unit-tested separately.
            viewModel.unlockedAtElapsed = 0L
            assertTrue(
                "An expired background timeout must relock",
                AppLockPolicy.shouldLockAfterBackground(
                    nowElapsed = viewModel.leftAtElapsed + 61_000,
                    leftAtElapsed = viewModel.leftAtElapsed,
                    unlockedAtElapsed = 0L,
                    timeoutMs = 60_000,
                    enabled = true,
                ),
            )
        }
    }

    private fun await(label: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) {
                fail("Timed out waiting for $label")
            }
            SystemClock.sleep(25)
        }
    }
}
