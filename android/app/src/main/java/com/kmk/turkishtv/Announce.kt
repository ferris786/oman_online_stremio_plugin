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
    private const val CURRENT = "v75"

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
            .setTitle("Where you left off")
            .setMessage(
                "A series now opens on the season and episode you are " +
                "actually up to. It was falling back to season one as soon " +
                "as the series dropped out of the recent list, and English " +
                "series did it every single time.\n\n" +
                "Search no longer answers from an old copy. A title you " +
                "looked for earlier and could not find — try it again.\n\n" +
                "Cast, and marking earlier episodes as watched, are both " +
                "still here from the last update.")
            .setPositiveButton("Have a look", null)
            .setNeutralButton("Open Settings") { _, _ ->
                activity.startActivity(Intent(activity, SettingsActivity::class.java))
            }
            .show()
    }
}
