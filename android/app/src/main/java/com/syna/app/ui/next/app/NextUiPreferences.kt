package com.syna.app.ui.next.app

import android.content.Context

/**
 * New-UI-only local preferences.
 *
 * The production settings object owns appearance, accent, wallpaper and UI
 * scale. Reduced motion is a UI preference with no protocol meaning, so it is
 * kept beside the view system and never written into the encrypted repository
 * state.
 */
class NextUiPreferences(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("syna-next-ui", Context.MODE_PRIVATE)

    var reducedMotion: Boolean
        get() = prefs.getBoolean(KEY_REDUCED_MOTION, false)
        set(value) {
            prefs.edit().putBoolean(KEY_REDUCED_MOTION, value).apply()
        }

    val favoriteMediaIds: Set<String>
        get() = prefs.getStringSet(KEY_FAVORITE_MEDIA, emptySet()).orEmpty()

    fun toggleMediaFavorite(messageId: String): Set<String> {
        val current = favoriteMediaIds
        val next = if (messageId in current) current - messageId else current + messageId
        prefs.edit().putStringSet(KEY_FAVORITE_MEDIA, next).apply()
        return next
    }

    private companion object {
        const val KEY_REDUCED_MOTION = "reduced-motion"
        const val KEY_FAVORITE_MEDIA = "favorite-media"
    }
}
