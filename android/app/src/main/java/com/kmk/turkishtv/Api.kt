package com.kmk.turkishtv

import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Thin client for the Stremio-addon HTTP interface:
 *   /catalog/series/osmanonline_catalog.json -> { metas: [...] }
 *   /meta/series/{id}.json                  -> { meta: { videos: [...] } }
 *   /stream/series/{videoId}.json           -> { streams: [...] }
 *
 * v5: catalog/meta carry TMDB enrichment (backdrops, logos, genres, air
 * dates, per-episode stills/overviews/runtimes). All new fields are optional
 * so the app keeps working against an older server.
 */
object Api {

    data class Series(
        val id: String, val name: String, val poster: String?, val description: String?,
        val background: String? = null, val logo: String? = null,
        val genres: List<String> = emptyList(), val year: String? = null,
        val lastAired: String? = null, val nextAir: String? = null,
        val episodeCount: Int = 0, val seasonCount: Int = 0,
        val trailer: String? = null, val rating: String? = null
    ) {
        /** aired within the last N days (server date strings are yyyy-mm-dd) */
        fun airedWithinDays(days: Int): Boolean = Ui.daysSince(lastAired)?.let { it in 0..days } ?: false
    }

    data class Episode(
        val id: String, val title: String, val season: Int, val episode: Int,
        val thumbnail: String? = null, val overview: String? = null,
        val runtimeMin: Int = 0, val released: String? = null
    ) {
        /** absolute episode number as the sites count it (from the id) */
        val absNumber: Int get() = Regex("episode-(\\d+)").find(id)?.groupValues?.get(1)?.toIntOrNull() ?: episode
        val isUnaired: Boolean get() = Ui.daysSince(released)?.let { it < 0 } ?: false
    }

    data class SeriesMeta(
        val id: String, val name: String, val poster: String?, val background: String?,
        val logo: String?, val description: String?, val genres: List<String>,
        val year: String?, val runtimeMin: Int, val lastAired: String?, val nextAir: String?,
        val videos: List<Episode>, val trailer: String? = null
    )

    data class Stream(val name: String, val title: String, val url: String)

    // shared pool and disk cache: see Http.kt. The server marks catalogues
    // max-age=3600, so a second visit to Movies is served locally.
    private val http: OkHttpClient
        get() = Http.withTimeouts(
            Config.HTTP_TIMEOUT_MS / 1000, Config.HTTP_TIMEOUT_MS / 1000)

    private fun get(path: String): String = get(path, Http.CACHEABLE)

    /** a search, which must not be answered from a stale cached copy */
    private fun getFresh(path: String): String = get(path, Http.FRESH)

