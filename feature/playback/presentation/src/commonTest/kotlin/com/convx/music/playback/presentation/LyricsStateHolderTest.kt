package com.convx.music.playback.presentation

import com.convx.music.lyrics.LyricsQuery
import com.convx.music.lyrics.SharedLyricsSource
import com.convx.music.lyrics.bitchord.LyricLine
import com.convx.music.lyrics.bitchord.LyricWord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LyricsStateHolderTest {
    private val query = LyricsQuery("track", "Song", "Artist", 180_000L)

    @Test fun automaticLookupPrefersRealWordsToLineOrPlainResults() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val plain = source("plain") { sung("Plain") }
        val timed = source("words") { listOf(500L, 2_000L, 4_000L).map { at -> LyricLine(at, "Sing", listOf(LyricWord(at, at + 700L, "Sing"))) } }
        val holder = LyricsStateHolder(listOf(plain, timed), dispatcher, dispatcher)
        try {
            holder.load(query)
            advanceUntilIdle()
            assertEquals("words", holder.state.value.document?.sourceId)
            assertTrue(requireNotNull(holder.state.value.document).hasWordTimings)
            assertFalse(holder.state.value.isLoading)
        } finally { holder.close() }
    }

    @Test fun selectingOneProviderDoesNotContactTheOtherProviders() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var unwantedCalls = 0
        val holder = LyricsStateHolder(listOf(source("unwanted") { unwantedCalls++; null }, source("selected") { sung("Selected") }), dispatcher, dispatcher)
        try {
            holder.load(query, "selected")
            advanceUntilIdle()
            assertEquals(0, unwantedCalls)
            assertEquals("selected", holder.state.value.document?.sourceId)
        } finally { holder.close() }
    }

    @Test fun changingSongsCancelsThePreviousLookupAndCannotPublishStaleLyrics() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = LyricsStateHolder(listOf(source("source") {
            if (it.id == "track") delay(10_000L)
            sung(it.title)
        }), dispatcher, dispatcher)
        try {
            holder.load(query)
            runCurrent()
            holder.load(query.copy(id = "next", title = "Next"))
            advanceUntilIdle()
            assertEquals(listOf("Next"), holder.state.value.document?.lines?.map { it.text }?.distinct())
            assertEquals("next", holder.state.value.query?.id)
        } finally { holder.close() }
    }

    @Test fun returningToACachedSongDoesNotRepeatNetworkWorkAndRefreshDoes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var calls = 0
        val holder = LyricsStateHolder(listOf(source("source") { calls++; sung(it.title) }), dispatcher, dispatcher)
        try {
            holder.load(query); advanceUntilIdle()
            holder.load(query); advanceUntilIdle()
            assertEquals(1, calls)
            holder.retry(); advanceUntilIdle()
            assertEquals(2, calls)
        } finally { holder.close() }
    }

    @Test fun instrumentalMarkersSurviveLookup() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val holder = LyricsStateHolder(listOf(source("source") { sung("Singing") + LyricLine(9_000L, "") }), dispatcher, dispatcher)
        try {
            holder.load(query); advanceUntilIdle()
            assertEquals(4, holder.state.value.document?.lines?.size)
        } finally { holder.close() }
    }

    @Test fun aSingleLongLineIsNotTakenForLyrics() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val commentary = source("commentary") { listOf(LyricLine(0L, "x".repeat(400), listOf(LyricWord(0L, 9_000L, "x")))) }
        val real = source("real") { sung("Real") }
        val holder = LyricsStateHolder(listOf(commentary, real), dispatcher, dispatcher)
        try {
            holder.load(query); advanceUntilIdle()
            assertEquals("real", holder.state.value.document?.sourceId)
        } finally { holder.close() }
    }

    /** Three timed lines: the least a provider must return to count as lyrics. */
    private fun sung(text: String) = listOf(1L, 2_000L, 4_000L).map { LyricLine(it, text) }

    private fun source(id: String, lookup: suspend (LyricsQuery) -> List<LyricLine>?) = object : SharedLyricsSource {
        override val id = id
        override val label = id
        override val wordSynced = true
        override suspend fun lyrics(query: LyricsQuery) = lookup(query)
    }
}
