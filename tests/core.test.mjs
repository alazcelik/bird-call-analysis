import { test } from 'node:test';
import assert from 'node:assert/strict';
import { fft, computeFrames, encodeWav } from '../app/js/dsp.js';
import { detectEventsInBuffer } from '../app/js/detector.js';
import { makeTemplate, prepareSegment, rankSpecies } from '../app/js/matcher.js';
import { triangulate, fromLocal, bearingDeg } from '../app/js/locate.js';

const SR = 44100;

// Deterministic PRNG so tests are reproducible.
function rng(seed) {
  let s = seed >>> 0;
  return () => ((s = (s * 1664525 + 1013904223) >>> 0) / 4294967296);
}

function noise(seconds, amp, seed = 1) {
  const r = rng(seed);
  const out = new Float32Array(Math.round(seconds * SR));
  for (let i = 0; i < out.length; i++) out[i] = (r() * 2 - 1) * amp;
  return out;
}

// Synthetic "bird calls": frequency sweeps / trills.
function sweep(seconds, f0, f1, amp = 0.3) {
  const n = Math.round(seconds * SR);
  const out = new Float32Array(n);
  let phase = 0;
  for (let i = 0; i < n; i++) {
    const f = f0 + ((f1 - f0) * i) / n;
    phase += (2 * Math.PI * f) / SR;
    const env = Math.sin((Math.PI * i) / n);
    out[i] = amp * env * Math.sin(phase);
  }
  return out;
}

function trill(seconds, fc, rate, amp = 0.3) {
  const n = Math.round(seconds * SR);
  const out = new Float32Array(n);
  for (let i = 0; i < n; i++) {
    const t = i / SR;
    const gate = Math.max(0, Math.sin(2 * Math.PI * rate * t));
    out[i] = amp * gate * Math.sin(2 * Math.PI * fc * t) * Math.sin((Math.PI * i) / n);
  }
  return out;
}

function mix(base, clip, atSeconds) {
  const out = Float32Array.from(base);
  const o = Math.round(atSeconds * SR);
  for (let i = 0; i < clip.length && o + i < out.length; i++) out[o + i] += clip[i];
  return out;
}

test('fft finds a pure tone', () => {
  const n = 1024;
  const re = new Float64Array(n);
  const im = new Float64Array(n);
  for (let i = 0; i < n; i++) re[i] = Math.sin((2 * Math.PI * 50 * i) / n);
  fft(re, im);
  let best = 0;
  for (let k = 1; k < n / 2; k++) if (Math.hypot(re[k], im[k]) > Math.hypot(re[best], im[best])) best = k;
  assert.equal(best, 50);
});

test('feature frames have expected rate', () => {
  const { frames, framesPerSecond } = computeFrames(noise(1, 0.01), SR);
  assert.ok(Math.abs(framesPerSecond - 86) < 1);
  assert.ok(Math.abs(frames.length - framesPerSecond) < 4);
});

test('detector finds calls in noise and ignores silence', () => {
  let audio = noise(6, 0.005);
  audio = mix(audio, sweep(0.5, 2000, 6000), 1.5);
  audio = mix(audio, sweep(0.5, 2000, 6000), 4.0);
  const events = detectEventsInBuffer(audio, SR);
  assert.equal(events.length, 2);
  assert.ok(Math.abs(events[0].startTime - 1.5) < 0.3, `start ${events[0].startTime}`);
  assert.ok(Math.abs(events[1].startTime - 4.0) < 0.3);
  assert.equal(detectEventsInBuffer(noise(4, 0.005, 7), SR).length, 0);
});

test('matcher picks the right species', () => {
  const callA = () => sweep(0.6, 2500, 7000); // upward sweep
  const callB = () => trill(0.8, 4000, 12); // pulsed trill
  const refA = detectEventsInBuffer(mix(noise(2, 0.004, 2), callA(), 0.6), SR);
  const refB = detectEventsInBuffer(mix(noise(2, 0.004, 3), callB(), 0.6), SR);
  assert.equal(refA.length, 1);
  assert.ok(refB.length >= 1);
  const templates = [
    { id: 'a', speciesId: 'A', ...makeTemplate(refA[0]) },
    { id: 'b', speciesId: 'B', ...makeTemplate(refB[0]) },
  ];

  // Field recordings: noisier, slightly different tempo.
  const fieldA = detectEventsInBuffer(mix(noise(3, 0.01, 9), sweep(0.7, 2400, 7100, 0.2), 1), SR);
  const fieldB = detectEventsInBuffer(mix(noise(3, 0.01, 10), trill(0.9, 4100, 11, 0.2), 1), SR);
  const t0 = Date.now();
  const rankA = rankSpecies(prepareSegment(fieldA[0]), templates);
  const rankB = rankSpecies(prepareSegment(fieldB[0]), templates);
  assert.equal(rankA[0].speciesId, 'A');
  assert.equal(rankB[0].speciesId, 'B');
  assert.ok(rankA[0].score > 0.6, `A score ${rankA[0].score}`);
  assert.ok(rankA[0].score - rankA[1].score > 0.15);
  assert.ok(Date.now() - t0 < 2000);
});

test('triangulation recovers a known point', () => {
  const ref = { lat: 40.7, lon: 31.6 };
  const bird = fromLocal(ref, { x: 120, y: 340 });
  const observers = [
    fromLocal(ref, { x: 0, y: 0 }),
    fromLocal(ref, { x: 200, y: 0 }),
    fromLocal(ref, { x: -100, y: 150 }),
  ];
  const obs = observers.map((o) => ({ ...o, bearing: bearingDeg(o, bird) }));
  const r = triangulate(obs);
  assert.ok(r.ok);
  const err = Math.hypot((r.lat - bird.lat) * 111000, (r.lon - bird.lon) * 111000 * Math.cos((40.7 * Math.PI) / 180));
  assert.ok(err < 2, `error ${err} m`);
  assert.equal(r.warnings.length, 0);
  assert.equal(triangulate(obs.slice(0, 1)).ok, false);
});

test('wav encoder writes a valid header', () => {
  const buf = encodeWav(new Float32Array(100), 22050);
  const v = new DataView(buf);
  assert.equal(buf.byteLength, 244);
  assert.equal(v.getUint32(24, true), 22050);
});
