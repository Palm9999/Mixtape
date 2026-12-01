package dev.mixtape

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlayerTest {
    private val sp = Track("spotify:1", SPOTIFY, "1", "Song", "Artist", null, 200_000, null, null)
    private val yt = Track("youtube:a", YOUTUBE, "a", "Song", "Artist", null, 200_000, null, null)
    private fun link(source: String, spotify: String? = "spotify:1") = TrackLink(yt.id, spotify, 0.9, source)

    @Test fun routeTable() {
        val auto = link(TrackLink.AUTO)
        val pending = link(TrackLink.PENDING)
        listOf(
            Triple(sp, null, Source.YOUTUBE) to SPOTIFY,
            Triple(yt, null, Source.AUTO) to YOUTUBE,
            Triple(yt, null, Source.SPOTIFY) to YOUTUBE,
            Triple(yt, auto, Source.AUTO) to SPOTIFY,
            Triple(yt, auto, Source.SPOTIFY) to SPOTIFY,
            Triple(yt, auto, Source.YOUTUBE) to YOUTUBE,
            Triple(yt, link(TrackLink.MANUAL, null), Source.AUTO) to YOUTUBE,
            Triple(yt, link(TrackLink.NONE), Source.AUTO) to YOUTUBE,
        ).forEach { (args, want) ->
            val (track, l, source) = args
            assertEquals("$args", want, route(track, l, source, likely = false))
            assertEquals("$args likely", want, route(track, l, source, likely = true))
        }
        assertEquals(YOUTUBE, route(yt, pending, Source.AUTO, likely = false))
        assertEquals(SPOTIFY, route(yt, pending, Source.AUTO, likely = true))
        assertEquals(SPOTIFY, route(yt, pending, Source.SPOTIFY, likely = true))
        assertEquals(YOUTUBE, route(yt, pending, Source.YOUTUBE, likely = true))
        assertEquals(YOUTUBE, route(yt, link(TrackLink.PENDING, null), Source.AUTO, likely = true))
    }

    @Test fun fewerSwitchesKeepsEveryItemAndCapsRuns() {
        val items = (1..23).map { "s$it" } + (1..9).map { "y$it" }
        val via = { s: String -> if (s[0] == 's') SPOTIFY else YOUTUBE }
        repeat(50) { seed ->
            val out = fewerSwitches(items, via, run = 4, random = Random(seed))
            assertEquals(items.sorted(), out.sorted())
            // While both services still have items left, no run is longer than 4.
            val lastY = out.indexOfLast { via(it) == YOUTUBE }
            val lastS = out.indexOfLast { via(it) == SPOTIFY }
            val mixed = out.take(minOf(lastY, lastS) + 1)
            var streak = 0
            mixed.forEachIndexed { i, s -> streak = if (i > 0 && via(mixed[i - 1]) == via(s)) streak + 1 else 1; assertTrue(out.toString(), streak <= 4) }
        }
    }

    @Test fun fewerSwitchesWithOneService() {
        val items = (1..10).toList()
        assertEquals(items, fewerSwitches(items, { YOUTUBE }, random = Random(1)).sorted())
        assertEquals(emptyList<Int>(), fewerSwitches(emptyList<Int>(), { SPOTIFY }))
    }
}
