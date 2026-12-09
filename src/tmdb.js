/**
 * TMDB enrichment for the Turkish catalog: backdrops, logos, genres, air
 * dates and per-episode stills / overviews / runtimes.
 *
 * The Turkish sites number episodes ABSOLUTELY (Kurulus Osman E170), while
 * TMDB numbers them per season. TMDB's season episode counts for these shows
 * match the sites' season boundaries (verified: Kurulus Osman 27/37/34/32/34
 * = the offsets in kayifamily.js), so absolute N maps to the N-th episode in
 * TMDB season order.
 *
 * Everything is cached in memory and mirrored to data/tmdb-cache.json so a
 * restart does not refetch 24 shows. Any failure degrades to "no enrichment";
 * the catalog and meta responses never depend on TMDB being up.
 *
 * Key: TMDB_API_KEY env (falls back to the project's long-standing key).
 */

const axios = require("axios");
const fs = require("fs");
const path = require("path");

const KEY = process.env.TMDB_API_KEY || "5cc53e03562e40db9fe6d58e70486bcf";
const API = "https://api.themoviedb.org/3";
const IMG = "https://image.tmdb.org/t/p/";

const CACHE_FILE = path.join(__dirname, "../data/tmdb-cache.json");
const SHOW_TTL = 12 * 60 * 60 * 1000;      // show details (last_air_date moves weekly)
const SEASON_TTL = 12 * 60 * 60 * 1000;    // latest season gains episodes
const OLD_SEASON_TTL = 14 * 24 * 60 * 60 * 1000;
const SEARCH_TTL = 30 * 24 * 60 * 60 * 1000;

// Site slug -> TMDB tv id. Search handles most shows; these pin the ones
// where the first search hit is wrong or the title transliteration differs.
const TMDB_IDS = {
    "kurulus-osman": 95603,
    "kurulus-orhan": 302658,
    "dirilis-ertugrul": 66017,
    "mehmed-fetihler-sultani": 246621,
    "kudus-fatihi-selahaddin-eyyubi": 232132,
    "mevlana-rumi": 225970,
    "alparslan-buyuk-selcuklu": 138171,
    "uyanis-buyuk-selcuklu": 110655,
    "payitaht-abdulhamid": 70788,
    "destan": 136506,
    "barbaroslar": 132752,
    "barbaros-hayreddin-sultanin-fermani": 216396,
    "bozkir-arslani-celaleddin": 118918,
    "al-sancak": 218477,
    "haci-bayram-i-veli": 157438,
    "aziz-mahmud-hudayi-askin-yolculugu": 248842,
    "gilani-the-ascetic": 226032,
    "imam-gazali": 314697,
    "isimsizler": 76528,
    "young-ibn-sina": 225964,
    "mahsusa": 226084,
    "mavera-hace-ahmed-yesevi": 123187,
    "mehmetcik-kutul-amare": 76661,
    "vefa-sultan": 285594
};

// Bump when the cached SHAPE changes, so a deploy does not keep serving
// records that predate a new field. (v2 added `trailer` to shows; without
// this the VPS kept 24 trailer-less shows for the whole 12h TTL.)
const CACHE_SCHEMA = 3;

let cache = { schema: CACHE_SCHEMA, search: {}, shows: {}, seasons: {} };
let saveTimer = null;

function loadCache() {
    try {
        if (fs.existsSync(CACHE_FILE)) {
            const parsed = JSON.parse(fs.readFileSync(CACHE_FILE, "utf-8"));
            if (parsed.schema !== CACHE_SCHEMA) {
                console.log(`[TMDB] cache schema ${parsed.schema || 1} -> ${CACHE_SCHEMA}, refetching`);
                return;
            }
            cache = { schema: CACHE_SCHEMA, search: {}, shows: {}, seasons: {}, ...parsed };
        }
    } catch (e) {
        console.warn("[TMDB] cache load failed:", e.message);
    }
}

