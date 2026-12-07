// Signal processing: FFT, mel filterbank and a streaming feature extractor.
// Everything here is plain JS with no browser dependencies so it can be unit tested in Node.

export const FEATURE_CONFIG = {
  frameSeconds: 0.023, // analysis window (~23 ms)
  hopSeconds: 0.0116, // hop between frames (~11.6 ms, ~86 frames/s)
  nMels: 40,
  fMin: 500, // most bird vocalisations sit between 0.5 and 10 kHz
  fMax: 10000,
};

export function nextPow2(n) {
  let p = 1;
  while (p < n) p <<= 1;
  return p;
}

// In-place iterative radix-2 FFT. re/im are Float32Array/Float64Array of equal power-of-two length.
export function fft(re, im) {
  const n = re.length;
  for (let i = 1, j = 0; i < n; i++) {
    let bit = n >> 1;
    for (; j & bit; bit >>= 1) j ^= bit;
    j ^= bit;
    if (i < j) {
      let t = re[i]; re[i] = re[j]; re[j] = t;
      t = im[i]; im[i] = im[j]; im[j] = t;
    }
  }
  for (let len = 2; len <= n; len <<= 1) {
    const ang = (-2 * Math.PI) / len;
    const wRe = Math.cos(ang);
    const wIm = Math.sin(ang);
    const half = len >> 1;
    for (let i = 0; i < n; i += len) {
      let cRe = 1;
      let cIm = 0;
      for (let k = 0; k < half; k++) {
        const a = i + k;
        const b = a + half;
        const xRe = re[b] * cRe - im[b] * cIm;
        const xIm = re[b] * cIm + im[b] * cRe;
        re[b] = re[a] - xRe;
        im[b] = im[a] - xIm;
        re[a] += xRe;
        im[a] += xIm;
        const nRe = cRe * wRe - cIm * wIm;
        cIm = cRe * wIm + cIm * wRe;
        cRe = nRe;
      }
    }
  }
}

export function hannWindow(n) {
  const w = new Float32Array(n);
  for (let i = 0; i < n; i++) w[i] = 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / (n - 1));
  return w;
}

const hzToMel = (f) => 2595 * Math.log10(1 + f / 700);
const melToHz = (m) => 700 * (10 ** (m / 2595) - 1);

// Triangular mel filters, stored sparsely as {start, weights}.
export function melFilterbank(sampleRate, nfft, nMels, fMin, fMax) {
  const top = Math.min(fMax, sampleRate / 2);
  const mMin = hzToMel(fMin);
  const mMax = hzToMel(top);
  const pts = [];
  for (let i = 0; i < nMels + 2; i++) pts.push(melToHz(mMin + ((mMax - mMin) * i) / (nMels + 1)));
  const binHz = sampleRate / nfft;
  const filters = [];
  for (let m = 0; m < nMels; m++) {
    const lo = pts[m];
    const mid = pts[m + 1];
    const hi = pts[m + 2];
    const start = Math.max(0, Math.floor(lo / binHz));
    const end = Math.min(nfft / 2, Math.ceil(hi / binHz));
    const weights = [];
    for (let k = start; k <= end; k++) {
      const f = k * binHz;
      let w = 0;
      if (f > lo && f <= mid) w = (f - lo) / (mid - lo);
      else if (f > mid && f < hi) w = (hi - f) / (hi - mid);
      weights.push(Math.max(0, w));
    }
    // Guarantee every filter touches at least one bin (narrow low filters at low resolution).
    if (!weights.some((w) => w > 0)) {
      const k = Math.min(nfft / 2, Math.round(mid / binHz));
      filters.push({ start: k, weights: Float32Array.of(1) });
    } else {
      filters.push({ start, weights: Float32Array.from(weights) });
    }
  }
  return filters;
}

// Streaming feature extractor. Push raw samples (any length), get frames back.
// Each frame: { mel: Float32Array(nMels) log-energies (dB), energyDb: band energy in dB, power: Float32Array spectrum }
export class FeatureExtractor {
  constructor(sampleRate, cfg = FEATURE_CONFIG) {
    this.sampleRate = sampleRate;
    this.cfg = cfg;
    this.winLen = Math.round(sampleRate * cfg.frameSeconds);
    this.nfft = nextPow2(this.winLen);
    this.hop = Math.max(1, Math.round(sampleRate * cfg.hopSeconds));
    this.window = hannWindow(this.winLen);
    this.filters = melFilterbank(sampleRate, this.nfft, cfg.nMels, cfg.fMin, cfg.fMax);
    this.buf = new Float32Array(this.winLen * 4);
    this.bufLen = 0;
    this.re = new Float64Array(this.nfft);
    this.im = new Float64Array(this.nfft);
    // Normalise so that a full-scale sine sits near 0 dB regardless of window length.
    this.scale = 4 / (this.winLen * this.winLen);
  }

