package com.syna.app

import android.app.Application
import android.util.Log
import com.syna.app.data.SynaRepository
import com.syna.app.data.SynaTls

class SynaApplication : Application() {
    val repository: SynaRepository by lazy { SynaRepository(this) }

    override fun onCreate() {
        super.onCreate()
        // PQ-08: the platform Conscrypt offers only classical groups, so the
        // hybrid group must come from the bundled provider. This has to run
        // before the first SSLContext (the repository creates the API client
        // lazily, after onCreate).
        SynaTls.install()
        System.setProperty("jna.library.path", applicationInfo.nativeLibraryDir)
        try {
            System.loadLibrary("syna_ffi")
        } catch (error: UnsatisfiedLinkError) {
            Log.e("Syna", "Failed to load the native core", error)
            throw error
        }
    }
}
