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
    private const val CURRENT = "v77"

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
            .setTitle("The shared shelf, properly")
            .setMessage(
                "Every shared film now wears its verdict, stamped right on " +
                "the poster: 🔥 Kak Tops, 👌 Lekker, 😐 Mid or 💩 Kak. You " +
                "can see who shared it, everyone who rated it, and a red NEW " +
                "on anything you haven't looked at yet.\n\n" +
                "Hold OK on a shared film to rate it, and watch the stamp " +
                "land. When you share something, pick a comment to go with " +
                "it - it shows in a speech bubble on the big picture.\n\n" +
                "You'll get a pop-up when someone shares something new, or " +
                "rates something you shared. And the Action, Comedy and " +
                "other rows on Movies and TV now keep going instead of " +
                "stopping early.")
            .setPositiveButton("Have a look", null)
            .setNeutralButton("Open Settings") { _, _ ->
                activity.startActivity(Intent(activity, SettingsActivity::class.java))
            }
            .show()
    }
}
