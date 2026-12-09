package com.kmk.turkishtv

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * The shared shelf: one row everybody on Wahab TV sees.
 *
 * Everything else in this app is private - your list, your history, your
 * profile. This is the communal surface. Anyone puts a film or a series
 * on it, everyone sees it, and it says who put it there.
 *
 * Deliberately not the household inbox: that needs two TVs paired by a
 * code and is addressed to one person. This needs no setup at all.
 *
 * The verdicts are the point of it. Sharing something into silence is
 * worse than not sharing it, so anyone can answer in one press and
 * whoever shared it sees what everybody thought.
 */
object Shared {

    private val http = Http.withTimeouts(8, 10, 10)
    private val JSON = "application/json".toMediaType()

    /** @param counts verdict id -> how many said it */
    data class Item(
        val shareId: String, val by: String, val at: Long, val note: String,
        val kind: String, val id: String, val name: String,
        val poster: String?, val background: String?, val year: String?,
        val counts: Map<String, Int>, val verdicts: List<Verdict>,
        val mine: String?, val canRemove: Boolean
    ) {
        val votes: Int get() = counts.values.sum()
    }

    data class Verdict(val by: String, val verdict: String)

    /** id -> label, as the server defines them; the app never invents one */
    data class Option(val id: String, val label: String)

    private var optionCache: List<Option> = emptyList()

    /** the wording, from the server, with a sane fallback before the first fetch */
    fun options(): List<Option> =
        optionCache.ifEmpty {
            listOf(Option("top", "Top movie"), Option("lekker", "Lekker"),
                   Option("ok", "Ag, it's OK"), Option("kak", "Kak movie"))
        }

    fun labelOf(id: String?): String =
        options().firstOrNull { it.id == id }?.label ?: ""

    // ------------------------------------------------------------ transport

    private fun who(ctx: Context) =
        "deviceId=" + enc(Household.deviceId(ctx)) + "&name=" + enc(me(ctx))

    private fun me(ctx: Context): String = Profiles.activeName(ctx).ifBlank { "Someone" }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun post(path: String, body: JSONObject): JSONObject {
        val req = Request.Builder()
            .url(Config.BASE_URL + path)
            .post(body.toString().toRequestBody(JSON))
            .build()
        http.newCall(req).execute().use { resp ->
            return JSONObject(resp.body?.string() ?: "{}")
        }
    }

    private fun body(ctx: Context) = JSONObject()
        .put("deviceId", Household.deviceId(ctx))
        .put("name", me(ctx))

    // ------------------------------------------------------------ the shelf

    /** Blocking. The shelf changes the moment anyone shares, so it is never cached. */
    fun list(ctx: Context): List<Item> {
        val req = Request.Builder().url(Config.BASE_URL + "/shared?" + who(ctx)).build()
        val json = http.newCall(req).execute().use { r ->
            JSONObject(r.body?.string() ?: "{}")
        }
        json.optJSONArray("verdictSet")?.let { arr ->
            optionCache = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Option(o.optString("id"), o.optString("label"))
            }
        }
        val items = json.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { i ->
            val o = items.getJSONObject(i)
            val counts = HashMap<String, Int>()
            o.optJSONObject("counts")?.let { c ->
                c.keys().forEach { k -> counts[k] = c.optInt(k) }
            }
            val vs = ArrayList<Verdict>()
            o.optJSONArray("verdicts")?.let { a ->
                for (j in 0 until a.length()) {
                    val v = a.getJSONObject(j)
                    vs.add(Verdict(v.optString("by"), v.optString("verdict")))
                }
            }
            Item(
                shareId = o.optString("shareId"),
                by = o.optString("by"),
                at = o.optLong("at"),
                note = o.optString("note"),
                kind = o.optString("kind"),
                id = o.optString("id"),
                name = o.optString("name"),
                poster = o.optString("poster").takeIf { it.isNotEmpty() },
                background = o.optString("background").takeIf { it.isNotEmpty() },
                year = o.optString("year").takeIf { it.isNotEmpty() },
                counts = counts,
                verdicts = vs,
                mine = o.optString("mine").takeIf { it.isNotEmpty() && it != "null" },
                canRemove = o.optBoolean("canRemove")
            )
        }
    }

    /** @return null on success, otherwise what went wrong */
    fun add(ctx: Context, kind: String, id: String, name: String,
            poster: String?, background: String?, year: String?, note: String = ""): String? {
        val item = JSONObject()
            .put("kind", kind).put("id", id).put("name", name)
            .put("poster", poster ?: "").put("background", background ?: "")
            .put("year", year ?: "").put("note", note)
        return runCatching { post("/shared/add", body(ctx).put("item", item)) }
            .map { it.optString("error").takeIf { e -> e.isNotEmpty() } }
            .getOrElse { "Could not reach the shelf" }
    }

    fun remove(ctx: Context, shareId: String): String? =
        runCatching { post("/shared/remove", body(ctx).put("shareId", shareId)) }
            .map { it.optString("error").takeIf { e -> e.isNotEmpty() } }
            .getOrElse { "Could not reach the shelf" }

    /** An empty [verdict] clears whatever was left before. */
    fun react(ctx: Context, shareId: String, verdict: String): String? =
        runCatching {
            post("/shared/react", body(ctx).put("shareId", shareId).put("verdict", verdict))
        }
            .map { it.optString("error").takeIf { e -> e.isNotEmpty() } }
            .getOrElse { "Could not reach the shelf" }

    /** Is this title already on the shelf? Blocking; used to label the Save sheet. */
    fun has(ctx: Context, kind: String, id: String): Boolean =
        runCatching { list(ctx).any { it.kind == kind && it.id == id } }.getOrDefault(false)
}
