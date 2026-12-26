package com.movietogether.app

import android.content.Context
import com.movietogether.app.watch.RoomRuntime
import com.movietogether.app.watch.SpeechLanguage

/** What the host chose for the automatic parts of a room. */
internal object RoomPreferences {
    private const val PREFS = "room_preferences"
    private const val KEY_WAIT = "waitForViewers"

    fun waitForViewers(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_WAIT, true)

    fun setWaitForViewers(context: Context, wait: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_WAIT, wait).apply()
        RoomRuntime.waitForViewers = wait
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun autoSubtitles(context: Context): Boolean = prefs(context).getBoolean("autoSubtitles", false)
    fun setAutoSubtitles(context: Context, on: Boolean) = prefs(context).edit().putBoolean("autoSubtitles", on).apply()

    /** On this phone only; the others in the room choose for themselves. */
    fun showSubtitles(context: Context): Boolean = prefs(context).getBoolean("showSubtitles", true)
    fun setShowSubtitles(context: Context, on: Boolean) = prefs(context).edit().putBoolean("showSubtitles", on).apply()

    fun speechLanguage(context: Context): SpeechLanguage =
        SpeechLanguage.named(prefs(context).getString("speechLanguage", null)) ?: SpeechLanguage.ENGLISH
    fun setSpeechLanguage(context: Context, language: SpeechLanguage) =
        prefs(context).edit().putString("speechLanguage", language.name).apply()
}
