package com.kmk.turkishtv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The curated list catalogue, held locally.
 *
 * The Movies page shuffles this on every visit, and that happens while
 * the section is being built on the main thread - where a network call
 * throws NetworkOnMainThreadException and would be swallowed, leaving
 * the surprise rows silently missing for ever.
 *
 * So the catalogue is fetched in the background and kept: in memory for
 * this run, and in prefs so the very first Movies visit after a restart
 * already has something to shuffle. It is names only - about seventy
 * short rows - so it costs nothing to keep.
 */
object Lists {

    private const val KEY = "list_catalogue"

    @Volatile private var memory: List<Api.ListInfo> = emptyList()

    /** Never touches the network. Safe to call while building a screen. */
    fun cached(ctx: Context): List<Api.ListInfo> {
        memory.takeIf { it.isNotEmpty() }?.let { return it }
        val raw = Profiles.devicePrefs(ctx).getString(KEY, null) ?: return emptyList()
        val parsed = runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map {
                val o = a.getJSONObject(it)
                Api.ListInfo(o.optString("id"), o.optString("title"),
                    o.optString("subtitle").takeIf { s -> s.isNotEmpty() })
            }
        }.getOrDefault(emptyList())
        memory = parsed
        return parsed
    }

    /** Fetch in the background and remember. Cheap enough to call on launch. */
    fun refresh(ctx: Context) {
        Thread {
            val fresh = runCatching { Api.lists() }.getOrDefault(emptyList())
            if (fresh.isEmpty()) return@Thread
            memory = fresh
            val a = JSONArray()
            for (l in fresh) {
                a.put(JSONObject()
                    .put("id", l.id)
                    .put("title", l.title)
                    .put("subtitle", l.subtitle ?: ""))
            }
            runCatching {
                Profiles.devicePrefs(ctx).edit().putString(KEY, a.toString()).apply()
            }
        }.start()
    }
}
