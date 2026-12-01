package dev.mixtape

import java.text.Normalizer
import kotlin.math.abs

/** Pure matching and mix-building logic; no Android types, so it runs in JVM tests. */
object Matcher {
    /** Starting thresholds from the design doc; tune on a real library. */
    const val AUTO = 0.85
    const val REVIEW = 0.6

    data class Query(val title: String, val artist: String)
    data class Match(val track: Track, val score: Double)

    private const val NOISE =
        "official|video|audio|lyrics?|visuali[sz]er|hd|hq|4k|m/?v|explicit|remaster(ed)?|feat\\.?|ft\\.?|with |prod\\.?|" +
            "mono|stereo|single version|album version|radio edit|bonus track|deluxe"
    private val noiseBrackets = Regex("[(\\[][^)\\]]*\\b($NOISE)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    private val noiseSuffix = Regex(
        "\\s+-\\s+(\\d{4}\\s+)?(remaster(ed)?|mono|stereo|single version|album version|radio edit)\\b.*$",
        RegexOption.IGNORE_CASE,
    )
    private val noiseWords = Regex(
        "\\bofficial\\s+(music\\s+|lyric\\s+)?(video|audio)\\b|\\b(hd|hq|lyrics|lyric video|music video)\\s*$",
        RegexOption.IGNORE_CASE,
    )
    private val featTail = Regex("\\s+(feat\\.?|ft\\.?)\\s+.*$", RegexOption.IGNORE_CASE)
    /** Words that mark a different recording; a title with one never matches a title without it. */
    private val versionWords = listOf(
        "live", "remix", "cover", "acoustic", "instrumental", "karaoke", "sped up", "slowed", "nightcore", "8d", "demo", "mashup",
    )

    /** Strips packaging ("(Official Video)", "[Lyrics]", "- Remastered 2011") but keeps live/remix/cover markers. */
    fun clean(title: String): String =
        title.replace(noiseBrackets, " ").replace(noiseSuffix, "").replace(noiseWords, " ").replace(featTail, "")
            .replace(Regex("\\s+"), " ").trim().trim('-', '|', ' ')

    /** Lowercase, no accents or punctuation, so "Beyoncé" equals "beyonce". */
    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Title and artist to search for: "Artist - Title" splits, otherwise the channel is the artist. */
    fun query(title: String, channel: String): Query {
        val cleaned = clean(title)
        val split = Regex("\\s+[-–—]\\s+").find(cleaned)
        if (split != null && split.range.first > 0 && split.range.last < cleaned.length - 1) {
            return Query(cleaned.substring(split.range.last + 1).trim(), cleaned.substring(0, split.range.first).trim())
        }
        val artist = channel.removeSuffix(" - Topic").replace(Regex("(?i)\\s*(vevo|official)$"), "").trim()
        return Query(cleaned, artist)
    }

    /** 1.0 for equal strings, falling to 0.0; normalized Levenshtein distance. */
    fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur.also { cur = prev }
        }
        return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
    }

    /** Title 50%, artist 25%, duration 25% (full marks within 3 s, none past 10 s). */
    fun score(youtube: Track, candidate: Track): Double {
        val q = query(youtube.title, youtube.artist)
        val qTitle = norm(q.title)
        val cTitle = norm(clean(candidate.title))
        var title = similarity(qTitle, cTitle)
        if (versionWords.any { w -> hasWord(qTitle, w) != hasWord(cTitle, w) }) title *= 0.5

        val qArtist = norm(q.artist)
        val wholeTitle = norm(youtube.title)
        val artist = candidate.artist.split(", ").map(::norm).filter { it.isNotEmpty() }.maxOfOrNull { a ->
            when {
                a == qArtist -> 1.0
                a.length >= 3 && (hasWord(qArtist, a) || hasWord(wholeTitle, a)) -> 1.0
                qArtist.length >= 3 && hasWord(a, qArtist) -> 1.0
                else -> similarity(a, qArtist)
            }
        } ?: 0.0

        val gap = abs(youtube.durationMs - candidate.durationMs)
        val duration = when {
            youtube.durationMs <= 0 || candidate.durationMs <= 0 -> 0.0
            gap <= 3_000 -> 1.0
            gap >= 10_000 -> 0.0
            else -> 1.0 - (gap - 3_000) / 7_000.0
        }
        return 0.5 * title + 0.25 * artist + 0.25 * duration
    }

    fun best(youtube: Track, candidates: List<Track>): Match? =
        candidates.map { Match(it, score(youtube, it)) }.maxByOrNull { it.score }

    private fun hasWord(haystack: String, word: String) = " $haystack ".contains(" $word ")

    // --- mixes ---

    /**
     * The tracks from [adding] that are not already in [existing]: same track, same ISRC, or a YouTube track
     * whose linked Spotify track is already there. [links] maps YouTube track id to Spotify track id.
     */
    fun dedupe(existing: List<Track>, adding: List<Track>, links: Map<String, String>): List<Track> {
        val seen = existing.mapTo(HashSet()) { links[it.id] ?: it.id }
        val isrcs = existing.mapNotNullTo(HashSet()) { it.isrc }
        return adding.filter { t ->
            val fresh = seen.add(links[t.id] ?: t.id) && (t.isrc == null || isrcs.add(t.isrc))
            if (fresh && t.isrc != null) isrcs.add(t.isrc)
            fresh
        }
    }

    /**
     * The IDs to put in a playlist on [service] for [tracks], in order and without repeats. A track from the other
     * service is included only through a link ([links]: YouTube track ID to Spotify track ID); the rest are left out.
     */
    fun exportIds(tracks: List<Track>, links: Map<String, String>, service: String): List<String> {
        val toYouTube = links.entries.associate { (yt, sp) -> sp to yt }
        return tracks.mapNotNull { t ->
            when {
                t.service == service -> t.id
                service == SPOTIFY -> links[t.id]
                else -> toYouTube[t.id]
            }
        }.distinct()
    }

    /** Round-robin: first of each group, then second of each, until all are used. */
    fun <T> interleave(groups: List<List<T>>): List<T> {
        val out = ArrayList<T>(groups.sumOf { it.size })
        for (i in 0 until (groups.maxOfOrNull { it.size } ?: 0)) for (g in groups) if (i < g.size) out += g[i]
        return out
    }
}

