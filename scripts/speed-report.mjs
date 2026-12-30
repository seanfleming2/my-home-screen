// Copies the speed log off the Fire Stick and sums it up in plain words. The stick needs to be on, with USB debugging allowed.
//   node scripts/speed-report.mjs                   reads the stick (set STICK=<its address>:5555 first) and keeps a copy in logs/
//   node scripts/speed-report.mjs logs/<file>       sums up a copy made earlier
//   add --build <number> to look at one build only, for comparing before and after a change
import fs from 'node:fs';
import { execFileSync } from 'node:child_process';
const STICK = process.env.STICK, FROM = '/sdcard/Android/media/local.firestick.launcher/speed.jsonl';
const args = process.argv.slice(2), at = args.indexOf('--build'), only = at >= 0 ? Number(args.splice(at, 2)[1]) : null;
let file = args[0];
if (!file) {
  if (!STICK) { console.log('Say which Fire Stick: STICK=<its address>:5555 node scripts/speed-report.mjs'); process.exit(1); }
  const adb = (...a) => execFileSync('adb', a, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
  const dir = new URL('../logs/', import.meta.url);
  fs.mkdirSync(dir, { recursive: true });
  file = new URL(`speed-${new Date().toISOString().slice(0, 16).replace(/[:T]/g, '-')}.jsonl`, dir);
  try {
    if (STICK.includes(':')) adb('connect', STICK);
    adb('-s', STICK, 'pull', FROM, file.pathname);
  } catch (e) {
    const why = String(e.stderr || e.message).trim();
    console.log(/unauthorized/.test(why) ? 'The Fire Stick hasn’t allowed this Mac. Choose Allow on the TV, then run this again.'
      : /does not exist|No such file/.test(why) ? 'No log yet. It’s written each time you leave My Home Screen for another app.' : 'Couldn’t reach the Fire Stick: ' + why);
    process.exit(1);
  }
}
const lines = fs.readFileSync(file, 'utf8').split('\n').filter(Boolean).flatMap(l => { try { return [JSON.parse(l)]; } catch { return []; } }).filter(l => !only || l.build === only);
const visits = lines.filter(l => l.times), crashes = lines.filter(l => l.crash);
if (!lines.length) { console.log('The log is empty.'); process.exit(); }

const merge = (list, name) => { const all = new Map(); for (const v of list) for (const [ms, n] of Object.entries(v.times[name] || {})) all.set(+ms, (all.get(+ms) || 0) + n); return [...all].sort((a, b) => a[0] - b[0]); };
const total = h => h.reduce((t, [, n]) => t + n, 0);
const mark = (h, share) => { let left = total(h) * share; for (const [ms, n] of h) if ((left -= n) <= 0) return ms; return h.at(-1)?.[0]; };
const row = (label, h, good) => {
  if (!h.length) return;
  const slow = good ? h.filter(([ms]) => ms >= good).reduce((t, [, n]) => t + n, 0) / total(h) * 100 : null;
  console.log(`  ${label.padEnd(34)}${String(mark(h, .5)).padStart(7)}${String(mark(h, .9)).padStart(9)}${String(mark(h, .99)).padStart(9)}${String(total(h)).padStart(9)}` + (good ? `   ${slow.toFixed(slow < 10 ? 1 : 0)}% over ${good}` : ''));
};
const title = s => console.log(`\n${s.padEnd(36)}${'typical'.padStart(7)}${'slow 10%'.padStart(9)}${'worst 1%'.padStart(9)}${'count'.padStart(9)}`);
const cold = visits.filter(v => v.start === 'cold'), back = visits.filter(v => v.start === 'return');
console.log(`${visits.length} visit${visits.length === 1 ? "" : "s"} from ${lines[0].at.slice(0, 10)} to ${lines.at(-1).at.slice(0, 10)}, build ${[...new Set(lines.map(l => l.build))].join(', ')}. Times in milliseconds.`);
title('Appearing');
row('Fresh start, screen shows', merge(cold, 'shown'), 1000); row('Fresh start, all pictures', merge(cold, 'pictures complete'), 1500);
row('Coming back, screen shows', merge(back, 'shown'), 100); row('Coming back, all pictures', merge(back, 'pictures complete'), 200);
title('Button press to screen');
for (const w of ['home', 'panel', 'search', 'title']) row({ home: 'Home', panel: 'Customize and options', search: 'Search', title: 'A show’s page' }[w], merge(visits, 'press ' + w), 100);
title('Search, after each letter');
row('First match shows', merge(visits, 'search first match'), 500); row('First screen full, or finished', merge(visits, 'search filled'), 1500);
title('Each frame while moving');
for (const w of ['home', 'panel', 'search', 'title']) row({ home: 'Home', panel: 'Customize and options', search: 'Search', title: 'A show’s page' }[w], merge(visits, 'frame ' + w), 36);
row('Our part of it', merge(visits, 'our part'), 12); row('The graphics part', merge(visits, 'graphics part'), 12);
title('Loading');
for (const [n, l] of [['load picture', 'One picture'], ['load app tile', 'One app tile'], ['internet lookup', 'One internet lookup'], ['daily update', 'Daily show update']]) row(l, merge(visits, n));

const tally = list => { const t = {}; for (const x of list) t[x] = (t[x] || 0) + 1; return Object.entries(t).sort((a, b) => b[1] - a[1]).map(([k, n]) => `${k} ${n}`).join(', '); };
const counts = {}; for (const v of visits) for (const [k, n] of Object.entries(v.counts || {})) counts[k] = (counts[k] || 0) + n;
const mb = visits.map(v => v.mb).sort((a, b) => a - b);
console.log(`\nFresh starts: ${cold.length} of ${visits.length} visits${cold.length ? `. Before them it was: ${tally(cold.map(v => v.ended || 'unknown'))}` : ''}`);
console.log(`Memory on leaving: usually ${mb[mb.length >> 1]} MB, at most ${mb.at(-1)} MB`);
console.log(`Button presses: ${counts.presses || 0}. Failed: pictures ${counts['picture failed'] || 0}, lookups ${counts['lookup failed'] || 0}, daily updates ${counts['update failed'] || 0}`);
console.log(crashes.length ? `Crashes: ${crashes.length}\n${crashes.map(c => `  ${c.at.slice(0, 16)}  ${c.crash.slice(0, 400)}`).join('\n')}` : 'No crashes.');
