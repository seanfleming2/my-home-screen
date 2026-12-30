// Gets pictures for syndicated shows and reruns, which TVmaze's guide leaves out. They go inside the app, so a program YouTube TV reports
// can be matched on the stick without looking it up online. Build the launcher again afterwards.
// Run: node scripts/fetch-daytime.mjs
import {mkdir, writeFile} from 'node:fs/promises';

const SHOWS = ['Live with Kelly and Mark', 'The Kelly Clarkson Show', 'The Drew Barrymore Show', 'The Jennifer Hudson Show', 'Tamron Hall', 'Sherri', 'The View',
  'Good Morning America', 'GMA3', 'The Price Is Right', "Let's Make a Deal", 'Wheel of Fortune', 'Jeopardy!', 'Family Feud', 'Entertainment Tonight', 'Access Hollywood',
  'Extra', 'Inside Edition', 'Judge Judy', 'Hot Bench', 'SportsCenter', 'Get Up', 'The Office', 'Friends', 'Seinfeld', 'The Big Bang Theory', 'Young Sheldon', 'Modern Family',
  'Law & Order', 'Law & Order: Special Victims Unit', 'NCIS', 'Criminal Minds', 'Chicago P.D.', 'Chicago Fire', "Bob's Burgers", 'The Simpsons', 'Family Guy', 'South Park'];

process.loadEnvFile(new URL('../.env', import.meta.url).pathname);
const key = process.env.TMDB_TOKEN, short = /^[0-9a-f]{32}$/i.test(key), dir = new URL('../prototype/data/daytime/', import.meta.url);
const plain = s => s.toLowerCase().replace(/[^a-z0-9]/g, '');      // the same rule as Guide.plain

async function picture(name) {
  const u = new URL('https://api.themoviedb.org/3/search/tv');
  u.searchParams.set('query', name);
  if (short) u.searchParams.set('api_key', key);
  const r = await fetch(u, {headers: short ? {} : {authorization: 'Bearer ' + key}});
  if (!r.ok) throw new Error('TMDB answered ' + r.status);
  const hit = (await r.json()).results.filter(h => plain(h.name) === plain(name) && h.origin_country?.includes('US') && h.backdrop_path).sort((a, b) => b.popularity - a.popularity)[0];
  if (!hit) return null;
  const img = await fetch('https://image.tmdb.org/t/p/w780' + hit.backdrop_path);
  if (!img.ok) throw new Error('picture ' + img.status);
  return Buffer.from(await img.arrayBuffer());
}

await mkdir(dir, {recursive: true});
const todo = [...SHOWS], missing = [];
await Promise.all(Array.from({length: 8}, async () => {
  for (let name; (name = todo.pop());) try {
    const got = await picture(name);
    if (got) await writeFile(new URL(`daytime-${plain(name)}.jpg`, dir), got); else missing.push(name);
  } catch (e) { missing.push(`${name} (${e.message})`); }
}));
console.log(`${SHOWS.length - missing.length} pictures` + (missing.length ? `, none for ${missing.join(', ')}` : ''));
