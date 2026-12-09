/**
 * The shared shelf.
 *
 * Everything else in this app is private: your list, your history, your
 * profile. This is the one communal surface - anybody puts a film or a
 * series on it, everybody sees it, and it says who put it there.
 *
 * It is deliberately NOT the household inbox. That needs two TVs paired
 * by a code and addresses one person; this is a single shelf the whole
 * family shares, with no setup at all.
 *
 * The verdicts are the point. Sharing something into silence is worse
 * than not sharing it, so anyone can answer with one word and the person
 * who shared it sees what everybody thought.
 */

const fs = require("fs");
const path = require("path");

const STORE = path.join(__dirname, "../data/shared.json");

const MAX_ITEMS = 80;          // the shelf is a shelf, not an archive
const MAX_VERDICT_NOTE = 120;

/**
 * The only verdicts there are. A fixed set beats free text: it is one
 * press on a remote, it tallies, and nobody has to type on a television.
 * `id` is what the app sends; `label` is what everyone reads.
 */
const VERDICTS = [
    // colour is the stamp's ink. Two of these start with "KAK", so at a
    // glance from the sofa it is colour, not the word, that tells them apart
    { id: "kaktops", label: "Kak Tops", emoji: "🔥", colour: "#f2c14e", hint: "the best",         rank: 2 },
    { id: "lekker",  label: "Lekker",   emoji: "👌", colour: "#6fd27a", hint: "good, enjoyed it", rank: 1 },
    { id: "mid",     label: "Mid",      emoji: "😐", colour: "#cfc8b8", hint: "it was fine",      rank: 0 },
    { id: "kak",     label: "Kak",      emoji: "💩", colour: "#e2553a", hint: "don't bother",     rank: -1 }
];

/**
 * One-press comments for sharing. Typing on a television is the thing
 * nobody does, so a comment is picked rather than written.
 */
const NOTES = [
    "Trust me on this one",
    "Proper laugh",
    "Edge of your seat",
    "Bring tissues",
    "Watch it with the family",
    "Underrated gem",
    "So bad it's good"
];
const VERDICT_IDS = new Set(VERDICTS.map(v => v.id));

/**
 * The first set had four verdicts. A TV that fetched the shelf before the
 * change still offers those, and a verdict the server does not recognise
 * CLEARS the vote (that is how "take it back" works) - so without this a
 * press on an old "Top movie" would silently erase the person's verdict.
 * Old ids are folded into the new three instead.
 */
const LEGACY = { top: "kaktops", ok: "mid" };
function canonical(v) { return LEGACY[v] || v; }

/** [{ shareId, by, byDevice, at, kind, id, name, poster, background, year, note, verdicts: {voter: {by, verdict, at}} }] */
let items = [];

/**
 * voterKey -> { name, icon, colour, at }: each person's CURRENT picture.
 *
 * Pictures are not copied onto a share or a vote. Somebody who changes
 * their picture - painted set, drawn icon, or a photo made on their phone,
 * which the TV stores as a link to this server's /avatars - would
 * otherwise be shown with the old one on everything they ever shared.
 * Every call a TV makes to the shelf refreshes its viewer's entry here,
 * and everything is drawn from the latest.
 */
let faces = {};

// --------------------------------------------------------------- persistence

function load() {
    try {
        const raw = JSON.parse(fs.readFileSync(STORE, "utf-8"));
        // the first version stored a bare array; it now holds faces too
        items = Array.isArray(raw) ? raw : (Array.isArray(raw && raw.items) ? raw.items : []);
        faces = (raw && !Array.isArray(raw) && raw.faces) || {};
    } catch (e) {
        items = [];
        faces = {};
    }
    // anything stored under the old four verdicts reads as the new three
    for (const it of items) {
        for (const v of Object.values(it.verdicts || {})) v.verdict = canonical(v.verdict);
    }
}
load();

let saveTimer = null;
function save() {
    // debounced: a burst of verdicts should cost one write
    if (saveTimer) return;
    saveTimer = setTimeout(() => {
        saveTimer = null;
        try {
            fs.mkdirSync(path.dirname(STORE), { recursive: true });
            fs.writeFileSync(STORE, JSON.stringify({ items, faces }));
        } catch (e) {
            console.warn("[shared] save failed:", e.message);
        }
    }, 400);
}

// --------------------------------------------------------------- helpers

function clip(v, n = 300) {
    if (v === null || v === undefined) return "";
    return String(v).replace(/[\r\n]+/g, " ").slice(0, n);
}

function newId() {
    return "s" + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
}

/** one vote per person per TV, so two profiles on one box still differ */
function voterKey(deviceId, name) {
    return `${clip(deviceId, 60)}|${clip(name, 40).toLowerCase()}`;
}

/**
 * Remember what this viewer looks like right now. Only a well-formed
 * picture reference is kept: one of the app's own (art:/av:), or an https
 * link, which is what a phone upload becomes.
 */
