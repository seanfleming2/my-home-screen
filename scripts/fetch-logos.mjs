// Gets the logos for the YouTube TV channels from TMDB, for channels whose show has no picture. Build the launcher again afterwards.
// Run: node scripts/fetch-logos.mjs
import {mkdir, writeFile} from 'node:fs/promises';

// Channel name in YouTube TV, and its network's number on TMDB. Add your local stations with their network's number:
// ABC 2, NBC 6, CBS 16, FOX 19, PBS 14, The CW 71, Univision 28, Telemundo 193. For example "WXYZ": 2.
// Left out because TMDB's logo is wrong or out of date: Hallmark Family, Hallmark Mystery, Start TV.
const CHANNELS = {
  "ABC News Live": 8231, "ACC Network": 5710, "AMC": 174, "Animal Planet": 91, "BBC America": 493, "BBC News": 375,
  "BET": 24, "BTN": 917, "Bloomberg TV+": 666, "Bravo": 74, "C-SPAN": 322, "C-SPAN2": 322, "C-SPAN3": 322, "CMT": 85,
  "CNBC": 175, "CNN": 59, "Comedy Central": 47, "Cozi": 5464, "Dabl": 5434, "Discovery Channel": 64, "E!": 76, "ESPN": 29, "ESPN2": 70,
  "ESPNU": 81, "ESPNews": 109, "FOX Business": 2320, "FOX News": 45, "FS1": 2317, "FS2": 875, "FX": 88, "FXX": 1035,
  "Food Network": 143, "Freeform": 1267, "Galavision": 422, "Game Show Network": 63, "Golf Channel": 420, "HGTV": 210,
  "HLN": 181, "Hallmark Channel": 384, "ID": 244, "IFC": 124, "ION": 293, "MS NOW": 8703, "MTV": 33, "Magnolia Network": 4519,
  "NBA TV": 301, "NBC Sports Network": 413, "NFL Network": 313, "NewsNation": 6237, "OWN": 827, "One America News": 9547,
  "Oxygen True Crime": 132, "Paramount": 2076, "Pop": 516, "SEC Network": 2872, "SYFY": 77, "SundanceTV": 270, "TBS": 68, "TLC": 84,
  "TNT": 41, "TV Land": 397, "The Weather Channel": 306, "Travel Channel": 209, "Turner Classic Movies": 408,
  "USA": 30, "VH1": 158, "WE tv": 448, "truTV": 364,
};
// TMDB's first choice for NBC is a logo from the 1950s
const BETTER = {6: '/cm111bsDVlYaC1foL0itvEI4yLG.png'};

process.loadEnvFile(new URL('../.env', import.meta.url).pathname);
const key = process.env.TMDB_TOKEN, short = /^[0-9a-f]{32}$/i.test(key), dir = new URL('../prototype/data/logo/', import.meta.url);

async function logo(id) {
  const r = await fetch(`https://api.themoviedb.org/3/network/${id}${short ? '?api_key=' + key : ''}`, {headers: short ? {} : {authorization: 'Bearer ' + key}});
  if (!r.ok) throw new Error('TMDB answered ' + r.status);
  const path = BETTER[id] ?? (await r.json()).logo_path;
  if (!path) return null;
  const img = await fetch('https://image.tmdb.org/t/p/w300' + path.replace(/\.svg$/, '.png'));
  if (!img.ok) throw new Error('picture ' + img.status);
  return Buffer.from(await img.arrayBuffer());
}

const got = new Map(), ids = [...new Set(Object.values(CHANNELS))], missing = [];
await Promise.all(Array.from({length: 8}, async () => {
  for (let id; (id = ids.pop());) for (let tries = 0; ; tries++) {
    try { got.set(id, await logo(id)); break; }
    catch (e) { if (tries > 2) { console.warn(`${id}: ${e.message}`); break; } await new Promise(done => setTimeout(done, 1000 * 2 ** tries)); }
  }
}));
if (got.size === 0) { console.error('No logos. The old ones are still there.'); process.exit(1); }
await mkdir(dir, {recursive: true});
for (const [name, id] of Object.entries(CHANNELS)) {
  const file = new URL(name.toLowerCase().replace(/[^a-z0-9]/g, '') + '.png', dir);      // the same rule as Guide.plain
  if (got.get(id)) await writeFile(file, got.get(id)); else missing.push(name);
}
console.log(`${Object.keys(CHANNELS).length - missing.length} channel logos` + (missing.length ? `, none for ${missing.join(', ')}` : ''));
