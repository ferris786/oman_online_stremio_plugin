package com.kmk.turkishtv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Embedded VLC player for English movies (chosen in Settings). libVLC decodes
 * virtually everything in software where the device decoder bails - it exists
 * precisely for the HEVC/Dolby-Vision files ExoPlayer struggles with on
 * some TVs. Turkish playback always stays on ExoPlayer.
 *
 * Controls: OK pause/play, LEFT/RIGHT seek 10s, MENU source browser,
 * Channel +/- cycles sources, BACK saves position and exits.
 */
class VlcPlayerActivity : Activity() {

    data class VStream(val name: String, val title: String, val url: String,
                       val hash: String, val dn: String, val cached: Boolean,
                       val fileIdx: Int = -1, val epTag: String = "")

    private lateinit var libVlc: LibVLC
    private lateinit var mp: MediaPlayer
    private lateinit var videoLayout: VLCVideoLayout
    private lateinit var status: TextView

    private var streams: List<VStream> = emptyList()
    private var streamIndex = 0
    private var videoId = ""
    private var started = false
    /** VLC has said Playing for the current source - retries depend on it */
    private var playbackStarted = false
    /** where the current run of automatic source-hopping began */
    private var firstTried = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // see PlayerActivity: the manifest attribute does nothing on <activity>
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_vlc_player)

        videoId = intent.getStringExtra("videoId") ?: run { finish(); return }
        val streamsJson = intent.getStringExtra("streamsJson") ?: run { finish(); return }
        status = findViewById(R.id.vlcStatus)
        videoLayout = findViewById(R.id.vlcVideoLayout)

        val arr = org.json.JSONArray(streamsJson)
        val list = ArrayList<VStream>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(VStream(o.optString("name"), o.optString("title"), o.optString("url"),
                o.optString("hash", ""), o.optString("dn", ""), o.optBoolean("cached", true),
                o.optInt("fileIdx", -1), o.optString("epTag", "")))
        }
        streams = list
        streamIndex = intent.getIntExtra("startIndex", 0).coerceIn(0, (list.size - 1).coerceAtLeast(0))
        firstTried = streamIndex
        Diag.log("vlc", "opening", mapOf("videoId" to videoId, "sources" to streams.size))

        libVlc = LibVLC(this, arrayListOf("--no-drop-late-frames", "--no-skip-frames"))
        mp = MediaPlayer(libVlc)
        mp.attachViews(videoLayout, null, false, false)
        // These are libVLC's own constants. This used to test `event.type ==
        // 516`, which is not an event at all - EncounteredError is 266 - so the
        // branch never ran once and a dead source sat on a black screen
        // forever instead of moving to the next one. Never hard-code the
        // numbers; EndReached is 265 and EncounteredError 266 in 3.5.1.
        //
        // The callback arrives on a libVLC thread, and calling mp.stop() from
        // one deadlocks, so every branch hops to the main thread first.
        mp.setEventListener(object : MediaPlayer.EventListener {
            override fun onEvent(event: MediaPlayer.Event) {
                when (event.type) {
                    MediaPlayer.Event.Playing -> runOnUiThread { onPlaying() }
                    MediaPlayer.Event.EncounteredError -> runOnUiThread { onVlcError() }
                    MediaPlayer.Event.EndReached -> runOnUiThread { onEndReached() }
                }
            }
        })

        findViewById<TextView>(R.id.vlcHint).postDelayed({ findViewById<TextView>(R.id.vlcHint).visibility = View.GONE }, 6000)
        playCurrent()
        status.postDelayed(saveLoop, 10_000)
    }

    private fun playCurrent(resume: Boolean = true) {
        if (streams.isEmpty()) { finish(); return }
        val s = streams[streamIndex]
        status.text = "${streamIndex + 1}/${streams.size} · ${s.name} · VLC"
        started = false

        when {
            s.url.startsWith("http") -> startMedia(s.url, resume)
            s.hash.isNotEmpty() -> resolveThenPlay(s, resume)
            else -> tryNextSource("Source has no playable link")
        }
    }

    private fun startMedia(url: String, resume: Boolean) {
        val pos = if (resume) WatchState.getPosition(this, videoId) else 0L
        val media = Media(libVlc, Uri.parse(url))
        mp.media = media
        media.release()
        mp.play()
        if (pos > Config.RESUME_THRESHOLD_MS) {
            mp.setTime(pos, true)
            Toast.makeText(this, "Resuming", Toast.LENGTH_SHORT).show()
        }
        started = true
    }

    private fun resolveThenPlay(s: VStream, resume: Boolean) {
        val key = Torbox.apiKey(this)
        if (key == null) {
            Toast.makeText(this, "Add your TorBox key in Settings first", Toast.LENGTH_LONG).show()
            finish(); return
        }
        status.text = "Resolving ${s.name}…"
        Thread {
            val result = if (s.cached) Torbox.resolveStream(key, s.hash, s.dn.ifEmpty { s.name }, s.fileIdx, s.epTag)
            else resolveUncachedBlocking(key, s)
            runOnUiThread {
                if (result.startsWith("http")) {
                    streams = streams.toMutableList().also { it[streamIndex] = s.copy(url = result) }
                    startMedia(result, resume)
                } else {
                    Diag.error("vlc", "resolve failed", mapOf(
                        "source" to s.name, "reply" to result))
                    Toast.makeText(this, result, Toast.LENGTH_LONG).show()
                    tryNextSource("Could not resolve ${s.name}")
                }
            }
        }.start()
    }

    /** download-on-demand for ⏳ sources (same flow as the Exo player) */
    private fun resolveUncachedBlocking(key: String, s: VStream): String {
        val torrentId = Torbox.startDownload(key, s.hash, s.dn.ifEmpty { s.name })
        if (torrentId <= 0) return "Could not start download (plan limit reached?)"
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 30 * 60 * 1000) {
            val p = Torbox.downloadProgress(key, torrentId)
            if (p.ready) return Torbox.resolveStream(key, s.hash, s.dn.ifEmpty { s.name }, s.fileIdx, s.epTag)
            runOnUiThread { status.text = "⏳ ${p.percent}% · ${String.format("%.1f", p.speedMbps)} MB/s" }
            Thread.sleep(2500)
        }
        return "Download timed out"
    }

    private fun currentSourceName(): String = streams.getOrNull(streamIndex)?.name ?: "-"

    /** VLC has decoded something, so this source is good. */
    private fun onPlaying() {
        if (playbackStarted) return
        playbackStarted = true
        Diag.log("vlc", "playing", mapOf(
            "source" to currentSourceName(),
            "host" to Diag.host(streams.getOrNull(streamIndex)?.url)))
    }

    private fun onVlcError() {
        Diag.error("vlc", "encountered error", mapOf(
            "source" to currentSourceName(),
            "host" to Diag.host(streams.getOrNull(streamIndex)?.url),
            "started" to playbackStarted,
            "posS" to mp.getTime() / 1000,
            "durS" to mp.getLength() / 1000) + Diag.memory())
        Diag.flushSoon()
        // once a film is running, silently jumping to another source loses the
        // viewer's place for what is usually a blip; say so and stay put
        if (playbackStarted) Toast.makeText(this, "Playback error", Toast.LENGTH_LONG).show()
        else tryNextSource("Source failed")
    }

    /**
     * VLC reports EndReached for a film that finished AND for a source that
     * died, exactly as ExoPlayer does with STATE_ENDED. Treating the second
     * as a finish is what drops the viewer on the home screen halfway
     * through, so the position decides which one happened.
     */
    private fun onEndReached() {
        val dur = mp.getLength()
        val pos = mp.getTime()
        if (dur > 0 && pos < dur * 92 / 100) {
            Diag.error("vlc", "ENDED EARLY", mapOf(
                "posS" to pos / 1000, "durS" to dur / 1000,
                "pct" to pos * 100 / dur,
                "source" to currentSourceName(),
                "host" to Diag.host(streams.getOrNull(streamIndex)?.url)) + Diag.memory())
            Diag.flushSoon()
            WatchState.savePosition(this, videoId, pos)
            tryNextSource("Source stopped at ${pos / 1000}s")
            return
        }
        Diag.log("vlc", "finished", mapOf("posS" to pos / 1000, "durS" to dur / 1000))
        if (dur > 0) WatchState.updateHistoryPosition(this, videoId, dur, dur)
        WatchState.clearPosition(this, videoId)
        finish()
    }

    /**
     * Move to the next source after a failure. Stops after one full lap:
     * cycling the list forever puts up a toast per source and never tells
     * the viewer that nothing here is going to play.
     */
    private fun tryNextSource(reason: String) {
        if (streams.isEmpty()) { finish(); return }
        val next = (streamIndex + 1) % streams.size
        if (streams.size == 1 || next == firstTried) {
            Diag.error("vlc", "all sources failed", mapOf(
                "count" to streams.size, "reason" to reason))
            Diag.flushSoon()
            Toast.makeText(this, "$reason - nothing else to try", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        Toast.makeText(this, "$reason - trying ${streams[next].name}", Toast.LENGTH_SHORT).show()
        // carry the viewer's place across a source that died mid-film, but
        // start from the top when nothing had played at all
        val carry = playbackStarted
        playbackStarted = false
        streamIndex = next
        mp.stop()
        playCurrent(resume = carry)
    }

    /** A source the viewer picked. Their choice restarts the failure lap. */
    private fun switchTo(index: Int) {
        if (streams.isEmpty()) return
        streamIndex = ((index % streams.size) + streams.size) % streams.size
        firstTried = streamIndex
        playbackStarted = false
        mp.stop()
        playCurrent(resume = false)
    }

    private val saveLoop = object : Runnable {
        override fun run() {
            if (started && mp.isPlaying) {
                WatchState.savePosition(this@VlcPlayerActivity, videoId, mp.getTime())
                WatchState.updateHistoryPosition(this@VlcPlayerActivity, videoId, mp.getTime(), mp.getLength())
            }
            status.postDelayed(this, 10_000)
        }
    }

    private fun showSourceBrowser() {
        if (streams.isEmpty()) return
        val names = streams.mapIndexed { i, s ->
            (if (i == streamIndex) "▶ " else "   ") +
                (if (s.cached) "⚡ " else "⏳ ") + s.title
        }.toTypedArray()
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog)
            .setTitle("Sources (${streams.size})")
            .setItems(names) { d, which ->
                d.dismiss()
                if (which != streamIndex) switchTo(which)
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                if (mp.isPlaying) mp.pause() else mp.play(); return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                mp.setTime((mp.getTime() + 10_000).coerceAtMost(mp.getLength() - 1000), true); return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                mp.setTime((mp.getTime() - 10_000).coerceAtLeast(0), true); return true
            }
            KeyEvent.KEYCODE_CHANNEL_UP -> { switchTo(streamIndex + 1); return true }
            KeyEvent.KEYCODE_CHANNEL_DOWN -> { switchTo(streamIndex - 1); return true }
            KeyEvent.KEYCODE_MENU -> { showSourceBrowser(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onStop() {
        if (started) {
            WatchState.savePosition(this, videoId, mp.getTime())
            WatchState.updateHistoryPosition(this, videoId, mp.getTime(), mp.getLength())
        }
        status.removeCallbacks(saveLoop)
        super.onStop()
    }

    override fun onDestroy() {
        mp.stop()
        mp.detachViews()
        mp.release()
        libVlc.release()
        super.onDestroy()
    }
}
