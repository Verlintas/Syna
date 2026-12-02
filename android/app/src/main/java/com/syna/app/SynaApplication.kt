package com.syna.app

import android.app.Application
import android.util.Log
import com.syna.app.data.SynaRepository

class SynaApplication : Application() {
    val repository: SynaRepository by lazy { SynaRepository(this) }

    override fun onCreate() {
        super.onCreate()
        System.setProperty("jna.library.path", applicationInfo.nativeLibraryDir)
        try {
            System.loadLibrary("syna_ffi")
        } catch (error: UnsatisfiedLinkError) {
            Log.e("Syna", "Failed to load the native core", error)
            throw error
        }
    }
}
