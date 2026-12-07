// Streaming acoustic event detector.
// Tracks an adaptive noise floor and cuts out segments where band energy (0.5–10 kHz)
// rises clearly above it. Each segment is a candidate bird vocalisation.

import { FeatureExtractor } from './dsp.js';

export class EventDetector {
  constructor(sampleRate, opts = {}) {
    this.fx = new FeatureExtractor(sampleRate);
    this.sampleRate = sampleRate;
    this.fps = this.fx.framesPerSecond;
    this.hop = this.fx.hop;
    this.opts = {
      onDb: 10, // dB above noise floor that starts an event (lower = more sensitive)
      minSeconds: 0.08,
      maxSeconds: 6,
      gapSeconds: 0.35, // silence that ends an event
      padSeconds: 0.15, // context kept before/after
      ...opts,
    };
    this.historySeconds = this.opts.maxSeconds + 3;
    this.history = new Float32Array(Math.ceil(this.historySeconds * sampleRate));
    this.totalSamples = 0; // absolute count of samples pushed
    this.frameIndex = 0; // absolute frame counter
    this.recentFrames = []; // {idx, mel, energyDb} for pre-roll
    this.floorDb = null;
    this.bandFloor = null;
    this.warmup = Math.round(this.fps * 0.5);
    this.event = null;
    this.aboveRun = 0;
    this.onFrame = null; // optional callback(frame, state) for visualisation
  }

  setSensitivity(onDb) {
    this.opts.onDb = onDb;
  }

  get noiseFloorDb() {
    return this.floorDb;
  }

  push(samples) {
    // Keep a rolling copy of the raw audio so we can extract the clip later.
    const h = this.history;
    for (let i = 0; i < samples.length; i++) h[(this.totalSamples + i) % h.length] = samples[i];
    this.totalSamples += samples.length;

    const frames = this.fx.push(samples);
    const events = [];
    for (const fr of frames) {
      const ev = this._processFrame(fr);
      if (ev) events.push(ev);
    }
    return events;
  }

  // Force out any event in progress (e.g. at end of a file).
  flush() {
    if (this.event && this.event.activeFrames >= this.opts.minSeconds * this.fps) return this._finish();
    this.event = null;
    return null;
  }

  _updateFloor(fr) {
    if (this.floorDb === null) {
      this.floorDb = fr.energyDb;
      this.bandFloor = Float32Array.from(fr.mel);
      return;
    }
    // Fast attack downwards, slow release upwards: tracks background, ignores calls.
    const warm = this.frameIndex < this.warmup;
    const up = warm ? 0.2 : 0.004;
    const down = warm ? 0.2 : 0.05;
    const a = fr.energyDb < this.floorDb ? down : up;
    this.floorDb += a * (fr.energyDb - this.floorDb);
    for (let m = 0; m < fr.mel.length; m++) {
      const b = fr.mel[m] < this.bandFloor[m] ? down : up;
      this.bandFloor[m] += b * (fr.mel[m] - this.bandFloor[m]);
    }
  }

  _processFrame(fr) {
    const idx = this.frameIndex++;
    const item = { idx, mel: fr.mel, energyDb: fr.energyDb };
    const padFrames = Math.round(this.opts.padSeconds * this.fps);
    this.recentFrames.push(item);
    if (this.recentFrames.length > padFrames + 4) this.recentFrames.shift();

    if (this.floorDb === null || idx < this.warmup) {
      this._updateFloor(fr);
      if (this.onFrame) this.onFrame(fr, { floorDb: this.floorDb, inEvent: false });
      return null;
    }

    const snr = fr.energyDb - this.floorDb;
    const above = snr > this.opts.onDb;
    let result = null;

    if (!this.event) {
      this.aboveRun = above ? this.aboveRun + 1 : 0;
      if (this.aboveRun >= 3) {
        const pre = this.recentFrames.slice(-(this.aboveRun + padFrames));
        this.event = {
          frames: pre.slice(),
          firstIdx: pre[0].idx,
          activeFrames: this.aboveRun,
          belowRun: 0,
          peakSnr: snr,
          floorSnapshot: Float32Array.from(this.bandFloor),
          floorDb: this.floorDb,
        };
        this.aboveRun = 0;
      } else {
        this._updateFloor(fr);
      }
    } else {
      const ev = this.event;
      ev.frames.push(item);
      ev.peakSnr = Math.max(ev.peakSnr, snr);
      if (snr > this.opts.onDb - 4) {
        ev.activeFrames++;
        ev.belowRun = 0;
      } else {
        ev.belowRun++;
      }
      const lengthS = ev.frames.length / this.fps;
      if (ev.belowRun >= this.opts.gapSeconds * this.fps || lengthS >= this.opts.maxSeconds) {
        // Trim trailing silence down to the pad length.
        const trim = Math.max(0, ev.belowRun - padFrames);
        if (trim) ev.frames.splice(ev.frames.length - trim, trim);
        result = ev.activeFrames >= this.opts.minSeconds * this.fps ? this._finish() : null;
        this.event = null;
      }
    }
    if (this.onFrame) this.onFrame(fr, { floorDb: this.floorDb, inEvent: !!this.event });
    return result;
  }

  _finish() {
    const ev = this.event;
    this.event = null;
    const firstIdx = ev.frames[0].idx;
    const lastIdx = ev.frames[ev.frames.length - 1].idx;
    const startSample = firstIdx * this.hop;
    const endSample = lastIdx * this.hop + this.fx.winLen;
    const h = this.history;
    const oldest = Math.max(0, this.totalSamples - h.length);
    const s0 = Math.max(startSample, oldest);
    const s1 = Math.min(endSample, this.totalSamples);
    const samples = new Float32Array(Math.max(0, s1 - s0));
    for (let i = 0; i < samples.length; i++) samples[i] = h[(s0 + i) % h.length];
    return {
      startTime: s0 / this.sampleRate,
      endTime: s1 / this.sampleRate,
      duration: (s1 - s0) / this.sampleRate,
      samples,
      sampleRate: this.sampleRate,
      melFrames: ev.frames.map((f) => f.mel),
      noiseFloor: ev.floorSnapshot,
      peakSnr: ev.peakSnr,
    };
  }
}

// Run the detector over a whole buffer (e.g. a reference recording) and return all events.
export function detectEventsInBuffer(samples, sampleRate, opts = {}) {
  const det = new EventDetector(sampleRate, opts);
  const events = [];
  const chunk = 4096;
  for (let i = 0; i < samples.length; i += chunk) {
    events.push(...det.push(samples.subarray(i, Math.min(samples.length, i + chunk))));
  }
  const last = det.flush();
  if (last) events.push(last);
  return events;
}
