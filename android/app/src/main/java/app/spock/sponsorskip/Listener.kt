package app.spock.sponsorskip

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

private const val TAG = "SponsorSkip"
const val YOUTUBE = "com.google.android.youtube"
private const val DOWNLOADS = "OfflineNotifications"

/**
 * Android gives media sessions only to a notification listener, so SponsorSkip is one.
 * It reads only YouTube's download notifications, to keep the segments of a downloaded video for offline play.
 * It watches the YouTube session and seeks past sponsor segments.
 * No polling: one timer to the start of the next segment, and network only when the video changes.
 */
class Listener : NotificationListenerService() {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val watchers = mutableListOf<Watcher>()
    private var msm: MediaSessionManager? = null
    private val onSessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> attach(list ?: emptyList()) }

    /** In a debug build, the built-in test player counts as YouTube, so the emulator can test the whole path. */
    private fun watched(pkg: String) = pkg == YOUTUBE || (BuildConfig.DEBUG && pkg == packageName)

    override fun onListenerConnected() {
        val m = getSystemService(MediaSessionManager::class.java)
        msm = m
        val me = ComponentName(this, Listener::class.java)
        m.addOnActiveSessionsChangedListener(onSessions, me, main)
        attach(m.getActiveSessions(me))
        Log.i(TAG, "connected")
    }

    override fun onListenerDisconnected() {
        msm?.removeOnActiveSessionsChangedListener(onSessions)
        watchers.forEach { it.stop() }
        watchers.clear()
    }

    /** Titles that SponsorSkip looked up for a download in this run, so that progress updates do not search again. */
    private val prefetched = mutableSetOf<String>()

    /**
     * YouTube downloads a video: its notification is in the channel "OfflineNotifications",
     * has a progress bar, and has the video title as its title. The text is the progress, such as "4 MB / 76 MB".
     */
    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn?.notification ?: return
        if (sbn.packageName != YOUTUBE || n.channelId != DOWNLOADS) return
        val e = n.extras
        val progress = e.getInt(Notification.EXTRA_PROGRESS_MAX) > 0 || e.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)
        val t = e.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (!progress || t.isEmpty()) return
        val k = Core.norm(t)
        if (!prefetched.add(k) || Offline.has(this, t)) return
        if (prefetched.size > 500) prefetched.clear()
        scope.launch(Dispatchers.IO) {
            runCatching { Net.prefetch(this@Listener, t) }
                .onSuccess { Log.i(TAG, "download \"$t\": kept ${it.size} videos for offline play") }
                .onFailure { main.post { prefetched.remove(k) }; Log.w(TAG, "download \"$t\": ${it.message}") }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun attach(list: List<MediaController>) {
        val keep = list.filter { watched(it.packageName) }
        val tokens = keep.map { it.sessionToken }.toSet()
        val gone = watchers.filter { it.c.sessionToken !in tokens }
        gone.forEach { it.stop() }
        watchers -= gone.toSet()
        for (c in keep) if (watchers.none { it.c.sessionToken == c.sessionToken }) {
            watchers += Watcher(c).also { it.start() }
        }
    }

    inner class Watcher(val c: MediaController) : MediaController.Callback() {
        private var key: String? = null
        private var videoTitle = ""
        private var segments: List<Segment> = emptyList()
        private val done = mutableSetOf<String>()
        private var lookup: Job? = null
        private val tick = Runnable { decide() }

        fun start() {
            c.registerCallback(this, main)
            onMetadataChanged(c.metadata)
        }

        fun stop() {
            c.unregisterCallback(this)
            main.removeCallbacks(tick)
            lookup?.cancel()
        }

        override fun onMetadataChanged(md: MediaMetadata?) {
            md ?: return
            val title = md.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return
            val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
            val dur = md.getLong(MediaMetadata.METADATA_KEY_DURATION).let { if (it > 0) (it / 1000).toInt() else null }
            val k = "$title|$artist|$dur"
            if (k == key) return
            key = k
            segments = emptyList(); done.clear(); main.removeCallbacks(tick)
            videoTitle = title
            lookup?.cancel()
            lookup = scope.launch {
                // Use the kept segments at once: on a plane the network is absent, slow, or a login page.
                val kept = withContext(Dispatchers.IO) { Offline.find(this@Listener, title, artist, dur)?.segments }
                if (key != k) return@launch
                if (kept != null) {
                    segments = kept
                    Log.i(TAG, "\"$title\": ${kept.size} kept segments")
                    decide()
                }
                // The online result replaces them only when it found the video.
                val found = withContext(Dispatchers.IO) {
                    runCatching { Net.segmentsFor(this@Listener, title, artist, dur) }
                        .onFailure { Log.i(TAG, "\"$title\": no network (${it.message})") }.getOrNull()
                } ?: return@launch
                if (key != k) return@launch
                segments = found
                Log.i(TAG, "\"$title\" ($artist, ${dur}s): ${segments.size} segments")
                decide()
            }
        }

        override fun onPlaybackStateChanged(state: PlaybackState?) = decide()

        override fun onSessionDestroyed() { stop() }

        /** Where the player is now, in seconds. */
        private fun position(s: PlaybackState): Double {
            val drift = if (s.state == PlaybackState.STATE_PLAYING) (SystemClock.elapsedRealtime() - s.lastPositionUpdateTime) * s.playbackSpeed else 0f
            return (s.position + drift) / 1000.0
        }

        private fun decide() {
            main.removeCallbacks(tick)
            val s = c.playbackState ?: return
            if (segments.isEmpty() || s.state != PlaybackState.STATE_PLAYING) return
            when (val a = Core.next(segments, position(s), s.playbackSpeed, done)) {
                is Action.Skip -> {
                    val seg = a.segment
                    val saved = seg.end - position(s)
                    c.transportControls.seekTo((seg.end * 1000).toLong())
                    done += seg.uuid
                    Stats.add(this@Listener, videoTitle, seg.category, saved)
                    Log.i(TAG, "skipped ${seg.category} ${seg.start}-${seg.end} in \"$videoTitle\"")
                    Toast.makeText(this@Listener, "SponsorSkip: ${label(seg.category)} skipped (${saved.toInt()} s)", Toast.LENGTH_SHORT).show()
                    main.postDelayed(tick, 800)
                }
                is Action.WaitMs -> main.postDelayed(tick, a.ms)
                Action.Idle -> Unit
            }
        }
    }
}