function scheduleSave() {
    if (saveTimer) return;
    saveTimer = setTimeout(() => {
        saveTimer = null;
        try {
            fs.mkdirSync(path.dirname(CACHE_FILE), { recursive: true });
            fs.writeFileSync(CACHE_FILE, JSON.stringify(cache));
        } catch (e) {
            // read-only filesystem: memory cache still works
        }
    }, 2000).unref();
}

loadCache();

function fresh(entry, ttl) {
    return entry && (Date.now() - entry.ts) < ttl;
}

async function get(pathname, params = {}) {
    const { data } = await axios.get(`${API}${pathname}`, {
        params: { api_key: KEY, ...params },
        timeout: 12000
    });
    return data;
}

function img(p, size) {
    return p ? `${IMG}${size}${p}` : null;
}

/**
 * Best YouTube trailer from a TMDB videos list: an official trailer first,
 * then any trailer, then a teaser. Returns the bare video id, which the TV
 * hands to the YouTube app.
 */
function pickTrailer(videos) {
    const yt = videos.filter(v => v.site === "YouTube" && v.key);
    const score = (v) => {
        let s = 0;
        if (v.type === "Trailer") s += 10;
        else if (v.type === "Teaser") s += 5;
        if (v.official) s += 3;
        if ((v.iso_639_1 || "en") === "en") s += 2;
        return s;
    };
    const best = yt.sort((a, b) => score(b) - score(a))[0];
    return best ? best.key : null;
}

function norm(s) {
    return (s || "").toLowerCase().normalize("NFD").replace(/[̀-ͯ]/g, "").replace(/[^a-z0-9]/g, "");
}

/**
 * Resolve a series to a TMDB id: pinned map first, then a cached search over
 * the candidate names (curated title, site title, slug words), preferring
 * Turkish productions.
 */
async function resolveId(slug, names) {
    if (TMDB_IDS[slug]) return TMDB_IDS[slug];
    const key = slug;
    if (fresh(cache.search[key], SEARCH_TTL)) return cache.search[key].id;

    const candidates = [...new Set((names || []).filter(Boolean))];
    for (const q of candidates) {
        try {
            const data = await get("/search/tv", { query: q, include_adult: false });
            const results = (data.results || []);
            if (!results.length) continue;
            const turkish = results.filter(r => (r.origin_country || []).includes("TR"));
            const wanted = norm(q);
            const exact = (turkish.length ? turkish : results).find(r =>
                norm(r.name) === wanted || norm(r.original_name) === wanted);
            const pick = exact || turkish[0] || results[0];
            cache.search[key] = { id: pick.id, ts: Date.now() };
            scheduleSave();
            return pick.id;
        } catch (e) {
            // try the next candidate name
        }
    }
    cache.search[key] = { id: null, ts: Date.now() };
    scheduleSave();
    return null;
}

async function show(id) {
    if (!id) return null;
    const hit = cache.shows[id];
    if (fresh(hit, SHOW_TTL)) return hit.data;
    try {
        const d = await get(`/tv/${id}`, {
            append_to_response: "images,videos",
            include_image_language: "en,null"
        });
        const logos = (d.images && d.images.logos) || [];
        const logo = logos.find(l => l.iso_639_1 === "en") || logos[0];
        const seasons = (d.seasons || [])
            .filter(s => s.season_number > 0 && s.episode_count > 0)
            .sort((a, b) => a.season_number - b.season_number)
            .map(s => ({ n: s.season_number, count: s.episode_count }));
        const data = {
            id: d.id,
            name: d.name,
            overview: d.overview || null,
            backdrop: img(d.backdrop_path, "w1280"),
            poster: img(d.poster_path, "w500"),
            logo: logo ? img(logo.file_path, "w500") : null,
            genres: (d.genres || []).map(g => g.name).filter(g => g !== "War & Politics").concat(
                (d.genres || []).some(g => g.name === "War & Politics") ? ["History"] : []),
            firstAir: d.first_air_date || null,
            lastAir: d.last_air_date || null,
            nextAir: d.next_episode_to_air ? d.next_episode_to_air.air_date : null,
            runtime: Array.isArray(d.episode_run_time) && d.episode_run_time.length ? d.episode_run_time[0] : null,
            status: d.status || null,
            // the score, so a poster can show it without opening the page
            rating: d.vote_average ? d.vote_average.toFixed(1) : null,
            trailer: pickTrailer((d.videos && d.videos.results) || []),
            seasons,
            episodeCount: seasons.reduce((a, s) => a + s.count, 0)
        };
        cache.shows[id] = { data, ts: Date.now() };
        scheduleSave();
        return data;
    } catch (e) {
        console.warn(`[TMDB] show ${id} failed: ${e.message}`);
        return hit ? hit.data : null;
    }
}

