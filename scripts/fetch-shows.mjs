// Fetches featured shows and movies for each streaming service from TMDB, plus artwork, into prototype/data/.
// Run: node scripts/fetch-shows.mjs   (needs TMDB_TOKEN in .env; see README)
import {blackIcon} from './black-icon.mjs';
import {mkdir, readdir, readFile, rename, rm, stat, writeFile} from 'node:fs/promises';
import {dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
try { process.loadEnvFile(join(ROOT, '.env')); } catch {}
const TOKEN = process.env.TMDB_TOKEN;
const API = process.env.TMDB_API || 'https://api.themoviedb.org/3';
const OUT = process.env.SHOWS_OUT || join(ROOT, 'prototype/data');
// TMDB's approved logo, which its terms ask apps to show
const LOGO = process.env.TMDB_LOGO || 'https://www.themoviedb.org/assets/v4/logos/v2/blue_short-8e7b30f73a4020692ccca9c88bafe5dcb6f8a62a4c6bc55cd9ba82bb2cd95f6c.svg';
const REGION = 'US', TV = 7, MOVIES = 3;

// The rules for each service, which the Fire Stick app also uses for its daily update (Daily.java). "names" are matched against TMDB's
// provider names with "+" as "plus" and punctuation removed, and the first that finds anything wins. "network" is the service's own shows.
const RULES = JSON.parse(await readFile(join(ROOT, 'scripts/services.json'), 'utf8'));
const SERVICES = Object.fromEntries(Object.entries(RULES).map(([id, r]) => [id, r.names.map(n => new RegExp(n))]));
const NETWORKS = Object.fromEntries(Object.entries(RULES).map(([id, r]) => [id, r.network]));
// App icons, by exact TMDB provider name
const ICONS = {
  yttv: 'YouTube TV', netflix: 'Netflix', peacock: 'Peacock Premium', max: 'HBO Max', disney: 'Disney Plus', appletv: 'Apple TV',
  prime: 'Amazon Prime Video', paramount: 'Paramount Plus Premium', youtube: 'YouTube', espn: 'ESPN',
};
// Where each app's own page for a title is recorded: Wikidata property, allowed form of the id, link the app opens.
// The first property that has a usable id wins. Anyone can edit Wikidata, so ids that don't fit the form are dropped.
const WIKIDATA = process.env.WIKIDATA || 'https://query.wikidata.org/sparql';
const LINKS = {
  netflix: [['P1874', /^\d{6,9}$/, 'https://www.netflix.com/title/']],
  max: [['P8298', /^(show|movie|mini-series|topical|standalone)\/[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/, 'https://play.hbomax.com/']],
  disney: [['P13902', /^entity-[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/, 'https://www.disneyplus.com/browse/']],
  appletv: [['P9751', /^umc\.cmc\.[a-z\d]{20,26}$/, 'https://tv.apple.com/show/'], ['P9586', /^umc\.cmc\.[a-z\d]{20,26}$/, 'https://tv.apple.com/movie/']],
  prime: [['P14462', /^amzn1\.dv\.gti\.[\da-f]{8}(-[\da-f]{4}){3}-[\da-f]{12}$/, 'https://app.primevideo.com/detail?gti='], ['P8055', /^B[\dA-Z]{9}$/, 'https://app.primevideo.com/detail?asin=']],
};
const RESOLD = /channel|roku|store/;   // the same service sold through another app
const SKIP_TV = '10763,10766,10767';   // news, soaps, talk shows

// Sample recently watched titles, so that row has artwork too
const SAMPLES = ['The Pitt', 'Black Mirror', 'Fallout', 'Poker Face', 'The White Lotus', 'Reacher'];

const fail = m => { console.error(m); process.exit(1); };
if (!TOKEN) fail('No TMDB key found. Run: bash scripts/save-key.sh');

async function get(path, params = {}) {
  const url = new URL(API + path), headers = {accept: 'application/json'};
  for (const [k, v] of Object.entries(params)) url.searchParams.set(k, v);
  // Accept either the long read token or the short API key
  if (/^[0-9a-f]{32}$/i.test(TOKEN)) url.searchParams.set('api_key', TOKEN);
  else headers.authorization = `Bearer ${TOKEN}`;
  for (let tries = 0; ; tries++) {
    const res = await fetch(url, {headers, signal: AbortSignal.timeout(20000)});
    if (res.ok) return res.json();
    if (res.status === 401) fail("TMDB didn't accept the key. Copy it again and rerun: bash scripts/save-key.sh");
    if ((res.status === 429 || res.status >= 500) && tries < 3) {
      await new Promise(r => setTimeout(r, 1000 * 2 ** tries));
      continue;
    }
    throw new Error(`TMDB answered ${res.status} for ${path}`);
  }
}

const plain = s => s.toLowerCase().replace(/\+/g, 'plus').replace(/[^a-z0-9]/g, '');
const pick = (list, patterns) => {
  const own = list.map(p => ({id: p.provider_id, name: plain(p.provider_name)})).filter(p => !RESOLD.test(p.name));
  for (const re of patterns) {
    const hits = own.filter(p => re.test(p.name));
    if (hits.length) return hits.map(p => p.id).join('|');
  }
  return '';
};

const images = new Set();
const keep = path => {
  if (!/^\/[\w-]+\.(jpg|png)$/.test(path || '')) return null;
  images.add(path.slice(1));
  return path.slice(1);
};

const config = await get('/configuration');
const sizes = config.images.backdrop_sizes;
const size = sizes.includes('w780') ? 'w780' : sizes.at(-1);
const imageBase = config.images.secure_base_url + size + '/';

const [tvProviders, movieProviders] = await Promise.all(
  ['tv', 'movie'].map(k => get(`/watch/providers/${k}`, {watch_region: REGION}).then(d => d.results)));

const discover = async (kind, providers, extra) => {
  if (!providers) return [];
  const {results} = await get(`/discover/${kind}`, {
    with_watch_providers: providers, watch_region: REGION, with_watch_monetization_types: 'flatrate|ads',
    sort_by: 'popularity.desc', include_adult: false, language: 'en-US',
    ...(kind === 'tv' ? {without_genres: SKIP_TV} : {}), ...extra,
  });
  return results.filter(r => /^\/[\w-]+\.(jpg|png)$/.test(r.backdrop_path || ''))
    .map(r => ({id: `${kind}-${r.id}`, title: r.name || r.title, path: r.backdrop_path}));
};
const monthsAgo = n => { const d = new Date(); d.setMonth(d.getMonth() - n); return d.toISOString().slice(0, 10); };

// Recent first, then whatever is popular to fill the row. TMDB's popularity is worldwide, so only titles made in English count,
// unless there aren't enough. Not only US ones, or Slow Horses would go too.
const ENGLISH = {with_original_language: 'en'};
const featured = async (kind, providers, recent, count) => {
  const [fresh, popular, any] = await Promise.all([
    discover(kind, providers, {'vote_count.gte': 20, ...ENGLISH, ...recent}), discover(kind, providers, {'vote_count.gte': 100, ...ENGLISH}),
    discover(kind, providers, {'vote_count.gte': 100})]);
  const seen = new Set();
  return [...fresh, ...popular, ...any].filter(s => !seen.has(s.id) && seen.add(s.id)).slice(0, count)
    .map(({path, ...s}) => ({...s, img: keep(path)}));
};

const apps = {};
for (const [id, patterns] of Object.entries(SERVICES)) {
  const [tv, movies] = await Promise.all([
    featured('tv', pick(tvProviders, patterns), {with_networks: NETWORKS[id], 'air_date.gte': monthsAgo(18), 'air_date.lte': monthsAgo(0)}, TV),
    featured('movie', pick(movieProviders, patterns), {'primary_release_date.gte': monthsAgo(24), 'primary_release_date.lte': monthsAgo(0)}, MOVIES)]);
  const mix = [];
  while (tv.length || movies.length) mix.push(...tv.splice(0, 2), ...movies.splice(0, 1));
  if (mix.length) apps[id] = mix;
  console.log(`${id.padEnd(10)} ${mix.length ? mix.length + ' titles' : 'nothing found, keeping placeholders'}`);
}
if (!Object.keys(apps).length) fail('No shows came back, so nothing was changed.');

// Direct links, so a show opens on its own page. A title without one just opens the app.
const items = new Map();   // Wikidata id -> [app id, show]
await Promise.all(Object.entries(apps).filter(([id]) => LINKS[id]).flatMap(([id, list]) => list.map(async s => {
  const [kind, n] = s.id.split('-');
  const q = await get(`/${kind}/${n}/external_ids`).then(d => d.wikidata_id, () => null);
  if (/^Q\d+$/.test(q || '')) items.set(q, [...(items.get(q) || []), [id, s]]);
})));
try {
  const props = Object.values(LINKS).flat().map(([p]) => p);
  const query = `SELECT ?i ?p ?v WHERE { VALUES ?i {${[...items.keys()].map(q => 'wd:' + q).join(' ')}} VALUES ?p {${props.map(p => 'wdt:' + p).join(' ')}} ?i ?p ?v }`;
  const res = await fetch(`${WIKIDATA}?format=json&query=${encodeURIComponent(query)}`,
    {headers: {'user-agent': 'tv-launcher-prototype/0.1 (generic client)'}, signal: AbortSignal.timeout(40000)});
  if (!res.ok) throw new Error(`Wikidata answered ${res.status}`);
  const found = (await res.json()).results.bindings.map(b => [b.i, b.p, b.v].map(x => x.value.replace(/^http:\/\/www\.wikidata\.org\/(entity|prop\/direct)\//, '')));
  for (const [q, uses] of items) for (const [id, s] of uses) for (const [prop, form, base] of LINKS[id]) {
    const hit = found.find(([i, p, v]) => i === q && p === prop && form.test(v));
    if (hit && !s.link) s.link = base + hit[2];
  }
} catch (e) { console.warn(`No direct links this time (${e.message}). Shows will open their app instead.`); }
for (const id in apps) console.log(`${id.padEnd(10)} ${apps[id].filter(s => s.link).length} of ${apps[id].length} open directly`);

const samples = {};
await Promise.all(SAMPLES.map(async title => {
  const {results} = await get('/search/tv', {query: title});
  const hit = results.find(r => r.name === title && r.backdrop_path);
  if (hit) samples[title] = keep(hit.backdrop_path);
}));

await mkdir(join(OUT, 'img'), {recursive: true});
const queue = [...images], missing = new Set();
await Promise.all(Array.from({length: 6}, async () => {
  for (let name; (name = queue.pop());) {
    const file = join(OUT, 'img', name);
    if (await stat(file).then(s => s.size > 0, () => false)) continue;
    try {
      const res = await fetch(imageBase + name, {signal: AbortSignal.timeout(30000)});
      if (!res.ok || !/^image\/(jpeg|png)/.test(res.headers.get('content-type') || '')) throw 0;
      await writeFile(file + '.part', Buffer.from(await res.arrayBuffer()));
      await rename(file + '.part', file);
    } catch { missing.add(name); }
  }
}));
for (const id in apps) apps[id] = apps[id].filter(s => !missing.has(s.img));
for (const t in samples) if (missing.has(samples[t])) delete samples[t];

await mkdir(join(OUT, 'icon'), {recursive: true});
const logoSizes = config.images.logo_sizes || [];
const logoBase = config.images.secure_base_url + (logoSizes.includes('w300') ? 'w300' : 'original');
const icons = {};
await Promise.all(Object.entries(ICONS).map(async ([id, name]) => {
  const path = [...tvProviders, ...movieProviders].find(p => p.provider_name === name)?.logo_path;
  const type = /^\/[\w-]+\.(jpg|png)$/.exec(path || '')?.[1];
  try {
    const res = await fetch(logoBase + path, {signal: AbortSignal.timeout(20000)});
    if (!type || !res.ok || !/^image\/(jpeg|png)/.test(res.headers.get('content-type') || '')) throw 0;
    await writeFile(join(OUT, 'icon', `${id}.${type}`), id === 'peacock' ? blackIcon(Buffer.from(await res.arrayBuffer())) : Buffer.from(await res.arrayBuffer()));
    icons[id] = `${id}.${type}`;
  } catch { console.warn(`No icon for ${name}; its button will show a letter.`); }
}));

const logo = await fetch(LOGO, {signal: AbortSignal.timeout(20000)}).then(r => r.ok ? r.text() : '', () => '');
if (logo.includes('<svg')) await writeFile(join(OUT, 'tmdb.svg'), logo);
else console.warn("Couldn't fetch the TMDB logo. The credit text still shows; run this again to add the logo.");

const data = {logo: logo.includes('<svg'), fetched: new Date().toISOString(), apps, samples, icons};
await writeFile(join(OUT, 'shows.js.part'), `window.SHOW_DATA=${JSON.stringify(data, null, 1).replace(/</g, '\\u003c')};\n`);
await rename(join(OUT, 'shows.js.part'), join(OUT, 'shows.js'));

// Drop artwork that is no longer used
for (const name of await readdir(join(OUT, 'img'))) if (!images.has(name)) await rm(join(OUT, 'img', name));
console.log(`Saved ${images.size - missing.size} pictures${missing.size ? `, ${missing.size} failed` : ''}. Done.`);

// The program pages: what each title is, and which apps have it
await import('./fetch-details.mjs');
// Names for search, then Apple's screensaver list. Neither should stop the rest from being saved.
for (const more of ['./fetch-popular.mjs', './fetch-screensavers.mjs']) try { await import(more); } catch (e) { console.warn(more + ' failed, so its last list stays: ' + e.message); }