/**
 * What a smart mix holds. [sort]: "added" (newest first), "never" (not played yet), "most" (most played),
 * "forgotten" (played before, longest ago first). The filters narrow it; 0 and blank mean no filter.
 */
data class SmartRule(val sort: String = "added", val artist: String = "", val service: String? = null, val maxMinutes: Int = 0, val limit: Int = 50) {
    fun toJson(): String = org.json.JSONObject().put("sort", sort).put("artist", artist).put("service", service)
        .put("max_minutes", maxMinutes).put("limit", limit).toString()

    /** The tracks this rule picks, in order. A song kept on both services ([linked]: YouTube ID to Spotify ID) appears once. */
    fun pick(facts: List<TrackFacts>, linked: Map<String, String>): List<Track> {
        val kept = facts.filter { f ->
            (artist.isBlank() || f.track.artist.contains(artist.trim(), ignoreCase = true)) &&
                (service == null || f.track.service == service) &&
                (maxMinutes <= 0 || f.track.durationMs <= maxMinutes * 60_000L)
        }
        val sorted = when (sort) {
            "never" -> kept.filter { it.plays == 0 }.sortedByDescending { it.addedAt }
            "most" -> kept.filter { it.plays > 0 }.sortedByDescending { it.plays }
            "forgotten" -> kept.filter { it.plays > 0 }.sortedBy { it.lastPlayed }
            else -> kept.sortedByDescending { it.addedAt }
        }
        return Matcher.dedupe(emptyList(), sorted.map { it.track }, linked).take(limit.coerceAtLeast(1))
    }

    fun summary(): String = listOfNotNull(
        SORTS.firstOrNull { it.first == sort }?.second ?: SORTS[0].second,
        artist.takeIf { it.isNotBlank() },
        service?.let { if (it == SPOTIFY) "Spotify" else "YouTube" },
        maxMinutes.takeIf { it > 0 }?.let { "up to $it min" },
        "$limit tracks",
    ).joinToString(" · ")

    companion object {
        val SORTS = listOf("added" to "Recently added", "never" to "Never played", "most" to "Most played", "forgotten" to "Forgotten")

        fun parse(json: String): SmartRule = runCatching {
            val o = org.json.JSONObject(json)
            SmartRule(o.optString("sort", "added"), o.optString("artist"), o.optString("service").takeIf { it == SPOTIFY || it == YOUTUBE },
                o.optInt("max_minutes"), o.optInt("limit", 50))
        }.getOrDefault(SmartRule())
    }
}

/** [tracks] narrowed to what a mix set to one app can play; [youtubeById] holds the YouTube tracks linked to its Spotify ones. */
fun forSource(tracks: List<Track>, links: List<TrackLink>, source: Source, youtubeById: Map<String, Track> = emptyMap()): List<Track> {
    val playable = links.filter { it.playable }.associateBy { it.youtubeTrackId }
    return when (source) {
        Source.AUTO -> tracks
        Source.SPOTIFY -> tracks.filter { it.service == SPOTIFY || it.id in playable }
        Source.YOUTUBE -> {
            val viaSpotify = links.filter { it.playable }.associate { it.spotifyTrackId!! to it.youtubeTrackId }
            tracks.mapNotNull { if (it.service == YOUTUBE) it else youtubeById[viaSpotify[it.id]] }.distinctBy { it.id }
        }
    }
}
