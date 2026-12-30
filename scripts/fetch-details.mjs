// Fetches the details behind each program's page: year, length, rating, description, and which services have it
// (included, free, or paid). Reads the shows saved by fetch-shows.mjs, which runs this at the end.
// Also adds a few titles that can only be rented or need another service, so search has examples of each.
// Run on its own: node scripts/fetch-details.mjs
import {mkdir, readFile, rename, stat, writeFile} from 'node:fs/promises';
import {dirname, join} from 'node:path';
import {fileURLToPath} from 'node:url';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
try { process.loadEnvFile(join(ROOT, '.env')); } catch {}
const TOKEN = process.env.TMDB_TOKEN;
const API = process.env.TMDB_API || 'https://api.themoviedb.org/3';
const OUT = process.env.SHOWS_OUT || join(ROOT, 'prototype/data');
const PICTURES = process.env.TMDB_IMAGES || 'https://image.tmdb.org/t/p/w780/';
// Always included as examples: Only Murders in the Building, Smallville, The Mentalist, The Amazing World of Gumball, 26.2 to Life (ESPN)
const EXAMPLES = ['tv-107113', 'tv-4604', 'tv-5920', 'tv-37606', 'movie-1045623'];
const REGION = 'US', RENTALS = 8, HULU = 4, ELSEWHERE = 3;

// TMDB's service names for each app. Resold versions, such as "HBO Max Amazon Channel", are separate subscriptions and don't count.
// Everything on Hulu plays in the Disney+ app, so it counts as Disney+. ESPN doesn't.
const INCLUDED = {
  netflix: /^Netflix( Standard with Ads)?$/, peacock: /^Peacock Premium( Plus)?$/, max: /^HBO Max$/, disney: /^(Disney Plus|Hulu)$/,
  appletv: /^Apple TV$/, prime: /^Amazon Prime Video( with Ads)?$/, paramount: /^Paramount Plus (Essential|Premium)$/, yttv: /^YouTube TV$/,
};
const FREE = {prime: /^Amazon Prime Video Free with Ads$/, appletv: /^Apple TV$/, youtube: /^YouTube( Free)?$/};
const PAID = {prime: /^Amazon Video$/, appletv: /^Apple TV Store$/, youtube: /^YouTube$/};
// Not worth suggesting: resold channels, cable packages, and apps that aren't on a US Fire Stick
const IGNORE = /channel|on demand|fubo|sling|philo|fxnow|^tbs$|^tnt$|^tru tv$|netflix|amazon|youtube premium|vix|roku|^nbc$|usa network|adult swim|fox one/i;

const fail = m => { console.error(m); process.exit(1); };
if (!TOKEN) fail('No TMDB key found. Run: bash scripts/save-key.sh');
const short = /^[0-9a-f]{32}$/i.test(TOKEN);
async function get(path, params = {}) {
  const url = new URL(API + path);
  for (const [k, v] of Object.entries({...params, ...(short ? {api_key: TOKEN} : {})})) url.searchParams.set(k, v);
  for (let tries = 0; ; tries++) {
    const res = await fetch(url, {headers: short ? {} : {authorization: `Bearer ${TOKEN}`}, signal: AbortSignal.timeout(20000)});
    if (res.ok) return res.json();
    if ((res.status !== 429 && res.status < 500) || tries > 2) throw new Error(`TMDB answered ${res.status} for ${path}`);
    await new Promise(r => setTimeout(r, 1000 * 2 ** tries));
  }
}

const file = await readFile(join(OUT, 'shows.js'), 'utf8').catch(() => fail('Run fetch-shows.mjs first.'));
const shows = JSON.parse(file.replace(/^window\.SHOW_DATA=/, '').replace(/;\s*$/, ''));

function services(us = {}) {
  const names = kind => (us[kind] || []).map(p => p.provider_name);
  const on = [];
  const add = (app, how) => { if (!on.some(o => o[0] === app && o[1] !== 'buy' && o[1] !== 'rent')) on.push([app, how]); };
  for (const [app, re] of Object.entries(INCLUDED)) if (names('flatrate').some(n => re.test(n))) add(app, 'included');
  for (const [app, re] of Object.entries(FREE)) if ([...names('free'), ...names('ads')].some(n => re.test(n))) add(app, 'free');
  for (const [app, re] of Object.entries(PAID)) {
    const rent = names('rent').some(n => re.test(n)), buy = names('buy').some(n => re.test(n));
    if (rent || buy) on.push([app, rent && buy ? 'both' : rent ? 'rent' : 'buy']);
  }
  const mine = n => Object.values(INCLUDED).some(re => re.test(n));
  const other = [...new Set(['flatrate', 'free', 'ads'].flatMap(names))].filter(n => !mine(n) && !IGNORE.test(n))
    .map(n => n.replace('ESPN Plus', 'ESPN Select').replace('YouTube Free', 'YouTube').replace(/ Plus$/, '+').replace(/ TV$/, m => n === 'Tubi TV' ? '' : m));
  // Every service by name, so the launcher can match apps installed later. The same rules are in Titles.java
  const all = new Map();
  for (const [kind, how] of [['free', 'free'], ['ads', 'free'], ['flatrate', 'included'], ['rent', 'rent'], ['buy', 'buy']])
    for (const n of names(kind)) if (!/(amazon|amzon|apple tv|roku premium) channel/i.test(n)) all.set(n, !all.has(n) ? how : how === 'buy' && all.get(n) === 'rent' ? 'both' : all.get(n));
  return {on, other, services: [...all]};
}

