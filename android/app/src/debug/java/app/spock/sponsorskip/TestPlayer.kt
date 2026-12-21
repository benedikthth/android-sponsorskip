package app.spock.sponsorskip

import android.app.Activity
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.widget.TextView

/** Pretends to play "8 PC Upgrades That Are Still Cheap" from a start position, and logs every seek. */
class TestPlayer : Activity() {
    private lateinit var session: MediaSession

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val start = intent.getLongExtra("pos", 60_000)
        setContentView(TextView(this).apply { text = "Test player"; textSize = 24f })
        session = MediaSession(this, "TestPlayer")
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "8 PC Upgrades That Are Still Cheap")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Linus Tech Tips")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 1_042_000).build())
        session.setCallback(object : MediaSession.Callback() {
            override fun onSeekTo(pos: Long) {
                Log.i("SponsorSkipTest", "seek to $pos")
                play(pos)
            }
        })
        session.isActive = true
        play(start)
    }

    private fun play(pos: Long) = session.setPlaybackState(PlaybackState.Builder()
        .setActions(PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_PLAY_PAUSE)
        .setState(PlaybackState.STATE_PLAYING, pos, 1f, SystemClock.elapsedRealtime()).build())

    override fun onDestroy() { session.release(); super.onDestroy() }
}
