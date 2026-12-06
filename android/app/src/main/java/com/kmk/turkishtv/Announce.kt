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
    private const val CURRENT = "v72"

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
            .setTitle("Two things fixed")
            .setMessage(
                "Trailers — a trailer that would not play used to leave a " +
                "black screen with nothing on it. It now says why, and " +
                "offers the YouTube app instead.\n\n" +
                "Films on the VLC player — when a source died, the player " +
                "sat on it rather than moving to the next one. It now moves " +
                "on by itself, and keeps your place when it does.")
            .setPositiveButton("Have a look", null)
            .setNeutralButton("Open Settings") { _, _ ->
                activity.startActivity(Intent(activity, SettingsActivity::class.java))
            }
            .show()
    }
}
