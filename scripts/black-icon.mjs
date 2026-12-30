// Turns an icon's nearly black background into true black, so it sits well beside the others. Whites and colors stay as they were.
// fetch-shows.mjs uses it for Peacock. By hand: node scripts/black-icon.mjs <file.png>
import {readFile, writeFile} from 'node:fs/promises';
import {pathToFileURL} from 'node:url';
import {crc32, deflateSync, inflateSync} from 'node:zlib';

/** Returns the new file, or the same one when it isn't a plain RGB picture on a nearly black background. */
export function blackIcon(png) {
  if (png.readUInt32BE(0) !== 0x89504e47) return png;
  const wide = png.readUInt32BE(16), tall = png.readUInt32BE(20), idat = [];
  if (png[24] !== 8 || png[25] !== 2 || png[28] !== 0) return png;     // 8-bit RGB, not interlaced
  for (let at = 8; at < png.length;) {
    const n = png.readUInt32BE(at);
    if (png.toString('latin1', at + 4, at + 8) === 'IDAT') idat.push(png.subarray(at + 8, at + 8 + n));
    at += n + 12;
  }
  const raw = inflateSync(Buffer.concat(idat)), row = wide * 3 + 1, p = Buffer.alloc(row * tall);   // p keeps a zero in front of each row
  for (let y = 0; y < tall; y++) for (let x = 1; x < row; x++) {
    const i = y * row + x, a = x > 3 ? p[i - 3] : 0, b = y ? p[i - row] : 0, c = x > 3 && y ? p[i - row - 3] : 0, how = raw[y * row];
    const t = a + b - c, da = Math.abs(t - a), db = Math.abs(t - b), dc = Math.abs(t - c);
    p[i] = raw[i] + (how === 1 ? a : how === 2 ? b : how === 3 ? (a + b) >> 1 : how === 4 ? (da <= db && da <= dc ? a : db <= dc ? b : c) : 0);
  }
  const corner = Math.max(p[1], p[2], p[3]);
  if (corner === 0 || corner > 48) return png;
  const floor = corner + 4;       // a little extra covers specks left by compression
  for (let y = 0; y < tall; y++) for (let x = 1; x < row; x++) { const i = y * row + x; p[i] = Math.max(0, Math.round((p[i] - floor) * 255 / (255 - floor))); }
  const part = (name, data) => {
    const b = Buffer.alloc(data.length + 12);
    b.writeUInt32BE(data.length, 0); b.write(name, 4, 'latin1'); data.copy(b, 8);
    b.writeUInt32BE(crc32(b.subarray(4, 8 + data.length)), 8 + data.length);
    return b;
  };
  return Buffer.concat([png.subarray(0, 8), part('IHDR', png.subarray(16, 29)), part('IDAT', deflateSync(p, {level: 9})), part('IEND', Buffer.alloc(0))]);
}

if (process.argv[2] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const file = process.argv[2], old = await readFile(file), now = blackIcon(old);
  if (now === old) console.log('No change needed.');
  else { await writeFile(file, now); console.log('Background is now black.'); }
}
