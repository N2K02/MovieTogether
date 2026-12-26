package com.movietogether.app.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoTypeTest {
    @Test fun theProvidersAnswerWinsOverTheName() {
        assertEquals("video/webm", VideoType.of("video/webm; codecs=vp9", "movie.mp4"))
        assertEquals("video/x-matroska", VideoType.of("application/octet-stream", "Movie.MKV"))
        assertEquals("video/x-matroska", VideoType.of(null, "a.b.mkv"))
        assertEquals("video/mp4", VideoType.of("video/*", "no extension"))
    }

    @Test fun timesReadLikeAClock() {
        assertEquals("0:00", watchTime(-5))
        assertEquals("2:03", watchTime(123_900))
        assertEquals("1:02:03", watchTime(3_723_000))
    }

    @Test fun typingANameIsNeverInterrupted() {
        assertFalse(PlaybackRules.changedElsewhere("Anna ", "Anna"))
        assertFalse("clearing the box to type a new name", PlaybackRules.changedElsewhere("", "Anna"))
        assertTrue(PlaybackRules.changedElsewhere("Anna", "Bob"))
    }
}
