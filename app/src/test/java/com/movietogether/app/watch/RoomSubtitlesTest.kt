package com.movietogether.app.watch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Android's own JSON is only a stub in plain unit tests.
@RunWith(RobolectricTestRunner::class)
class RoomSubtitlesTest {
    private val cues = listOf(SubtitleCue(1_000, 2_000, "One"), SubtitleCue(2_000, 3_500, "Two\nlines"), SubtitleCue(9_000, 9_500, "\"Three\""))

    @Test fun theRightLineIsShown() {
        assertNull(SubtitleWire.at(cues, 999))
        assertEquals("One", SubtitleWire.at(cues, 1_000))
        assertEquals("One", SubtitleWire.at(cues, 1_999))
        assertEquals("Two\nlines", SubtitleWire.at(cues, 2_000))
        assertNull("nobody speaks", SubtitleWire.at(cues, 5_000))
        assertEquals("\"Three\"", SubtitleWire.at(cues, 9_499))
        assertNull(SubtitleWire.at(cues, 60_000))
        assertNull(SubtitleWire.at(emptyList(), 0))
    }

    private fun send(known: List<SubtitleCue>, all: List<SubtitleCue>, from: Int) =
        SubtitleWire.merge(known, JSONObject(SubtitleWire.encode(all, from).toString()))

    @Test fun viewersEndUpWithTheSameSubtitles() {
        val first = send(emptyList(), cues.take(1), 0)!!
        val second = send(first, cues, 1)!!
        assertEquals(cues, second)
        assertEquals("a returning viewer gets all of them again", cues, send(second, cues, 0))
        assertEquals("removed by the host", emptyList<SubtitleCue>(), send(second, emptyList(), 0))
    }

    @Test fun brokenMessagesChangeNothing() {
        assertNull("something is missing in between", send(emptyList(), cues, 2))
        assertNull(SubtitleWire.merge(cues, JSONObject("""{"type":"subtitles","cues":[]}""")))
        assertNull(SubtitleWire.merge(cues, JSONObject("""{"type":"subtitles","from":0,"cues":[1]}""")))
        assertNull(SubtitleWire.merge(cues, JSONObject("""{"type":"subtitles","from":0}""")))
    }

    @Test fun madeByItselfOnlyWhenTheBatteryAllowsIt() {
        fun start(enabled: Boolean = true, has: Boolean = false, ready: Boolean = true, charging: Boolean = false, battery: Int = 80) =
            AutoSubtitles.shouldStart(enabled, has, ready, charging, battery)
        assertTrue(start())
        assertFalse(start(enabled = false))
        assertFalse(start(has = true))
        assertFalse("nothing is downloaded without asking", start(ready = false))
        assertFalse(start(battery = 29))
        assertTrue(start(battery = 5, charging = true))
    }
}