function seen(deviceId, name, face) {
    if (!deviceId || !name || !face) return;
    const icon = clip(face.icon, 400);
    const okIcon = icon === "" || /^(art|av):[a-z0-9_-]{1,40}$/i.test(icon) || /^https:\/\/[^\s"'<>]{1,380}$/i.test(icon);
    const colour = /^-?\d{1,11}$/.test(String(face.colour)) ? Number(face.colour) : null;
    const key = voterKey(deviceId, name);
    const prev = faces[key];
    const next = { name: clip(name, 40), icon: okIcon ? icon : (prev ? prev.icon : ""),
                   colour: colour !== null ? colour : (prev ? prev.colour : null), at: Date.now() };
    if (prev && prev.icon === next.icon && prev.colour === next.colour && prev.name === next.name) return;
    faces[key] = next;
    save();
}

/** the latest picture for a person, or just their name if never seen */
function faceOf(key, name) {
    const f = faces[key];
    return { name: name, icon: f ? f.icon : "", colour: f ? f.colour : null };
}

/**
 * What the app gets: the stored item plus a tally it would otherwise
 * have to work out for itself on every bind.
 */
function publicItem(it, deviceId, name) {
    const verdicts = Object.entries(it.verdicts || {}).map(([k, v]) => ({ ...v, key: k }));
    const counts = {};
    for (const v of verdicts) counts[v.verdict] = (counts[v.verdict] || 0) + 1;
    const mine = (it.verdicts || {})[voterKey(deviceId, name)];
    const sharer = faceOf(voterKey(it.byDevice, it.by), it.by);
    return {
        shareId: it.shareId,
        by: it.by,
        byIcon: sharer.icon,
        byColour: sharer.colour,
        at: it.at,
        note: it.note || "",
        kind: it.kind,
        id: it.id,
        name: it.name,
        poster: it.poster,
        background: it.background,
        year: it.year,
        counts,
        // who said what, newest first - the sharer wants the names
        verdicts: verdicts
            .sort((a, b) => b.at - a.at)
            .map(v => {
                const f = faceOf(v.key, v.by);
                return { by: v.by, verdict: v.verdict, at: v.at, icon: f.icon, colour: f.colour };
            }),
        mine: mine ? mine.verdict : null,
        // only whoever put it there can take it down
        canRemove: it.byDevice === clip(deviceId, 60)
    };
}

// --------------------------------------------------------------- the shelf

function list(deviceId, name, face) {
    seen(deviceId, name, face);
    return {
        verdictSet: VERDICTS,
        notes: NOTES,
        items: items.map(it => publicItem(it, deviceId, name))
    };
}

function add(deviceId, name, item, face) {
    if (!item || !item.id || !item.kind) return { error: "item needs a kind and an id" };
    seen(deviceId, name, face);
    const who = clip(name, 40) || "Someone";

    // re-sharing a title already on the shelf moves it to the top and
    // keeps the verdicts rather than creating a second copy of it
    const existing = items.find(x => x.kind === clip(item.kind, 20) && x.id === clip(item.id, 120));
    if (existing) {
        existing.at = Date.now();
        existing.by = who;
        existing.byDevice = clip(deviceId, 60);
        if (item.note !== undefined) existing.note = clip(item.note, MAX_VERDICT_NOTE);
        items = [existing, ...items.filter(x => x !== existing)];
        save();
        return { ok: true, shareId: existing.shareId, already: true };
    }

    const entry = {
        shareId: newId(),
        by: who,
        byDevice: clip(deviceId, 60),
        at: Date.now(),
        note: clip(item.note, MAX_VERDICT_NOTE),
        kind: clip(item.kind, 20),
        id: clip(item.id, 120),
        name: clip(item.name, 200),
        poster: clip(item.poster, 400),
        background: clip(item.background, 400),
        year: clip(item.year, 10),
        verdicts: {}
    };
    items = [entry, ...items].slice(0, MAX_ITEMS);
    save();
    return { ok: true, shareId: entry.shareId };
}

function remove(deviceId, shareId) {
    const it = items.find(x => x.shareId === shareId);
    if (!it) return { error: "not on the shelf" };
    if (it.byDevice !== clip(deviceId, 60)) {
        return { error: `only ${it.by} can take that one down` };
    }
    items = items.filter(x => x !== it);
    save();
    return { ok: true };
}

/**
 * Leave a verdict, or change the one already left. Passing a verdict that
 * is not in the set clears it, which is how "actually, never mind" works.
 */
function react(deviceId, name, shareId, verdict, face) {
    seen(deviceId, name, face);
    const it = items.find(x => x.shareId === shareId);
    if (!it) return { error: "not on the shelf" };
    const key = voterKey(deviceId, name);
    it.verdicts = it.verdicts || {};
    verdict = canonical(verdict);
    if (!VERDICT_IDS.has(verdict)) {
        delete it.verdicts[key];
    } else {
        it.verdicts[key] = { by: clip(name, 40) || "Someone", verdict, at: Date.now() };
    }
    save();
    return { ok: true, item: publicItem(it, deviceId, name) };
}

module.exports = { list, add, remove, react, VERDICTS, NOTES };
