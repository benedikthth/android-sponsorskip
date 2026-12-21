package app.spock.sponsorskip

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import kotlin.math.abs

// Pure code: no Android classes, so the JVM tests cover it.

data class Candidate(val id: String, val title: String, val channel: String, val seconds: Int)

data class Segment(val uuid: String, val category: String, val start: Double, val end: Double) {
    val length get() = end - start
}

/** A video and its segments, kept on the phone so that a downloaded video skips offline. */
data class Saved(val video: Candidate, val segments: List<Segment>, val at: Long)

/** What to do now: jump to a time, wait until a time, or nothing more for this video. */
sealed interface Action {
    data class Skip(val segment: Segment) : Action
    data class WaitMs(val ms: Long) : Action
    data object Idle : Action
}

object Core {
    /** Sponsor reads, self-promotion, and "like and subscribe" reminders. */
    val CATEGORIES = listOf("sponsor", "selfpromo", "interaction")

    private val renderer = Regex(""""videoRenderer":\{"videoId":"([\w-]{11})"""")
    private val title = Regex(""""title":\{"runs":\[\{"text":"((?:[^"\\]|\\.)*)"""")
    private val length = Regex(""""lengthText":\{.*?"simpleText":"([\d:]+)"""")
    private val owner = Regex(""""ownerText":\{"runs":\[\{"text":"((?:[^"\\]|\\.)*)"""")

    /** Read the video results from a youtube.com search page. */
    fun parseSearch(html: String): List<Candidate> = renderer.findAll(html).mapNotNull { m ->
        val chunk = html.substring(m.range.last, minOf(html.length, m.range.last + 8000))
        val t = title.find(chunk)?.groupValues?.get(1) ?: return@mapNotNull null
        val l = length.find(chunk)?.groupValues?.get(1) ?: return@mapNotNull null
        val o = owner.find(chunk)?.groupValues?.get(1) ?: ""
        Candidate(m.groupValues[1], unescape(t), unescape(o), seconds(l))
    }.distinctBy { it.id }.toList()

    fun seconds(clock: String): Int = clock.split(':').fold(0) { acc, p -> acc * 60 + (p.toIntOrNull() ?: 0) }

    private fun unescape(s: String) = s.replace("\\\"", "\"").replace("\\u0026", "&").replace("\\/", "/").replace("\\\\", "\\")

    fun norm(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /**
     * Pick the video that is playing. The title must match and the length must be within 3 s.
     * A wrong guess would skip parts of the wrong video, so when in doubt, return null.
     */
    fun pick(cands: List<Candidate>, playingTitle: String, playingArtist: String, durationSec: Int?): Candidate? {
        val t = norm(playingTitle)
        val a = norm(playingArtist)
        val sameTitle = cands.filter { norm(it.title) == t }
        val fits = { c: Candidate -> durationSec == null || durationSec <= 0 || abs(c.seconds - durationSec) <= 3 }
        return sameTitle.firstOrNull { fits(it) && norm(it.channel) == a }
            ?: sameTitle.firstOrNull { fits(it) && durationSec != null && durationSec > 0 }
    }

    /** SponsorBlock's private lookup: send only the first 4 hex digits of the SHA-256 of the video id. */
    fun hashPrefix(videoId: String): String =
        MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray()).joinToString("") { "%02x".format(it) }.take(4)

    fun parseSegments(body: String, videoId: String): List<Segment> {
        val arr = JSONArray(body)
        for (i in 0 until arr.length()) {
            val v = arr.getJSONObject(i)
            if (v.getString("videoID") != videoId) continue
            val segs = v.getJSONArray("segments")
            return (0 until segs.length()).map { segs.getJSONObject(it) }
                .filter { it.optString("actionType", "skip") == "skip" && it.getString("category") in CATEGORIES }
                .map {
                    val se = it.getJSONArray("segment")
                    Segment(it.getString("UUID"), it.getString("category"), se.getDouble(0), se.getDouble(1))
                }
                .filter { it.length >= 1.0 }
                .sortedBy { it.start }
        }
        return emptyList()
    }

    /**
     * Decide at position [pos] (seconds). A segment that was skipped once stays [done]:
     * if you rewind into it on purpose, it plays.
     */
    fun next(segments: List<Segment>, pos: Double, speed: Float, done: Set<String>): Action {
        val open = segments.filter { it.uuid !in done }
        // Inside a segment, and not at its very end: jump.
        open.firstOrNull { pos >= it.start - 0.15 && pos < it.end - 0.6 }?.let { return Action.Skip(it) }
        val ahead = open.filter { it.start > pos }.minByOrNull { it.start } ?: return Action.Idle
        val ms = ((ahead.start - pos) / speed.coerceAtLeast(0.25f) * 1000).toLong()
        return Action.WaitMs(ms.coerceAtLeast(50))
    }

    /** All results with exactly this title. A download notification has no length, so keep each one. */
    fun sameTitle(cands: List<Candidate>, title: String): List<Candidate> = norm(title).let { t ->
        if (t.isEmpty()) emptyList() else cands.filter { norm(it.title) == t }
    }

    /** Find the stored video for what plays now, with the same rule as [pick]. */
    fun pickSaved(saved: List<Saved>, playingTitle: String, playingArtist: String, durationSec: Int?): Saved? {
        val c = pick(saved.map { it.video }, playingTitle, playingArtist, durationSec) ?: return null
        return saved.first { it.video.id == c.id }
    }

    fun encodeSaved(list: List<Saved>): String = JSONArray().apply {
        for (s in list) put(JSONObject()
            .put("id", s.video.id).put("title", s.video.title).put("channel", s.video.channel)
            .put("seconds", s.video.seconds).put("at", s.at)
            .put("segments", JSONArray().apply {
                for (g in s.segments) put(JSONObject().put("uuid", g.uuid).put("category", g.category).put("start", g.start).put("end", g.end))
            }))
    }.toString()

    fun decodeSaved(body: String): List<Saved> {
        val arr = JSONArray(body)
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { o ->
            val g = o.getJSONArray("segments")
            Saved(
                Candidate(o.getString("id"), o.getString("title"), o.getString("channel"), o.getInt("seconds")),
                (0 until g.length()).map { g.getJSONObject(it) }
                    .map { Segment(it.getString("uuid"), it.getString("category"), it.getDouble("start"), it.getDouble("end")) },
                o.getLong("at"),
            )
        }
    }

    /** Put [new] first, replace older copies of the same video, and keep at most [max]. */
    fun merge(old: List<Saved>, new: List<Saved>, max: Int = 300): List<Saved> {
        val ids = new.map { it.video.id }.toSet()
        return (new + old.filter { it.video.id !in ids }).take(max)
    }
}
