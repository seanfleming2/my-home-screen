// Saves the names of about 2,500 well-known shows and movies, so search can suggest them after a letter or two.
// TMDB's own search favors exact words: "sev" finds Turkish films but not Severance.
// Writes prototype/data/popular.json as [id, title, year, picture], most popular first.
import fs from 'node:fs';
try { process.loadEnvFile(new URL('../.env', import.meta.url)); } catch {}
const TOKEN = process.env.TMDB_TOKEN;
if (!TOKEN) { console.error('No TMDB_TOKEN in .env'); process.exit(1); }
const short = /^[0-9a-f]{32}$/i.test(TOKEN);
async function page(kind, params) {
  const u = new URL('https://api.themoviedb.org/3/discover/' + kind);
  for (const [k, v] of Object.entries({ watch_region: 'US', include_adult: false, ...params, ...(short ? { api_key: TOKEN } : {}) })) u.searchParams.set(k, v);
  for (let i = 0; ; i++) {
    const r = await fetch(u, { headers: short ? {} : { authorization: 'Bearer ' + TOKEN } });
    if (r.ok) return (await r.json()).results;
    if (r.status !== 429 || i > 4) throw new Error('TMDB answered ' + r.status);
    await new Promise(done => setTimeout(done, 2000));
  }
}
const jobs = [];
for (const kind of ['tv', 'movie']) {
  for (let p = 1; p <= 50; p++) jobs.push([kind, { sort_by: 'vote_count.desc', with_original_language: 'en', page: p }]);
  // Newer titles haven't collected many votes yet
  for (let p = 1; p <= 20; p++) jobs.push([kind, { sort_by: 'popularity.desc', 'vote_count.gte': 20, page: p }]);
}
const all = new Map();
await Promise.all([...Array(8)].map(async () => {
  for (let j; (j = jobs.shift()); ) for (const r of await page(...j)) if (r.backdrop_path) all.set(j[0] + '-' + r.id, [r.popularity, r.name || r.title, (r.first_air_date || r.release_date || '').slice(0, 4), r.backdrop_path.slice(1)]);
}));
if (all.size < 1000) throw new Error('Only ' + all.size + ' titles, so the list was left alone');
const list = [...all].sort((a, b) => b[1][0] - a[1][0]).map(([id, [, ...rest]]) => [id, ...rest]);
fs.writeFileSync(new URL('../prototype/data/popular.json', import.meta.url), JSON.stringify(list));
console.log(list.length + ' popular titles listed');
