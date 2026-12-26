package com.movietogether.app

import android.content.Context
import com.movietogether.app.watch.RoomRuntime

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
}