  get framesPerSecond() {
    return this.sampleRate / this.hop;
  }

  reset() {
    this.bufLen = 0;
  }

  push(samples, out = []) {
    let offset = 0;
    while (offset < samples.length) {
      const room = this.buf.length - this.bufLen;
      const n = Math.min(room, samples.length - offset);
      this.buf.set(samples.subarray(offset, offset + n), this.bufLen);
      this.bufLen += n;
      offset += n;
      let start = 0;
      while (this.bufLen - start >= this.winLen) {
        out.push(this._frame(start));
        start += this.hop;
      }
      if (start > 0) {
        this.buf.copyWithin(0, start, this.bufLen);
        this.bufLen -= start;
      }
    }
    return out;
  }

  _frame(start) {
    const { re, im, window, winLen, nfft } = this;
    for (let i = 0; i < winLen; i++) re[i] = this.buf[start + i] * window[i];
    re.fill(0, winLen);
    im.fill(0);
    fft(re, im);
    const half = nfft / 2 + 1;
    const power = new Float32Array(half);
    for (let k = 0; k < half; k++) power[k] = (re[k] * re[k] + im[k] * im[k]) * this.scale;
    const mel = new Float32Array(this.filters.length);
    let band = 0;
    for (let m = 0; m < this.filters.length; m++) {
      const { start: s, weights } = this.filters[m];
      let acc = 0;
      for (let j = 0; j < weights.length; j++) acc += power[s + j] * weights[j];
      band += acc;
      mel[m] = 10 * Math.log10(acc + 1e-12);
    }
    return { mel, energyDb: 10 * Math.log10(band + 1e-12), power };
  }
}

// Convenience: compute all frames of a whole buffer.
export function computeFrames(samples, sampleRate) {
  const fx = new FeatureExtractor(sampleRate);
  return { frames: fx.push(samples), framesPerSecond: fx.framesPerSecond };
}

export function percentile(values, p) {
  if (!values.length) return 0;
  const s = Float64Array.from(values).sort();
  const idx = Math.min(s.length - 1, Math.max(0, Math.round((p / 100) * (s.length - 1))));
  return s[idx];
}

// Turn log-mel frames into noise-robust, unit-length vectors for matching.
// noiseFloor: optional Float32Array(nMels) in dB. If absent it is estimated from the segment.
// Returns { vectors: Float32Array[], active: boolean[] }.
export function normaliseForMatching(melFrames, noiseFloor = null, minDb = 3) {
  const nMels = melFrames[0]?.length ?? FEATURE_CONFIG.nMels;
  let floor = noiseFloor;
  if (!floor) {
    floor = new Float32Array(nMels);
    for (let m = 0; m < nMels; m++) floor[m] = percentile(melFrames.map((f) => f[m]), 20);
  }
  const vectors = [];
  const active = [];
  for (const f of melFrames) {
    const v = new Float32Array(nMels);
    let norm = 0;
    let peak = 0;
    for (let m = 0; m < nMels; m++) {
      const x = Math.max(0, f[m] - floor[m] - minDb);
      v[m] = x;
      norm += x * x;
      if (x > peak) peak = x;
    }
    norm = Math.sqrt(norm);
    const isActive = peak > 3; // at least a few dB above the floor somewhere
    if (isActive) for (let m = 0; m < nMels; m++) v[m] /= norm;
    vectors.push(v);
    active.push(isActive);
  }
  return { vectors, active };
}

// Encode mono float samples as a 16-bit PCM WAV Blob/ArrayBuffer.
export function encodeWav(samples, sampleRate) {
  const buffer = new ArrayBuffer(44 + samples.length * 2);
  const view = new DataView(buffer);
  const str = (o, s) => { for (let i = 0; i < s.length; i++) view.setUint8(o + i, s.charCodeAt(i)); };
  str(0, 'RIFF');
  view.setUint32(4, 36 + samples.length * 2, true);
  str(8, 'WAVE');
  str(12, 'fmt ');
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  str(36, 'data');
  view.setUint32(40, samples.length * 2, true);
  for (let i = 0; i < samples.length; i++) {
    const s = Math.max(-1, Math.min(1, samples[i]));
    view.setInt16(44 + i * 2, s < 0 ? s * 0x8000 : s * 0x7fff, true);
  }
  return buffer;
}
