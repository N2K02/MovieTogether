package com.movietogether.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guard shared grouped settings, real callbacks and no duplicate updater title. */
class SettingsConsistencyContractTest {
    private fun source(name: String): String {
        val relative = "app/src/main/java/com/movietogether/app/$name"
        return listOf(File(relative), File("../$relative")).firstOrNull { it.isFile }?.readText()
            ?: error("Missing $relative")
    }

    @Test fun settingsRowsAndUpdatesFollowConsistentOrder() {
        val menu = source("MainActivity.kt").substringAfter("                Screen.SETTINGS -> {", "")
            .substringBefore("                Screen.UPDATES -> {")
        assertTrue("Settings section missing", menu.isNotBlank())
        val groups = listOf("Playback", "Subtitles", "Connections", "Notifications", "App information")
        val positions = groups.map { menu.indexOf("N2K02SettingsGroup(title = \"$it\")") }
        assertTrue("Groups must exist in the intended order", positions.all { it >= 0 } && positions == positions.sorted())
        assertTrue(menu.contains("title = \"Hosting and connectivity\""))
        assertTrue(menu.contains("title = \"About & updates\""))
        assertTrue(menu.contains("N2K02SettingsDivider()"))
        assertTrue(menu.contains("N2K02SettingsToggleRow("))
        assertTrue(menu.contains("RoomPreferences.setWaitForViewers(context, it)"))
        assertTrue(menu.contains("RoomPreferences.setAutoSubtitles(context, it)"))
        assertTrue(menu.contains("onClick = { page = Screen.UPDATES }"))
        assertTrue(menu.indexOf("title = \"About & updates\"") > positions.last())
        val languages = source("watch/SubtitleUi.kt").substringAfter("internal fun DownloadedLanguages()")
        assertTrue(languages.contains("N2K02SettingsRow("))
        assertTrue(languages.contains("models.remove(language)"))
    }
}