async function season(id, n, isLatest) {
    const key = `${id}:${n}`;
    const hit = cache.seasons[key];
    if (fresh(hit, isLatest ? SEASON_TTL : OLD_SEASON_TTL)) return hit.data;
    try {
        const d = await get(`/tv/${id}/season/${n}`);
        const data = (d.episodes || []).map(e => ({
            episode: e.episode_number,
            name: e.name || null,
            overview: e.overview || null,
            still: img(e.still_path, "w500"),
            runtime: e.runtime || null,
            aired: e.air_date || null
        }));
        cache.seasons[key] = { data, ts: Date.now() };
        scheduleSave();
        return data;
    } catch (e) {
        console.warn(`[TMDB] season ${key} failed: ${e.message}`);
        return hit ? hit.data : [];
    }
}

/** absolute episode number -> { season, episode } by cumulative TMDB counts */
function absToSeasonEp(showData, abs) {
    let cursor = 0;
    for (const s of showData.seasons) {
        if (abs <= cursor + s.count) return { season: s.n, episode: abs - cursor };
        cursor += s.count;
    }
    return null;
}

/**
 * Per-episode details for a list of absolute episode numbers. Fetches only
 * the seasons actually touched; returns a Map abs -> episode info.
 */
async function episodes(showData, absList) {
    const out = new Map();
    if (!showData || !showData.seasons.length) return out;
    const lastSeason = showData.seasons[showData.seasons.length - 1].n;
    const needed = new Map(); // season -> [{abs, episode}]
    for (const abs of absList) {
        const se = absToSeasonEp(showData, abs);
        if (!se) continue;
        if (!needed.has(se.season)) needed.set(se.season, []);
        needed.get(se.season).push({ abs, episode: se.episode });
    }
    await Promise.all([...needed.entries()].map(async ([n, items]) => {
        const eps = await season(showData.id, n, n === lastSeason);
        for (const it of items) {
            const e = eps.find(x => x.episode === it.episode);
            if (e) out.set(it.abs, { ...e, season: n });
        }
    }));
    return out;
}

/**
 * Enrich catalog entries in place (bounded concurrency). Never throws.
 * Each entry: { slug, name, tmdbNames?: [] } gains tmdb fields when found.
 */
async function enrichAll(seriesList, concurrency = 4) {
    const queue = [...seriesList];
    const worker = async () => {
        while (queue.length) {
            const s = queue.shift();
            try {
                const id = await resolveId(s.slug, [...(s.tmdbNames || []), s.name]);
                const d = await show(id);
                if (!d) continue;
                s.tmdbId = d.id;
                s.background = d.backdrop;
                s.logo = d.logo;
                s.genres = d.genres;
                s.year = d.firstAir ? d.firstAir.slice(0, 4) : null;
                s.lastAired = d.lastAir;
                s.nextAir = d.nextAir;
                s.runtime = d.runtime;
                s.status = d.status;
                s.rating = d.rating;
                s.trailer = d.trailer;
                s.seasonCount = d.seasons.length;
                s.episodeCount = d.episodeCount;
                if (!s.poster) s.poster = d.poster;
                if (!s.description || s.description.startsWith("Watch ")) s.description = d.overview || s.description;
            } catch (e) {
                // leave the entry un-enriched
            }
        }
    };
    await Promise.all(Array.from({ length: concurrency }, worker));
    return seriesList;
}

