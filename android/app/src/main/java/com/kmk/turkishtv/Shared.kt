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
 *
 * Every call carries the viewer's CURRENT picture - painted set, drawn
 * icon, or a photo made on their phone, which is a link to the server's
 * /avatars - and the server draws every share and vote with each
 * person's latest. Changing your picture changes it everywhere.
 */
object Shared {

    private val http = Http.withTimeouts(8, 10, 10)
    private val JSON = "application/json".toMediaType()

    /** @param counts verdict id -> how many said it */
    data class Item(
        val shareId: String, val by: String, val byIcon: String, val byColour: Int?,
        val at: Long, val note: String,
        val kind: String, val id: String, val name: String,
        val poster: String?, val background: String?, val year: String?,
        val counts: Map<String, Int>, val verdicts: List<Verdict>,
        val mine: String?, val canRemove: Boolean,
        /** the item as the server sent it, to hand to the rating screen */
        val raw: String
    ) {
        val votes: Int get() = counts.values.sum()
        val sharer: Profiles.Profile get() = face(by, byIcon, byColour)
    }

    data class Verdict(val by: String, val verdict: String, val at: Long,
                       val icon: String, val colour: Int?) {
        val face: Profiles.Profile get() = face(by, icon, colour)
    }

    /** a verdict as the server defines it; the app never invents one */
    data class Option(val id: String, val label: String, val emoji: String,
                      val colour: Int, val hint: String)

    @Volatile private var optionCache: List<Option> = emptyList()
    @Volatile private var noteCache: List<String> = emptyList()

    private val FALLBACK = listOf(
        Option("kaktops", "Kak Tops", "🔥", 0xFFF2C14E.toInt(), "the best"),
        Option("lekker", "Lekker", "👌", 0xFF6FD27A.toInt(), "good, enjoyed it"),
        Option("mid", "Mid", "😐", 0xFFCFC8B8.toInt(), "it was fine"),
        Option("kak", "Kak", "💩", 0xFFE2553A.toInt(), "don't bother"))

    /** the server's wording, with a sane fallback before the first fetch */
    fun options(): List<Option> = optionCache.ifEmpty { FALLBACK }

    fun option(id: String?): Option? = options().firstOrNull { it.id == id }

    fun labelOf(id: String?): String = option(id)?.label ?: ""

    /** one-press comments for sharing; typing on a TV is what nobody does */
    fun notes(): List<String> = noteCache.ifEmpty {
        listOf("Trust me on this one", "Proper laugh", "Edge of your seat",
               "Bring tissues", "Watch it with the family", "Underrated gem",
               "So bad it's good")
    }

    /** someone's face, drawable by Avatars.paint whatever TV they are on */
    fun face(name: String, icon: String, colour: Int?): Profiles.Profile =
        Profiles.Profile("", name.ifBlank { "?" },
            colour ?: Profiles.colourFor(name), icon)

    // ------------------------------------------------------------ transport

    private fun me(ctx: Context): Profiles.Profile = Profiles.active(ctx)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun who(ctx: Context): String {
        val p = me(ctx)
        return "deviceId=" + enc(Household.deviceId(ctx)) +
            "&name=" + enc(p.name.ifBlank { "Someone" }) +
            "&icon=" + enc(p.icon) + "&colour=" + p.colour
    }

    private fun body(ctx: Context): JSONObject {
        val p = me(ctx)
        return JSONObject()
            .put("deviceId", Household.deviceId(ctx))
            .put("name", p.name.ifBlank { "Someone" })
            .put("icon", p.icon)
            .put("colour", p.colour)
    }

    private fun post(path: String, body: JSONObject): JSONObject {
        val req = Request.Builder()
            .url(Config.BASE_URL + path)
            .post(body.toString().toRequestBody(JSON))
            .build()
        http.newCall(req).execute().use { resp ->
            return JSONObject(resp.body?.string() ?: "{}")
        }
    }

    private fun colourOf(o: JSONObject, k: String): Int? =
        if (o.isNull(k) || !o.has(k)) null else o.optLong(k).toInt()

    private fun hex(s: String?, fallback: Int): Int =
        runCatching { android.graphics.Color.parseColor(s) }.getOrDefault(fallback)

    /** Parse one item. Public so the rating screen can rebuild what it was handed. */
    fun parseItem(o: JSONObject): Item {
        val counts = HashMap<String, Int>()
        o.optJSONObject("counts")?.let { c -> c.keys().forEach { k -> counts[k] = c.optInt(k) } }
        val vs = ArrayList<Verdict>()
        o.optJSONArray("verdicts")?.let { a ->
            for (j in 0 until a.length()) {
                val v = a.getJSONObject(j)
                vs.add(Verdict(v.optString("by"), v.optString("verdict"), v.optLong("at"),
                    v.optString("icon"), colourOf(v, "colour")))
            }
        }
        return Item(
            shareId = o.optString("shareId"),
            by = o.optString("by"),
            byIcon = o.optString("byIcon"),
            byColour = colourOf(o, "byColour"),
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
            canRemove = o.optBoolean("canRemove"),
            raw = o.toString()
        )
    }

    // ------------------------------------------------------------ the shelf

    /** Blocking. The shelf changes the moment anyone shares, so it is never cached. */
    fun list(ctx: Context): List<Item> {
        val req = Request.Builder().url(Config.BASE_URL + "/shared?" + who(ctx)).build()
        val json = http.newCall(req).execute().use { r -> JSONObject(r.body?.string() ?: "{}") }
        json.optJSONArray("verdictSet")?.let { arr ->
            optionCache = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Option(o.optString("id"), o.optString("label"), o.optString("emoji"),
                    hex(o.optString("colour"), 0xFFE9E2D0.toInt()), o.optString("hint"))
            }
        }
        json.optJSONArray("notes")?.let { arr ->
            noteCache = (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
        }
        val items = json.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).map { parseItem(items.getJSONObject(it)) }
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

    // ------------------------------------------------------------ what wins

    /**
     * The verdict a poster is stamped with. A tie between the top two is
     * a SPLIT, shown with both of the tied verdicts' icons - a love-it-or-
     * hate-it split says something a plain "split" does not.
     *
     * @return null when nobody has said anything yet
     */
    data class Lead(val text: String, val leftEmoji: String, val rightEmoji: String?,
                    val colour: Int)

    fun lead(e: Item): Lead? {
        if (e.votes == 0) return null
        val ranked = e.counts.entries.sortedByDescending { it.value }
        val first = ranked[0]
        val second = ranked.getOrNull(1)
        if (second != null && second.value == first.value) {
            val a = option(first.key); val b = option(second.key)
            // best on the left, worst on the right, whichever order they tied in
            val (l, r) = listOfNotNull(a, b).sortedBy { o -> options().indexOf(o) }
                .let { it.getOrNull(0) to it.getOrNull(1) }
            return Lead("SPLIT", l?.emoji ?: "", r?.emoji, 0xFFE9E2D0.toInt())
        }
        val o = option(first.key) ?: return null
        return Lead(o.label.uppercase(), o.emoji, null, o.colour)
    }
}
