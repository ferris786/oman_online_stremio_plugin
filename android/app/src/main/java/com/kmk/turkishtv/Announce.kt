package com.kmk.turkishtv

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent

/**
 * Telling the viewer something new exists.
 *
 * Features kept arriving in Settings where nobody went looking: the named
 * lists sat unused for weeks, and the photo-from-phone upload may as well
 * not have shipped. A thing nobody can find was not really delivered, so
 * each release that adds something worth knowing says so once, on the home
 * screen, and offers to turn it on there and then.
 *
 * Shown once per announcement id, device-wide rather than per profile:
 * it is news about the app, not about whoever is watching.
 */
object Announce {

    private const val KEY = "announced"

    /**
     * Bump this when there is something new to say, and update the text
     * below. An id that has already been seen never shows again.
     */
    private const val CURRENT = "v76"

    fun pending(activity: Activity): Boolean =
        Profiles.devicePrefs(activity).getString(KEY, "") != CURRENT

    private fun markSeen(activity: Activity) {
        Profiles.devicePrefs(activity).edit().putString(KEY, CURRENT).apply()
    }

    /** Shows the notice if it has not been seen. Safe to call every launch. */
    fun maybeShow(activity: Activity) {
        if (!pending(activity)) return
        if (activity.isFinishing) return
        markSeen(activity)   // seen once, whatever they choose

        AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Shared, and a lot more to watch")
            .setMessage(
                "Shared with everyone — put a film or series on the shared " +
                "shelf from the Save menu and everyone sees it, with your " +
                "name on it. Hold OK on anything there to say what you " +
                "thought: Top movie, Lekker, Ag it's OK, or Kak movie. " +
                "Whoever shared it sees who said what.\n\n" +
                "Movies is different every time — a new handful of themed " +
                "rows on every visit, out of seventy-odd, and they now run " +
                "on for hundreds of films instead of stopping at twenty. " +
                "Look for the lost ones: Nobody Saw This One, Buried in the " +
                "Eighties, Worth the Subtitles.\n\n" +
                "Trailers take the remote — ◀ ▶ skip ten seconds, OK " +
                "pauses, ▼ starts it again.")
            .setPositiveButton("Have a look", null)
            .setNeutralButton("Open Settings") { _, _ ->
                activity.startActivity(Intent(activity, SettingsActivity::class.java))
            }
            .show()
    }
}
