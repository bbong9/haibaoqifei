package com.shilapi.xcertplay

import com.shilapi.xcertplay.media.CarPlayNowPlaying
import org.junit.Assert.*
import org.junit.Test

class ClusterNextLyricTest {
    private val intro = CarPlayNowPlaying(title = "Song", artist = "Singer", album = "Album",
        sourceApp = "Player", artworkTransferId = 7, durationMillis = 180_000, elapsedMillis = 20_000)
    private val first = intro.copy(title = "  A ‖ B  ", artist = "Song · Singer", elapsedMillis = 21_000)

    @Test fun firstPacketImmediatelyProvidesCurrentNextAndInformation() {
        val state = ClusterLyricState().update(CarPlayNowPlaying(), first, 100)
        assertTrue(state.hasLyrics)
        assertEquals(ClusterLyricState.Field.TITLE, state.lyricField)
        assertEquals(ClusterLyricState.Source.DELIMITER, state.source)
        assertEquals("A", state.current)
        assertEquals("B", state.next)
        assertEquals("Song · Singer", state.information(first))
        assertEquals(0, state.titleChanges)
        assertEquals(0L, state.confirmedAfterMs)
    }

    @Test fun firstSeparatorWinsAndMalformedInputsUseExistingDetection() {
        val multiple = first.copy(title = "A ‖ B ‖ C")
        val parsed = ClusterLyricState().update(CarPlayNowPlaying(), multiple, 100)
        assertEquals("A", parsed.current)
        assertEquals("B ‖ C", parsed.next)
        for (invalid in listOf(
            first.copy(title = " ‖ B"),
            first.copy(title = "A ‖ "),
            first.copy(title = "A ‖    "),
            first.copy(title = "A‖B"),
            first.copy(title = "A ‖B"),
            first.copy(title = "A‖ B"),
            first.copy(title = "A‖B‖C"),
            first.copy(artist = "Singer"),
        )) {
            val state = ClusterLyricState().update(CarPlayNowPlaying(), invalid, 100)
            assertFalse("input=${invalid.title}", state.hasLyrics)
            assertEquals(ClusterLyricState.Source.NONE, state.source)
            assertEquals(invalid.title?.takeIf { it.isNotBlank() }, state.current)
            assertNull(state.next)
        }
    }

    @Test fun bothIntroConventionsKeepTheTrackClockAndLatchTheLastLine() {
        for (prelude in listOf(intro, intro.copy(artist = "Song · Singer"))) {
            val start = ClusterLyricState().update(CarPlayNowPlaying(), prelude, 100)
            val state = start.update(prelude, first, 250)
            assertEquals(start.trackRevision, state.trackRevision)
            assertEquals(start.startedAt, state.startedAt)
            assertEquals(150L, state.confirmedAfterMs)
            assertEquals("A", state.current)
            assertEquals("B", state.next)
            val last = first.copy(title = "  Final line  ", elapsedMillis = 45_000)
            val latched = state.update(first, last, 300)
            assertEquals(state.trackRevision, latched.trackRevision)
            assertEquals(ClusterLyricState.Source.DELIMITER, latched.source)
            assertEquals("Final line", latched.current)
            assertNull(latched.next)
            assertEquals("Song · Singer", latched.information(last))
        }
    }

    @Test fun seekingBackWithANewLineDoesNotLookLikeANewTrack() {
        val old = first.copy(title = "First ‖ Second", elapsedMillis = 60_000)
        val seek = old.copy(title = "Earlier ‖ First", elapsedMillis = 1_000)
        val state = ClusterLyricState().update(CarPlayNowPlaying(), old, 100)
        val afterSeek = state.update(old, seek, 200)
        assertEquals(state.trackRevision, afterSeek.trackRevision)
        assertEquals(state.startedAt, afterSeek.startedAt)
        assertEquals("Earlier", afterSeek.current)
        assertEquals("First", afterSeek.next)
    }

    @Test fun albumDurationArtworkAndSourceChangesResetTheLatch() {
        val state = ClusterLyricState().update(CarPlayNowPlaying(), first, 100)
        for (changed in listOf(
            first.copy(title = "Other song", album = "Other album"),
            first.copy(title = "Other song", durationMillis = 200_000),
            first.copy(title = "Other song", artworkTransferId = 8),
            first.copy(title = "Other song", sourceApp = "Other player"),
        )) {
            val after = state.update(first, changed, 200)
            assertEquals(state.trackRevision + 1, after.trackRevision)
            assertEquals(200L, after.startedAt)
            assertEquals(ClusterLyricState.Source.NONE, after.source)
            assertNull(after.next)
        }
        val immediate = state.update(first, first.copy(album = "Other album", title = "New ‖ Next"), 200)
        assertEquals(state.trackRevision + 1, immediate.trackRevision)
        assertEquals(ClusterLyricState.Source.DELIMITER, immediate.source)
        assertEquals("New", immediate.current)
        assertEquals("Next", immediate.next)
    }

    @Test fun artistChangeOnTheEntryDoesNotHideRealIdentityChanges() {
        val state = ClusterLyricState().update(CarPlayNowPlaying(), intro, 100)
        for (changed in listOf(
            first.copy(album = "Other album"),
            first.copy(durationMillis = 200_000),
            first.copy(artworkTransferId = 8),
            first.copy(sourceApp = "Other player"),
        )) {
            val after = state.update(intro, changed, 200)
            assertEquals(state.trackRevision + 1, after.trackRevision)
            assertEquals(200L, after.startedAt)
        }
    }

    @Test fun qQLyricsStillRequireTwoChangesAndRetainPreviousLine() {
        val state = ClusterLyricState().update(CarPlayNowPlaying(), intro, 100)
        val line1 = intro.copy(title = "First")
        val afterFirst = state.update(intro, line1, 200)
        assertFalse(afterFirst.hasLyrics)
        assertEquals(ClusterLyricState.Source.NONE, afterFirst.source)
        assertEquals(1, afterFirst.titleChanges)
        val line2 = line1.copy(title = "Second")
        val afterSecond = afterFirst.update(line1, line2, 300)
        assertEquals(state.trackRevision, afterSecond.trackRevision)
        assertEquals(ClusterLyricState.Source.DETECTED, afterSecond.source)
        assertEquals("First", afterSecond.previous)
        assertEquals("Second", afterSecond.current)
        assertNull(afterSecond.next)
        assertEquals("Singer", afterSecond.information(line2))
    }
}
