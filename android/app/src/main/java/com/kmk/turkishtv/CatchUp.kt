package com.kmk.turkishtv

import android.app.Activity
import android.app.AlertDialog

/**
 * "Have you seen the earlier ones?"
 *
 * Someone who watched the first three seasons elsewhere starts here at
 * season four, and from that moment the app is wrong about them for good:
 * Continue Watching keeps offering season four episode one, the series
 * page keeps opening on episode one, and Tonight keeps recommending a
 * show they are already deep into. One question, asked at the moment they
 * jump in, corrects every later guess the app makes about that series.
 *
 * Asked at most once per series, and the answer is remembered either way.
 * A viewer who deliberately skips around should not be nagged for it.
 */
object CatchUp {

    /** below this it is probably a deliberate skip, not jumping in partway */
    private const val MIN_EARLIER = 2

    data class Ep(val id: String, val season: Int, val episode: Int)

    /**
     * Ask if it applies, then run [onProceed] whatever the answer. Playback
     * is never blocked by this: the dialog is about bookkeeping, and
     * dismissing it still plays the episode.
     */
    fun maybeAsk(activity: Activity, seriesId: String, all: List<Ep>, chosen: Ep,
                 onProceed: () -> Unit) {
        if (activity.isFinishing || asked(activity, seriesId)) { onProceed(); return }
        val earlier = earlierUnwatched(activity, all, chosen)
        if (earlier.size < MIN_EARLIER) { onProceed(); return }

        markAsked(activity, seriesId)
        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Seen the earlier ones?")
            .setMessage(
                "You are starting at season ${chosen.season}, episode ${chosen.episode}. " +
                "Shall I mark the ${earlier.size} episodes before it as watched, so the " +
                "app knows where you are?")
            .setPositiveButton("Yes, mark them") { _, _ ->
                WatchState.markWatched(activity, earlier.map { it.id })
                onProceed()
            }
            .setNegativeButton("No, just play") { _, _ -> onProceed() }
            .setOnCancelListener { onProceed() }
            .show()
    }

    /**
     * Everything before the chosen episode that there is no evidence of
     * having been watched - no mark, no finished history entry, and no
     * saved position worth resuming.
     */
    private fun earlierUnwatched(activity: Activity, all: List<Ep>, chosen: Ep): List<Ep> {
        val marked = WatchState.watchedIds(activity)
        val history = WatchState.history(activity).associateBy { it.videoId }
        return all.filter { before(it, chosen) }
            .filter { it.id !in marked }
            .filter { history[it.id]?.isFinished != true }
            .filter { WatchState.getPosition(activity, it.id) <= Config.RESUME_THRESHOLD_MS }
    }

    // ------------------------------------------------------------------
    // Where a series should open
    // ------------------------------------------------------------------

    /** @param index -1 when there is nothing to open on at all */
    data class Landing(val index: Int, val isResume: Boolean)

    /**
     * Which episode the series page should land on.
     *
     * This used to be "find the series in the watch history, and if it is
     * not there, open episode one". History is capped at twelve entries,
     * so watching a dozen other things quietly evicted a series and the
     * page forgot a viewer who was four seasons in - while the per-episode
     * positions that prove otherwise were still sitting on disk, uncapped.
     * Marking earlier episodes as watched did not count either.
     *
     * So the evidence is read in order of how strong it is: something
     * genuinely part-watched beats the episode after the last finished
     * one, which beats starting at the beginning. [done] is the screen's
     * own idea of finished, so marks and positions both count.
     */
    fun <T> landing(ctx: android.content.Context, items: List<T>,
                    idOf: (T) -> String, done: (T) -> Boolean): Landing {
        if (items.isEmpty()) return Landing(-1, false)
        val history = WatchState.history(ctx).associateBy { it.videoId }

        // 1. part-watched and not finished - the most recently touched
        val partWatched = items.withIndex().filter { (_, e) ->
            if (done(e)) return@filter false
            val id = idOf(e)
            val h = history[id]
            (h != null && !h.isFinished && h.positionMs > Config.RESUME_THRESHOLD_MS) ||
                WatchState.getPosition(ctx, id) > Config.RESUME_THRESHOLD_MS
        }.maxByOrNull { (_, e) -> history[idOf(e)]?.ts ?: 0L }
        if (partWatched != null) return Landing(partWatched.index, true)

        // 2. the one after the last episode there is any evidence of finishing
        val lastDone = items.indexOfLast { done(it) }
        if (lastDone >= 0) return Landing(minOf(lastDone + 1, items.size - 1), false)

        return Landing(0, false)
    }

    private fun before(a: Ep, b: Ep): Boolean =
        a.season < b.season || (a.season == b.season && a.episode < b.episode)

    private fun asked(activity: Activity, seriesId: String): Boolean =
        Profiles.watchPrefs(activity).getBoolean("catchup_$seriesId", false)

    private fun markAsked(activity: Activity, seriesId: String) {
        Profiles.watchPrefs(activity).edit().putBoolean("catchup_$seriesId", true).apply()
    }
}