    private fun get(path: String, cache: okhttp3.CacheControl): String {
        val request = okhttp3.Request.Builder()
            .url(Config.BASE_URL + path)
            .cacheControl(cache)
            .build()
        val resp = http.newCall(request).execute()
        resp.use {
            if (!resp.isSuccessful) throw RuntimeException("HTTP ${resp.code} for $path")
            return resp.body?.string() ?: throw RuntimeException("empty body for $path")
        }
    }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }

    private fun JSONObject.strList(key: String): List<String> {
        val arr = optJSONArray(key) ?: return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotEmpty() }?.let { out.add(it) }
        return out
    }

    private fun parseSeries(m: JSONObject) = Series(
        m.getString("id"), m.getString("name"), m.str("poster"), m.str("description"),
        m.str("background"), m.str("logo"), m.strList("genres"), m.str("year"),
        m.str("lastAired"), m.str("nextAir"), m.optInt("episodeCount", 0), m.optInt("seasonCount", 0),
        m.str("trailer"), m.str("rating")
    )

    private fun parseSeriesList(body: String): List<Series> {
        val metas = JSONObject(body).getJSONArray("metas")
        val out = ArrayList<Series>(metas.length())
        for (i in 0 until metas.length()) out.add(parseSeries(metas.getJSONObject(i)))
        return out
    }

    fun catalog(): List<Series> = parseSeriesList(get("/catalog/series/osmanonline_catalog.json"))

    fun searchSeries(query: String): List<Series> =
        parseSeriesList(getFresh("/catalog/series/osmanonline_catalog/search=" + encode(query) + ".json"))

    private fun parseEpisode(v: JSONObject) = Episode(
        v.getString("id"), v.optString("title", ""), v.optInt("season", 1), v.optInt("episode", 1),
        v.str("thumbnail"), v.str("overview"), v.optInt("runtime", 0), v.str("released")
    )

    fun seriesMeta(seriesId: String): SeriesMeta {
        val meta = JSONObject(get("/meta/series/" + encode(seriesId) + ".json")).getJSONObject("meta")
        val videos = meta.optJSONArray("videos") ?: JSONArray()
        val eps = ArrayList<Episode>(videos.length())
        for (i in 0 until videos.length()) eps.add(parseEpisode(videos.getJSONObject(i)))
        return SeriesMeta(
            meta.optString("id", seriesId), meta.optString("name", ""), meta.str("poster"),
            meta.str("background"), meta.str("logo"), meta.str("description"), meta.strList("genres"),
            meta.str("year"), meta.optInt("runtime", 0), meta.str("lastAired"), meta.str("nextAir"), eps,
            meta.str("trailer")
        )
    }

    fun episodes(seriesId: String): List<Episode> = seriesMeta(seriesId).videos

    fun streams(videoId: String): List<Stream> {
        val arr = JSONObject(get("/stream/series/" + encode(videoId) + ".json")).getJSONArray("streams")
        val out = ArrayList<Stream>(arr.length())
        for (i in 0 until arr.length()) {
            val s = arr.getJSONObject(i)
            val url = s.optString("url")
            if (url.isNotEmpty()) out.add(Stream(s.optString("name"), s.optString("title"), url))
        }
        return out
    }

    // ---------- English Movies (Cinemeta + TPB via our addon) ----------

    data class EnMovie(
        val id: String, val name: String, val poster: String?, val year: String?,
        val background: String? = null, val description: String? = null,
        val rating: String? = null, val runtime: String? = null,
        val genres: List<String> = emptyList()
    )

    /**
     * fileIdx: for a season pack, which file inside it is the wanted episode
     * (Torrentio reports it; -1 when unknown, in which case the resolver
     * falls back to matching the episode tag in the filename).
     */
    data class Torrent(val name: String, val hash: String, val seeders: Int, val sizeBytes: Long,
                       val quality: String, val fileIdx: Int = -1)

    // ---------- English TV series ----------

    data class EnEpisode(
        val id: String, val season: Int, val episode: Int, val title: String,
        val overview: String?, val thumbnail: String?, val released: String?
    ) {
        val tag: String get() = "S%02dE%02d".format(season, episode)
        val isUnaired: Boolean get() = Ui.daysSince(released)?.let { it < 0 } ?: false
    }

    data class EnSeriesMeta(
        val id: String, val name: String, val poster: String?, val background: String?,
        val logo: String?, val description: String?, val genres: List<String>, val year: String?,
        val rating: String?, val trailer: String?, val episodes: List<EnEpisode>
    )

    fun enSeriesCatalog(catalog: String, skip: Int = 0, genre: String? = null): List<EnMovie> {
        val path = "/en/catalog/series/" + catalog +
            // genre AND skip, not either/or. This used to drop the skip whenever a
            // genre was set, so every "next page" of a genre row re-fetched page
            // one, the pager de-duplicated all of it as already seen, and decided
            // the row had ended at ~46 titles. The server has paged genres since
            // v1.13 - the app simply never asked for page two.
            (if (genre != null) "/genre/" + encode(genre) else "") +
            (if (skip > 0) "/$skip" else "")
        return parseMovies(get(path))
    }

    fun enSeriesSearch(query: String): List<EnMovie> = parseMovies(getFresh("/en/search/series/" + encode(query)))

    fun enSeriesMeta(imdbId: String): EnSeriesMeta {
        val m = JSONObject(get("/en/meta/series/" + encode(imdbId))).getJSONObject("meta")
        val arr = m.optJSONArray("videos") ?: JSONArray()
        val eps = ArrayList<EnEpisode>(arr.length())
        for (i in 0 until arr.length()) {
            val v = arr.getJSONObject(i)
            eps.add(EnEpisode(v.getString("id"), v.optInt("season", 1), v.optInt("episode", 1),
                v.optString("title", ""), v.str("overview"), v.str("thumbnail"), v.str("released")))
        }
        return EnSeriesMeta(m.optString("id", imdbId), m.optString("name", ""), m.str("poster"),
            m.str("background"), m.str("logo"), m.str("description"), m.strList("genres"),
            m.str("year"), m.str("imdbRating"), m.str("trailer"), eps)
    }

    /** Torrentio for one episode. Season packs come back with the episode's fileIdx. */
    fun torrentioEpisode(imdbId: String, season: Int, episode: Int): List<Torrent> {
        val out = ArrayList<Torrent>()
        try {
            val body = rawGet("https://torrentio.strem.fun/stream/series/" + encode("$imdbId:$season:$episode") + ".json")
            val streams = JSONObject(body).optJSONArray("streams") ?: return out
            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                val hash = st.optString("infoHash", "").lowercase()
                if (hash.length < 20) continue
                val title = st.optString("title", "")
                val name = title.substringBefore("\n").trim()
                if (name.isEmpty()) continue
                val seeds = Regex("👤\\s*(\\d+)").find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val sizeStr = Regex("💾\\s*([\\d.]+)\\s*(GB|MB)").find(title)
                val size = when (sizeStr?.groupValues?.get(2)) {
                    "GB" -> (sizeStr.groupValues[1].toDouble() * 1e9).toLong()
                    "MB" -> (sizeStr.groupValues[1].toDouble() * 1e6).toLong()
                    else -> 0L
                }
                out.add(Torrent(name, hash, seeds, size, "", st.optInt("fileIdx", -1)))
            }
        } catch (e: Exception) { /* torrentio unreachable */ }
        return out
    }

    /** episode subtitles (OpenSubtitles via the addon); id is tt:season:episode */
    fun subtitlesEpisode(id: String): List<Subtitle> {
        val arr = JSONObject(get("/en/subtitles/series/" + encode(id))).optJSONArray("subtitles")
            ?: return emptyList()
        val out = ArrayList<Subtitle>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Subtitle(o.optString("id"), o.optString("lang"), o.optString("label"), o.optString("url")))
        }
        return out
    }

    /** "Because you watched": the film's title plus recommendations */
    fun similar(imdbId: String): Pair<String?, List<Suggestion>> {
        val body = get("/en/similar/movie/" + encode(imdbId))
        return Pair(JSONObject(body).str("title"), parseSuggestions(body))
    }

    private fun parseMovies(body: String): List<EnMovie> {
        val metas = JSONObject(body).getJSONArray("metas")
        val out = ArrayList<EnMovie>(metas.length())
        for (i in 0 until metas.length()) {
            val m = metas.getJSONObject(i)
            out.add(EnMovie(
                m.getString("id"), m.getString("name"), m.str("poster"), m.str("year"),
                m.str("background"), m.str("description"), m.str("imdbRating"), m.str("runtime"),
                m.strList("genres").ifEmpty { m.strList("genre") }
            ))
        }
        return out
    }

    fun enCatalog(catalog: String, skip: Int = 0, genre: String? = null): List<EnMovie> {
        // get() prepends BASE_URL itself - pass only the path
        val path = "/en/catalog/movie/" + catalog +
            // genre AND skip, not either/or. This used to drop the skip whenever a
            // genre was set, so every "next page" of a genre row re-fetched page
            // one, the pager de-duplicated all of it as already seen, and decided
            // the row had ended at ~46 titles. The server has paged genres since
            // v1.13 - the app simply never asked for page two.
            (if (genre != null) "/genre/" + encode(genre) else "") +
            (if (skip > 0) "/$skip" else "")
        return parseMovies(get(path))
    }

    fun enSearch(query: String): List<EnMovie> = parseMovies(getFresh("/en/search/movie/" + encode(query)))

    /** "Just added": releases that became watchable in the last day or two */
    fun enLatestAdded(): List<EnMovie> = parseMovies(get("/en/catalog/movie/latest"))

    // ---------- Type-ahead search, actors, subtitles ----------

    /** A TMDB suggestion. It has no IMDb id yet - resolveSuggestion() gets one. */
    data class Suggestion(
        val tmdbId: Int, val name: String, val year: String?, val poster: String?,
        val background: String?, val description: String?, val rating: String?
    )

    data class Person(
        val personId: Int, val name: String, val role: String?, val photo: String?,
        val knownFor: List<String>
    )

    /** a billed actor, with the character and the id their films need */
    data class CastMember(
        val personId: Int, val name: String, val character: String?, val photo: String?
    )

    data class Subtitle(val id: String, val lang: String, val label: String, val url: String)

    private fun parseSuggestions(body: String): List<Suggestion> {
        val arr = JSONObject(body).optJSONArray("suggestions") ?: return emptyList()
        val out = ArrayList<Suggestion>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Suggestion(o.optInt("tmdbId"), o.optString("name"), o.str("year"),
                o.str("poster"), o.str("background"), o.str("description"), o.str("rating")))
        }
        return out
    }

    fun suggestMovies(query: String): List<Suggestion> =
        parseSuggestions(getFresh("/en/suggest/movie/" + encode(query)))

    /** a picked suggestion -> its IMDb id (and Cinemeta meta when it has one) */
    fun resolveSuggestion(tmdbId: Int): String? {
        val j = JSONObject(get("/en/tmdb/movie/$tmdbId"))
        return j.str("imdbId")
    }

    fun searchPeople(query: String): List<Person> {
        val arr = JSONObject(getFresh("/en/person/" + encode(query))).optJSONArray("people") ?: return emptyList()
        val out = ArrayList<Person>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Person(o.optInt("personId"), o.optString("name"), o.str("role"), o.str("photo"),
                o.strList("knownFor")))
        }
        return out
    }

    /** a curated themed list, by name only (the films come from list()) */
    data class ListInfo(val id: String, val title: String, val subtitle: String?)

    /** the whole curated catalogue; the app shuffles and picks from it */
    fun lists(): List<ListInfo> {
        val arr = JSONObject(get("/en/lists")).optJSONArray("lists") ?: return emptyList()
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            ListInfo(o.optString("id"), o.optString("title"), o.str("subtitle"))
        }
    }

    /**
     * One page of a themed list, shaped as EnMovie so it rides the same
     * rows as everything else.
     *
     * A curated list carries TMDB ids, not IMDb ids, so the id is marked
     * with a "tmdb:" prefix and resolved only when something is opened -
     * resolving a whole row up front would be forty round trips nobody
     * asked for.
     */
    fun listPage(id: String, page: Int): List<EnMovie> {
        val j = JSONObject(get("/en/list/" + encode(id) + "?page=" + page.coerceAtLeast(1)))
        val arr = j.optJSONArray("suggestions") ?: return emptyList()
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            EnMovie(
                id = TMDB_PREFIX + o.optInt("tmdbId"),
                name = o.optString("name"),
                poster = o.str("poster"),
                year = o.str("year"),
                background = o.str("background"),
                description = o.str("description"),
                rating = o.str("rating")
            )
        }
    }

    const val TMDB_PREFIX = "tmdb:"

    fun personMovies(personId: Int): List<Suggestion> =
        parseSuggestions(get("/en/person/$personId/movies"))

    /**
     * @param type "movie", "series" (both IMDb-keyed), or "turkish" for the
     *             slug-keyed catalogue, which has no IMDb id to look up
     */
    fun cast(id: String, type: String): List<CastMember> {
        val path = if (type == "turkish") "/cast/series/" + encode(id)
                   else "/en/cast/$type/$id"
        val arr = JSONObject(get(path)).optJSONArray("cast") ?: return emptyList()
        val out = ArrayList<CastMember>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(CastMember(o.optInt("personId"), o.optString("name"),
                o.str("character"), o.str("photo")))
        }
        return out
    }

    // ---------- The Reel: curated discovery lists ----------

    data class MovieList(val id: String, val title: String, val subtitle: String?,
                         val films: List<Suggestion> = emptyList())

    /** names only - what the reel spins through */
    fun listCatalogue(): List<MovieList> {
        val arr = JSONObject(get("/en/lists")).optJSONArray("lists") ?: return emptyList()
        val out = ArrayList<MovieList>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(MovieList(o.optString("id"), o.optString("title"), o.str("subtitle")))
        }
        return out
    }

    // ---------- Collections (franchises, from the server) ----------

    fun collectionCatalogue(): List<MovieList> {
        val arr = JSONObject(get("/en/collections")).optJSONArray("collections") ?: return emptyList()
        val out = ArrayList<MovieList>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(MovieList(o.optString("id"), o.optString("title"), null))
        }
        return out
    }

    fun collection(id: String): MovieList {
        val body = get("/en/collection/" + encode(id))
        val j = JSONObject(body)
        return MovieList(j.optString("id", id), j.optString("title"), null, parseSuggestions(body))
    }

    /** the TMDB collection a film belongs to, if any */
    fun collectionOf(imdbId: String): Pair<String, String>? {
        val j = JSONObject(get("/en/collection-of/movie/" + encode(imdbId)))
        val id = j.optInt("collectionId", 0)
        val title = j.str("title")
        return if (id > 0 && title != null) Pair(id.toString(), title) else null
    }

    fun tmdbCollection(collectionId: String): MovieList {
        val body = get("/en/tmdb-collection/" + encode(collectionId))
        val j = JSONObject(body)
        return MovieList(j.optString("id", collectionId), j.optString("title"), null, parseSuggestions(body))
    }

    fun movieList(id: String): MovieList {
        val body = get("/en/list/" + encode(id))
        val j = JSONObject(body)
        return MovieList(j.optString("id", id), j.optString("title"), j.str("subtitle"),
            parseSuggestions(body))
    }

    data class Review(val author: String, val rating: Int, val createdAt: String?, val content: String)

    /**
     * Reviews. IMDb publishes no review API and scraping it breaks their
     * terms, so these come from TMDB's user reviews. The IMDb rating itself
     * still comes from the Cinemeta meta.
     */
    fun reviews(imdbId: String): List<Review> {
        val arr = JSONObject(get("/en/reviews/movie/" + encode(imdbId))).optJSONArray("reviews")
            ?: return emptyList()
        val out = ArrayList<Review>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Review(o.optString("author", "anonymous"), o.optInt("rating", 0),
                o.str("createdAt"), o.optString("content", "")))
        }
        return out
    }

    /** trailer fallback when the Cinemeta meta carries no trailerStreams */
    fun trailerId(imdbId: String): String? =
        JSONObject(get("/en/trailer/movie/" + encode(imdbId))).str("ytId")

    /** external subtitles for a movie (OpenSubtitles via the addon) */
    fun subtitles(imdbId: String): List<Subtitle> {
        val arr = JSONObject(get("/en/subtitles/movie/" + encode(imdbId))).optJSONArray("subtitles")
            ?: return emptyList()
        val out = ArrayList<Subtitle>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            out.add(Subtitle(o.optString("id"), o.optString("lang"),
                o.optString("label"), o.optString("url")))
        }
        return out
    }

    fun enMeta(imdbId: String): JSONObject {
        return JSONObject(get("/en/meta/movie/" + encode(imdbId))).getJSONObject("meta")
    }

    fun enTorrents(imdbId: String): List<Torrent> {
        val arr = JSONObject(get("/en/torrents/movie/" + encode(imdbId))).getJSONArray("torrents")
        val out = ArrayList<Torrent>(arr.length())
        for (i in 0 until arr.length()) {
            val t = arr.getJSONObject(i)
            out.add(Torrent(t.getString("name"), t.getString("hash"),
                t.optInt("seeders", 0), t.optLong("sizeBytes", 0), t.optString("quality", "")))
        }
        return out
    }

    /**
     * Torrentio as a provider (the AIOStreams approach): its public stream
     * endpoint aggregates dozens of indexers. We harvest infoHashes +
     * release names + seeds/size, then run our own TorBox cache check on
     * them. Title format: "ReleaseName\n👤 seeds 💾 size ⚙️ indexer".
     */
    fun torrentioMovie(imdbId: String): List<Torrent> {
        val out = ArrayList<Torrent>()
        try {
            val body = rawGet("https://torrentio.strem.fun/stream/movie/" + encode(imdbId) + ".json")
            val streams = JSONObject(body).optJSONArray("streams") ?: return out
            for (i in 0 until streams.length()) {
                val st = streams.optJSONObject(i) ?: continue
                val hash = st.optString("infoHash", "").lowercase()
                if (hash.length < 20) continue
                val title = st.optString("title", "")
                val name = title.substringBefore("\n").trim()
                if (name.isEmpty()) continue
                val seeds = Regex("👤\\s*(\\d+)").find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val sizeStr = Regex("💾\\s*([\\d.]+)\\s*(GB|MB)").find(title)
                val size = when (sizeStr?.groupValues?.get(2)) {
                    "GB" -> (sizeStr.groupValues[1].toDouble() * 1e9).toLong()
                    "MB" -> (sizeStr.groupValues[1].toDouble() * 1e6).toLong()
                    else -> 0L
                }
                out.add(Torrent(name, hash, seeds, size, ""))
            }
        } catch (e: Exception) { /* torrentio unreachable */ }
        return out
    }

    /**
     * Direct YTS lookup by IMDb id from the DEVICE - exact movie match with
     * every quality tier (720p/1080p/2160p). Used in the fallback path when
     * the addon's server IP is blocked by indexes.
     */
    // yts.lt now redirects to yts.gg with an "API base is moving" notice
    // pointing at movies-api.accel.li; try the new base first, old one after.
    private val YTS_BASES = listOf("https://movies-api.accel.li/api/v2", "https://yts.lt/api/v2")

    fun ytsByImdb(imdbId: String): List<Torrent> {
        for (base in YTS_BASES) {
            val list = ytsFrom(base, imdbId)
            if (list.isNotEmpty()) return list
        }
        return emptyList()
    }

    private fun ytsFrom(base: String, imdbId: String): List<Torrent> {
        val out = ArrayList<Torrent>()
        try {
            val body = rawGet("$base/list_movies.json?query_term=" + encode(imdbId))
            val movie = JSONObject(body).getJSONObject("data")
                .optJSONArray("movies")?.optJSONObject(0) ?: return out
            val title = movie.optString("title", "")
            val torrents = movie.optJSONArray("torrents") ?: return out
            for (i in 0 until torrents.length()) {
                val t = torrents.getJSONObject(i)
                val hash = t.optString("hash", "").lowercase()
                val size = t.optLong("size_bytes", 0)
                if (hash.length < 20 || size < 300000000L || size > 70000000000L) continue
                val quality = t.optString("quality", "")
                val type = if (t.optString("type") == "web") "WEB" else t.optString("type", "BluRay")
                out.add(Torrent("$title $quality $type YTS", hash,
                    t.optInt("seeds", 0), size, "$quality ${type.replaceFirstChar { it.uppercase() }}"))
            }
        } catch (e: Exception) { /* yts unreachable */ }
        return out
    }

    /**
     * Direct TPB (apibay) search from the DEVICE - fallback for when the
     * addon's server IP gets nothing back (some indexers block datacenter
     * IPs). Residential connections (the TV itself) are usually fine.
     */
    fun apibaySearch(title: String, year: String): List<Torrent> {
        val clean = title.replace(Regex("[^\\w\\s]"), " ").replace(Regex("\\s+"), " ").trim()
        val urls = listOf(
            "https://apibay.org/q.php?q=" + encode("$clean $year") + "&cat=207",
            "https://apibay.org/q.php?q=" + encode(clean) + "&cat=202"
        )
        val out = ArrayList<Torrent>()
        for (u in urls) {
            try {
                val body = rawGet(u)
                val arr = org.json.JSONArray(body)
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val name = r.optString("name")
                    if (name == "No results returned") continue
                    val hash = r.optString("info_hash")
                    val seeders = r.optInt("seeders", 0)
                    val size = r.optLong("size", 0)
                    if (hash.length < 20 || seeders < 3 || size < 400000000L || size > 70000000000L) continue
                    val lname = name.lowercase()
                    if (Regex("\\b(cam|ts|screener|hdcam|hc)\\b").containsMatchIn(lname)) continue
                    if (year.isNotEmpty() && !lname.contains(year)) {
                        val years = Regex("(19|20)\\d{2}").findAll(lname).map { it.value }.toList()
                        if (years.isNotEmpty() && !years.contains(year)) continue
                    }
                    val res = Regex("(2160|1080|720|480)p").find(lname)?.value ?: "SD"
                    val kind = when {
                        lname.contains("remux") -> "Remux"
                        lname.contains("blu") -> "BluRay"
                        lname.contains("web") -> "WEB-DL"
                        else -> "WEB"
                    }
                    out.add(Torrent(name, hash, seeders, size, "$res $kind"))
                }
            } catch (e: Exception) { /* indexer unreachable */ }
        }
        // dedupe by hash, best (seeders + sane size) first
        return out.distinctBy { it.hash }.sortedByDescending {
            minOf(it.seeders, 200) + (if (it.sizeBytes >= 1500000000L && it.sizeBytes <= 9000000000L) 150 else 0) +
                (if (it.quality.startsWith("1080p")) 120 else if (it.quality.startsWith("720p")) 60 else 0) +
                (if (it.sizeBytes > 1500000000L && it.sizeBytes < 9000000000L) 150 else 0)
        }.take(12)
    }

    // ---------- phone pairing ----------
    // Returns "code" on success (throws on failure)
    fun pairStart(): String {
        val req = okhttp3.Request.Builder()
            .url(Config.BASE_URL + "/pair/start")
            .method("POST", okhttp3.RequestBody.create(null, ByteArray(0)))
            .build()
        http.newCall(req).execute().use { resp ->
            val body = resp.body?.string() ?: "{}"
            return JSONObject(body).getString("code")
        }
    }

    /** status: waiting | ready (with key) | expired */
    fun pairCheck(code: String): Pair<String, String?> {
        val body = rawGet(Config.BASE_URL + "/pair/" + encode(code) + "/check")
        val j = JSONObject(body)
        return Pair(j.optString("status"), if (j.has("key")) j.optString("key") else null)
    }

    /**
     * A third-party source indexer, fetched straight from the TV.
     *
     * Deliberately far less patient than our own server. Some of these
     * hosts are blocked or throttled by domestic ISPs, and a blocked host
     * does not refuse the connection — it hangs. At the twenty-second
     * timeout the rest of the app waited on it; at seven it is barely felt,
     * and MuxEngine's deadline catches whatever is left.
     */
    private val providerHttp by lazy { Http.withTimeouts(5, 7, 7) }

    private fun rawGet(url: String): String {
        providerHttp.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
            return resp.body?.string() ?: "[]"
        }
    }

    private fun encode(s: String): String {
        return java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
