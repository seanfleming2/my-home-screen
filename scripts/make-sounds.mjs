// Makes the short navigation sounds, so nothing has to be downloaded or licensed. Run it again after changing a number.
// Writes prototype/sound/<style>/*.wav, which the launcher build copies into the app. Sounds.java and index.html list the same styles.
//
// What keeps them from getting annoying: a soft start instead of a click, very little above 3 kHz, moving at less than half
// the level of selecting because it's heard the most, and every note from one scale (D, E, A), so quick presses sound fine together.
import fs from 'node:fs';
const RATE = 48000, OUT = new URL('../prototype/sound/', import.meta.url);
const A3 = 220, D4 = 293.66, E4 = 329.63, A4 = 440, D5 = 587.33, E5 = 659.26, A5 = 880;
// An instrument: how long the start takes, how fast it fades (seconds), and its overtones as [times the pitch, level, share of the fade].
// "drop" starts each note higher, as [share of the pitch, how fast it settles in seconds], and "room" scales the echoes.
// Notes are [start in seconds, pitch, level]. "loud" is the final peak, from 0 to 1.
const STYLES = {
  // A fingertip on a padded surface, in the spirit of Apple TV's: one short, low, muted tap, a little fuller for selecting.
  // Each tap starts slightly high and settles at once, which is what makes it a tap rather than a note.
  soft: {
    rise: .002, fade: .022, drop: [.55, .006], room: .5, parts: [[1, 1, 1], [2, .1, .4]],
    move: { loud: .065, fade: .012, notes: [[0, E4, 1]] },
    ok: { loud: .17, notes: [[0, D4, 1], [0, A4, .22]] },
    back: { loud: .13, fade: .019, notes: [[0, A3, 1], [0, E4, .25]] },
  },
  // A marimba bar with a soft mallet: its second overtone is two octaves up and gone almost at once
  wood: {
    rise: .003, fade: .038, parts: [[1, 1, 1], [3.95, .13, .22]],
    move: { loud: .07, fade: .017, notes: [[0, E4, 1]] },
    ok: { loud: .17, notes: [[0, E4, .5], [.035, A4, 1]] },
    back: { loud: .14, notes: [[0, E4, 1]] },
  },
  // A fingertip on a wine glass: a little brighter, with a slow, quiet shimmer
  glass: {
    rise: .008, fade: .095, parts: [[1, 1, 1], [1.004, .5, 1], [2.32, .07, .4]],
    move: { loud: .045, fade: .03, notes: [[0, D5, 1]] },
    ok: { loud: .12, notes: [[0, D5, .6], [.045, A5, .8]] },
    back: { loud: .1, notes: [[0, E5, .5], [.045, D5, 1]] },
  },
};
// A small, soft room: faint echoes as [delay in seconds, level]
const ROOM = [[.011, .16], [.019, .12], [.031, .09], [.047, .06], [.067, .035]];

/** Rounds off everything above hz. */
function soften(x, hz) {
  const k = 1 - Math.exp(-2 * Math.PI * hz / RATE);
  let y = 0;
  return x.map(v => y += k * (v - y));
}

function make(style, sound) {
  const fade = sound.fade ?? style.fade, dry = new Float64Array(RATE), [high, settle] = style.drop ?? [0, 1];
  for (const [at, hz, level] of sound.notes) for (const [times, part, share] of style.parts)
    for (let i = Math.round(at * RATE); i < RATE; i++) {
      const t = i / RATE - at;
      const start = t < style.rise ? .5 - .5 * Math.cos(Math.PI * t / style.rise) : 1;
      dry[i] += level * part * start * Math.exp(-t / (fade * share)) * Math.sin(2 * Math.PI * hz * times * (t + high * settle * (1 - Math.exp(-t / settle))));
    }
  const wet = soften(dry, 1400), out = dry.slice();
  for (const [delay, level] of ROOM) for (let i = Math.round(delay * RATE); i < RATE; i++) out[i] += (style.room ?? 1) * level * wet[i - Math.round(delay * RATE)];
  const done = soften(soften(out, 4500), 4500), peak = done.reduce((m, v) => Math.max(m, Math.abs(v)), 0);
  // Stop once it's a thousandth of its loudest, with the last 10 ms faded out
  let count = RATE;
  while (Math.abs(done[count - 1]) < peak / 1000) count--;
  return Array.from(done.subarray(0, count), (v, i) => v / peak * sound.loud * Math.min(1, (count - i) / 480));
}

for (const [name, style] of Object.entries(STYLES)) for (const kind of ['move', 'ok', 'back']) {
  const s = make(style, style[kind]), wav = Buffer.alloc(44 + s.length * 2);
  wav.write('RIFF', 0); wav.writeUInt32LE(36 + s.length * 2, 4); wav.write('WAVEfmt ', 8); wav.writeUInt32LE(16, 16); wav.writeUInt16LE(1, 20); wav.writeUInt16LE(1, 22);
  wav.writeUInt32LE(RATE, 24); wav.writeUInt32LE(RATE * 2, 28); wav.writeUInt16LE(2, 32); wav.writeUInt16LE(16, 34); wav.write('data', 36); wav.writeUInt32LE(s.length * 2, 40);
  s.forEach((v, i) => wav.writeInt16LE(Math.round(v * 32767), 44 + i * 2));
  fs.mkdirSync(new URL(name, OUT), { recursive: true });
  fs.writeFileSync(new URL(`${name}/${kind}.wav`, OUT), wav);
  console.log(name, kind, Math.round(s.length / RATE * 1000) + ' ms');
}