fun label(category: String) = when (category) {
    "sponsor" -> "Sponsor"
    "selfpromo" -> "Self-promo"
    "interaction" -> "\"Like and subscribe\""
    else -> category
}

object Net {
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    /** youtube.com serves a search page only to a browser: it needs a desktop User-Agent and the consent cookie. */
    private val browserHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36",
        "Accept-Language" to "en-US,en",
        "Cookie" to "SOCS=CAESEwgDEgk0ODE3Nzk3MjQaAmVuIAEaBgiA_LyaBg",
    )
    private val cache = object : LinkedHashMap<String, List<Segment>>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, List<Segment>>?) = size > 200
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url)
        for ((name, value) in headers) b.header(name, value)
        http.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
            return r.body!!.string()
        }
    }

    private fun search(query: String): List<Candidate> {
        val q = "https://www.youtube.com/results".toHttpUrl().newBuilder()
            .addQueryParameter("search_query", query).addQueryParameter("hl", "en").build().toString()
        return Core.parseSearch(get(q, browserHeaders))
    }

    private fun segmentsOf(id: String): List<Segment> {
        val cats = Core.CATEGORIES.joinToString(",", "[", "]") { "\"$it\"" }
        val url = "https://sponsor.ajay.app/api/skipSegments/${Core.hashPrefix(id)}".toHttpUrl().newBuilder()
            .addQueryParameter("categories", cats).build().toString()
        return try { Core.parseSegments(get(url), id) }
        catch (e: java.io.IOException) { if (e.message == "HTTP 404") emptyList() else throw e }
    }

    /**
     * Find the video by title and length, then ask SponsorBlock. Keep the result on the phone for offline play.
     * Return null when no result fits: a Wi-Fi login page also gives no result, so nothing is cached then.
     */
    fun segmentsFor(ctx: Context, title: String, artist: String, durationSec: Int?): List<Segment>? {
        val k = "$title|$artist|$durationSec"
        synchronized(cache) { cache[k] }?.let { return it }
        val pick = Core.pick(search("$title $artist".trim()), title, artist, durationSec)
        Log.i(TAG, "lookup \"$title\": ${pick?.id ?: "no match"}")
        pick ?: return null
        val segs = segmentsOf(pick.id)
        Offline.put(ctx, listOf(Saved(pick, segs, System.currentTimeMillis())))
        synchronized(cache) { cache[k] = segs }
        return segs
    }

    /**
     * YouTube downloads a video: keep the segments of each result with exactly this title.
     * The notification has no length, so the choice between them waits until the video plays.
     */
    fun prefetch(ctx: Context, title: String): List<Saved> {
        val now = System.currentTimeMillis()
        val found = Core.sameTitle(search(title), title).take(3).map { Saved(it, segmentsOf(it.id), now) }
        if (found.isNotEmpty()) Offline.put(ctx, found)
        return found
    }
}

/** Segments kept on the phone, for videos that play without network. */
object Offline {
    private var mem: List<Saved>? = null
    private fun file(ctx: Context) = java.io.File(ctx.filesDir, "offline.json")

    @Synchronized private fun all(ctx: Context): List<Saved> = mem ?: runCatching {
        file(ctx).takeIf { it.exists() }?.readText()?.let(Core::decodeSaved)
    }.getOrNull().orEmpty().also { mem = it }

    @Synchronized fun put(ctx: Context, new: List<Saved>) {
        val list = Core.merge(all(ctx), new)
        mem = list
        val f = file(ctx)
        val tmp = java.io.File(f.path + ".tmp")
        tmp.writeText(Core.encodeSaved(list))
        tmp.renameTo(f)
    }

    fun has(ctx: Context, title: String) = Core.sameTitle(all(ctx).map { it.video }, title).isNotEmpty()

    fun find(ctx: Context, title: String, artist: String, durationSec: Int?) = Core.pickSaved(all(ctx), title, artist, durationSec)
}

/** Time saved, kept on the phone. */
object Stats {
    private fun p(ctx: Context) = ctx.getSharedPreferences("hopp", Context.MODE_PRIVATE)
    fun savedSeconds(ctx: Context) = p(ctx).getFloat("saved", 0f).toDouble()
    fun count(ctx: Context) = p(ctx).getInt("count", 0)
    fun recent(ctx: Context): List<String> = (p(ctx).getString("recent", "") ?: "").split('\n').filter { it.isNotBlank() }

    fun add(ctx: Context, title: String, category: String, seconds: Double) {
        val pr = p(ctx)
        val line = "${System.currentTimeMillis()}\t$category\t${seconds.toInt()}\t$title"
        val recent = (listOf(line) + recent(ctx)).take(30).joinToString("\n")
        pr.edit().putFloat("saved", (savedSeconds(ctx) + seconds).toFloat())
            .putInt("count", count(ctx) + 1).putString("recent", recent).apply()
    }
}