async function details(id) {
  const [kind, n] = id.split('-'), tv = kind === 'tv';
  const d = await get(`/${kind}/${n}`, {language: 'en-US', append_to_response: `watch/providers,${tv ? 'content_ratings' : 'release_dates'}`});
  const h = Math.floor(d.runtime / 60), m = d.runtime % 60, s = d.number_of_seasons;
  const rated = tv ? d.content_ratings.results.find(r => r.iso_3166_1 === REGION)?.rating
    : d.release_dates.results.find(r => r.iso_3166_1 === REGION)?.release_dates.map(r => r.certification).find(Boolean);
  return {
    title: d.name || d.title, img: (d.backdrop_path || '').slice(1),
    facts: [tv ? 'Series' : 'Movie', (d.first_air_date || d.release_date || '').slice(0, 4),
      tv ? s && `${s} season${s > 1 ? 's' : ''}` : d.runtime && [h && `${h} hr`, m && `${m} min`].filter(Boolean).join(' '),
      rated && rated !== 'NR' && rated].filter(Boolean),
    text: d.overview || '', ...services(d['watch/providers'].results[REGION]),
  };
}

const items = {}, samples = {}, extras = [];
const load = async id => (items[id] ??= await details(id));
const ids = [...new Set(Object.values(shows.apps).flat().map(s => s.id))];
for (let i = 0; i < ids.length; i += 8) await Promise.all(ids.slice(i, i + 8).map(load));
for (const a of Object.values(shows.apps)) for (const s of a) items[s.id].img = s.img;   // keep the artwork already on the home screen
for (const title of Object.keys(shows.samples)) {
  const hit = (await get('/search/tv', {query: title})).results.find(r => r.name === title && r.backdrop_path);
  if (!hit) continue;
  samples[title] = `tv-${hit.id}`;
  (await load(samples[title])).img = shows.samples[title];
}

const picture = /^[\w-]+\.(jpg|png)$/;
async function more(kind, params, count, wanted) {
  const {results} = await get(`/discover/${kind}`, {watch_region: REGION, sort_by: 'popularity.desc', include_adult: false, 'vote_count.gte': 100, ...params});
  for (const r of results) {
    const id = `${kind}-${r.id}`;
    if (!count) break;
    if (items[id]) continue;
    const d = await details(id);
    if (!picture.test(d.img) || !wanted(d)) continue;
    items[id] = d; extras.push(id); count--;
  }
}
for (const id of EXAMPLES) if (!items[id]) { await load(id); extras.push(id); }
const has = (d, ...how) => d.on.some(o => how.includes(o[1]));
await more('movie', {with_watch_monetization_types: 'rent'}, RENTALS, d => has(d, 'rent', 'both') && !has(d, 'included', 'free'));
await more('tv', {with_watch_providers: '15', with_watch_monetization_types: 'flatrate'}, HULU, d => d.on.some(o => o[0] === 'disney'));
// Starz, AMC+, MGM+ and Crunchyroll
await more('tv', {with_watch_providers: '43|526|34|283', with_watch_monetization_types: 'flatrate'}, ELSEWHERE, d => d.other.length && !has(d, 'included', 'free'));

await mkdir(join(OUT, 'img'), {recursive: true});
for (const id of extras) {
  const to = join(OUT, 'img', items[id].img);
  if (await stat(to).then(s => s.size > 0, () => false)) continue;
  const res = await fetch(PICTURES + items[id].img, {signal: AbortSignal.timeout(30000)});
  if (!res.ok || !/^image\/(jpeg|png)/.test(res.headers.get('content-type') || '')) { delete items[id]; continue; }
  await writeFile(to, Buffer.from(await res.arrayBuffer()));
}

const data = {fetched: new Date().toISOString(), region: REGION, items, samples, extras: extras.filter(id => items[id])};
await writeFile(join(OUT, 'details.js.part'), `window.SHOW_DETAILS=${JSON.stringify(data, null, 1).replace(/</g, '\\u003c')};\n`);
await rename(join(OUT, 'details.js.part'), join(OUT, 'details.js'));
const all = Object.values(items);
console.log(`Details for ${all.length} titles: ${all.filter(d => has(d, 'included', 'free')).length} included, ${all.filter(d => d.on.length && !has(d, 'included', 'free')).length} paid only, ${all.filter(d => !d.on.length).length} on none of your apps.`);