// ---------------------------------------------------------------------------
// Movie search, actor search (English side).
//
// TMDB search is far better than Cinemeta's: ~0.6s, popularity-ranked, so
// "spider" puts the Spider-Man films first. It has one gap - results carry
// no IMDb id, and the torrent indexers need one - so suggestions are served
// from TMDB and the IMDb id is resolved only when something is picked.
// ---------------------------------------------------------------------------

const SUGGEST_TTL = 6 * 60 * 60 * 1000;
const PERSON_TTL = 24 * 60 * 60 * 1000;
const EXT_TTL = 30 * 24 * 60 * 60 * 1000;
const suggestCache = new Map();
const personCache = new Map();

function memo(map, key, ttl, build) {
    const hit = map.get(key);
    if (hit && Date.now() - hit.ts < ttl) return Promise.resolve(hit.value);
    return build().then(value => {
        if (map.size > 400) map.delete(map.keys().next().value);
        map.set(key, { value, ts: Date.now() });
        return value;
    });
}

function movieSuggestion(m) {
    return {
        tmdbId: m.id,
        name: m.title || m.original_title,
        year: (m.release_date || "").slice(0, 4) || null,
        poster: img(m.poster_path, "w342"),
        background: img(m.backdrop_path, "w780"),
        description: m.overview || null,
        rating: m.vote_average ? m.vote_average.toFixed(1) : null,
        popularity: m.popularity || 0
    };
}

/** type-ahead movie suggestions, popularity-ranked, no IMDb id yet */
/**
 * Spellings to try when a search finds nothing.
 *
 * TMDB matches words, not sounds, so one space in the wrong place is the
 * difference between the right film and an empty screen: "knockaround
 * guys" finds it, "knock around guys" finds nothing at all. On a remote
 * control, typed one letter at a time from a grid, that is not an unusual
 * mistake - it is the normal one.
 *
 * So after an exact miss, try joining each adjacent pair of words, then
 * joining everything. That covers a compound title split in the wrong
 * place, which is the mistake people actually make, without inventing
 * matches for a query that genuinely has no answer.
 */
function spellings(q) {
    const words = q.split(/\s+/).filter(Boolean);
    if (words.length < 2) return [];
    const out = [];
    for (let i = 0; i < words.length - 1; i++) {
        out.push([...words.slice(0, i), words[i] + words[i + 1], ...words.slice(i + 2)].join(" "));
    }
    if (words.length > 2) out.push(words.join(""));
    return [...new Set(out)].filter(v => v !== q);
}

function suggestMovies(query) {
    const q = query.trim().toLowerCase();
    if (q.length < 2) return Promise.resolve([]);
    return memo(suggestCache, q, SUGGEST_TTL, async () => {
        const shape = d => (d.results || [])
            .filter(m => m.poster_path)
            .sort((a, b) => (b.popularity || 0) - (a.popularity || 0))
            .slice(0, 20)
            .map(movieSuggestion);

        const first = shape(await get("/search/movie", { query: q, include_adult: false }));
        if (first.length) return first;

        // only now, and only a few: this costs nothing on a query that hits
        for (const alt of spellings(q)) {
            const hit = shape(await get("/search/movie", { query: alt, include_adult: false }));
            if (hit.length) return hit;
        }
        return [];
    });
}

/**
 * Run a /discover/movie recipe (see lists.js). Returns the same suggestion
 * shape as search, so the app reuses one code path: a picked title is
 * resolved to an IMDb id only when it is opened.
 */
