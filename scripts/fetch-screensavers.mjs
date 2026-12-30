// Saves the list of Apple TV's screensaver videos. Only names and file addresses are saved: the videos stream from Apple when they play.
// Writes prototype/data/screensavers.json. Run it again now and then, as Apple adds videos.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import https from 'node:https';
import { execFileSync } from 'node:child_process';
const LIST = 'https://sylvan.apple.com/Aerials/resources-16.tar', BASE = 'https://sylvan.apple.com/';
const ca = fs.readFileSync(new URL('../launcher/res/raw/apple_root.pem', import.meta.url));   // Apple signs this server itself
const tar = await new Promise((done, fail) => https.get(LIST, { ca, timeout: 30000 }, r => {
  if (r.statusCode !== 200) return fail(new Error('Apple answered ' + r.statusCode));
  const parts = []; r.on('data', d => parts.push(d)); r.on('end', () => done(Buffer.concat(parts))); r.on('error', fail);
}).on('error', fail));
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'aerials-'));
try {
  fs.writeFileSync(path.join(dir, 'list.tar'), tar);
  const { assets } = JSON.parse(execFileSync('tar', ['-xOf', path.join(dir, 'list.tar'), 'entries.json'], { maxBuffer: 32 << 20 }));
  const file = u => { if (!u?.startsWith(BASE) || !/^[\w./-]+\.mov$/.test(u.slice(BASE.length))) throw new Error('Unexpected address: ' + u); return u.slice(BASE.length); };
  // Name, then the smaller HEVC file, then the H.264 one for players that can't manage HEVC
  const list = assets.map(a => [a.accessibilityLabel, file(a['url-1080-SDR']), file(a['url-1080-H264'])]);
  if (list.length < 20) throw new Error('Only ' + list.length + ' videos, so the list was left alone');
  fs.writeFileSync(new URL('../prototype/data/screensavers.json', import.meta.url), JSON.stringify(list));
  console.log(list.length + ' screensaver videos listed');
} finally { fs.rmSync(dir, { recursive: true }); }