/**
 * A themed row, deep enough to run along.
 *
 * TMDB hands back twenty results a page, and this used to ask for one -
 * so every curated row stopped dead at twenty titles however much the
 * theme actually had behind it, and a niche one came out thinner still.
 * That is why a themed row felt like a stub next to the Cinemeta rows,
 * which have always paged.
 *
 * @param page 1-based, as TMDB counts. The app walks it as the viewer
 *             runs along the row, so a row ends when TMDB runs out
 *             rather than at an arbitrary twenty.
 */
function discover(params, cacheKey, page = 1) {
    const p = Math.max(1, Math.min(500, parseInt(page) || 1));   // TMDB's own ceiling
    return memo(suggestCache, `d:${cacheKey}:${p}`, SUGGEST_TTL, async () => {
        const data = await get("/discover/movie", { include_adult: false, page: p, ...params });
        return {
            suggestions: (data.results || []).filter(m => m.poster_path).map(movieSuggestion),
            page: data.page || p,
            pages: Math.min(data.total_pages || 1, 500),
            total: data.total_results || 0
        };
    });
}

/** tmdb movie id -> imdb id (cached hard; it never changes) */
function imdbIdOf(tmdbId) {
    return memo(suggestCache, `ext:${tmdbId}`, EXT_TTL, async () => {
        const d = await get(`/movie/${tmdbId}/external_ids`);
        return d && d.imdb_id ? d.imdb_id : null;
    });
}

/** actor / director search: who they are and what they are known for */
function searchPeople(query) {
    const q = query.trim().toLowerCase();
    if (q.length < 2) return Promise.resolve([]);
    return memo(personCache, `p:${q}`, PERSON_TTL, async () => {
        const data = await get("/search/person", { query: q, include_adult: false });
        return (data.results || [])
            .filter(p => p.profile_path)
            .slice(0, 10)
            .map(p => ({
                personId: p.id,
                name: p.name,
                role: p.known_for_department || null,
                photo: img(p.profile_path, "w342"),
                knownFor: (p.known_for || []).map(k => k.title || k.name).filter(Boolean).slice(0, 3)
            }));
    });
}

/**
 * The billed cast for a title: photo, character, and the TMDB person id.
 *
 * Cinemeta's meta already carries a `cast` array, which is why the app
 * showed one - but it is four bare names with no photos and no ids, so
 * the only thing that could be done with it was print it as a line of
 * grey text that nobody noticed. TMDB's credits give the character each
 * actor played, a portrait, and the id that the "films with this actor"
 * screen needs to already exist.
 */
function castForImdb(imdbId, type = "movie") {
    return memo(personCache, `cast:${type}:${imdbId}`, PERSON_TTL, async () => {
        const found = await get(`/find/${imdbId}`, { external_source: "imdb_id" });
        const hit = type === "series"
            ? (found.tv_results || [])[0]
            : (found.movie_results || [])[0];
        if (!hit) return [];
        return castFromTmdb(hit.id, type);
    });
}

/**
 * The same thing for a title we already hold a TMDB id for. The Turkish
 * series are keyed by slug and mapped straight to TMDB ids in TMDB_IDS,
 * so they never have an IMDb id to look up - and they are most of what
 * this app is actually for.
 */
function castForSlug(slug, names) {
    return memo(personCache, `castslug:${slug}`, PERSON_TTL, async () => {
        const tmdbId = await resolveId(slug, names);
        if (!tmdbId) return [];
        return castFromTmdb(tmdbId, "series");
    });
}

async function castFromTmdb(tmdbId, type) {
    const d = await get(`/${type === "series" ? "tv" : "movie"}/${tmdbId}/credits`);
    return (d.cast || [])
        .filter(p => p.profile_path)
        .slice(0, 20)
        .map(p => ({
            personId: p.id,
            name: p.name,
            character: p.character || null,
            photo: img(p.profile_path, "w342")
        }));
}

/** an actor's films, best known first */
function personMovies(personId) {
    return memo(personCache, `pm:${personId}`, PERSON_TTL, async () => {
        const d = await get(`/person/${personId}/movie_credits`);
        const seen = new Set();
        return (d.cast || [])
            .filter(m => m.poster_path && !seen.has(m.id) && seen.add(m.id))
            .sort((a, b) => (b.popularity || 0) - (a.popularity || 0))
            .slice(0, 40)
            .map(movieSuggestion);
    });
}

/**
 * Reviews for a movie. IMDb has no public API and scraping it is against
 * their terms, so these are TMDB's user reviews - the practical substitute,
 * and well populated for anything popular (53 for Into the Spider-Verse).
 * The IMDb rating itself still comes from Cinemeta's meta.
 */
function reviewsForImdb(imdbId) {
    return memo(personCache, `rv:${imdbId}`, PERSON_TTL, async () => {
        const found = await get(`/find/${imdbId}`, { external_source: "imdb_id" });
        const movie = (found.movie_results || [])[0];
        if (!movie) return [];
        const d = await get(`/movie/${movie.id}/reviews`);
        return (d.results || []).slice(0, 20).map(r => ({
            author: r.author || "anonymous",
            rating: (r.author_details && r.author_details.rating) || null,
            createdAt: (r.created_at || "").slice(0, 10) || null,
            content: String(r.content || "").replace(/\r/g, "").trim()
        })).filter(r => r.content.length > 40);
    });
}

/**
 * A TMDB franchise collection, in release order. Unlike /discover these
 * come back as a complete ordered set, which is what a franchise means.
 */
function collectionFilms(collectionId) {
    return memo(suggestCache, `col:${collectionId}`, PERSON_TTL, async () => {
        const d = await get(`/collection/${collectionId}`);
        const parts = (d.parts || [])
            .filter(m => m.poster_path)
            .sort((a, b) => String(a.release_date || "9999").localeCompare(String(b.release_date || "9999")));
        return { title: d.name || null, suggestions: parts.map(movieSuggestion) };
    });
}

/** the franchise a given film belongs to, if any (shown on the movie page) */
function collectionOfImdb(imdbId) {
    return memo(suggestCache, `colof:${imdbId}`, PERSON_TTL, async () => {
        const found = await get(`/find/${imdbId}`, { external_source: "imdb_id" });
        const movie = (found.movie_results || [])[0];
        if (!movie) return null;
        const d = await get(`/movie/${movie.id}`);
        const c = d.belongs_to_collection;
        return c ? { collectionId: c.id, title: c.name } : null;
    });
}

/** "Because you watched": TMDB's recommendations for a film, by IMDb id */
function recommendationsForImdb(imdbId) {
    return memo(suggestCache, `rec:${imdbId}`, SUGGEST_TTL, async () => {
        const found = await get(`/find/${imdbId}`, { external_source: "imdb_id" });
        const movie = (found.movie_results || [])[0];
        if (!movie) return { title: null, suggestions: [] };
        const d = await get(`/movie/${movie.id}/recommendations`);
        return {
            title: movie.title || movie.original_title,
            suggestions: (d.results || []).filter(m => m.poster_path).slice(0, 30).map(movieSuggestion)
        };
    });
}

/** trailer id for a movie, when Cinemeta has none */
function trailerForImdb(imdbId) {
    return memo(personCache, `tr:${imdbId}`, PERSON_TTL, async () => {
        const found = await get(`/find/${imdbId}`, { external_source: "imdb_id" });
        const movie = (found.movie_results || [])[0];
        if (!movie) return null;
        const d = await get(`/movie/${movie.id}/videos`);
        return pickTrailer(d.results || []);
    });
}

module.exports = {
    resolveId, show, episodes, enrichAll, absToSeasonEp, TMDB_IDS,
    suggestMovies, imdbIdOf, searchPeople, personMovies, castForImdb, castForSlug,
    reviewsForImdb, trailerForImdb, pickTrailer, discover, recommendationsForImdb,
    collectionFilms, collectionOfImdb
};
