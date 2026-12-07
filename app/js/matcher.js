// Template matching of detected sounds against reference calls of target species.
// Uses subsequence dynamic time warping (DTW) on noise-normalised log-mel spectra,
// so a template can match anywhere inside a detected segment and tolerate tempo changes.

import { normaliseForMatching, FEATURE_CONFIG } from './dsp.js';

// Build a compact template from a detected event (reference recording).
export function makeTemplate(event, maxSeconds = 3, fps = 1 / FEATURE_CONFIG.hopSeconds) {
  const { vectors, active } = normaliseForMatching(event.melFrames, event.noiseFloor);
  // Trim inactive frames at both ends.
  let a = 0;
  let b = vectors.length - 1;
  while (a < b && !active[a]) a++;
  while (b > a && !active[b]) b--;
  const maxFrames = Math.round(maxSeconds * fps);
  if (b - a + 1 > maxFrames) b = a + maxFrames - 1;
  const n = b - a + 1;
  const nMels = vectors[0].length;
  const data = new Float32Array(n * nMels);
  const act = new Uint8Array(n);
  for (let i = 0; i < n; i++) {
    data.set(vectors[a + i], i * nMels);
    act[i] = active[a + i] ? 1 : 0;
  }
  return { nFrames: n, nMels, data, active: act, duration: n / fps };
}

export function prepareSegment(event) {
  const { vectors, active } = normaliseForMatching(event.melFrames, event.noiseFloor);
  const nMels = vectors[0]?.length ?? FEATURE_CONFIG.nMels;
  const data = new Float32Array(vectors.length * nMels);
  vectors.forEach((v, i) => data.set(v, i * nMels));
  return { nFrames: vectors.length, nMels, data, active: Uint8Array.from(active, (x) => (x ? 1 : 0)) };
}

function frameCost(t, ti, s, sj, nMels) {
  const ta = t.active[ti];
  const sa = s.active[sj];
  if (!ta && !sa) return 0;
  if (!ta || !sa) return 1;
  let dot = 0;
  const to = ti * nMels;
  const so = sj * nMels;
  for (let m = 0; m < nMels; m++) dot += t.data[to + m] * s.data[so + m];
  return 1 - dot;
}

// Subsequence DTW. Returns similarity in [0,1] (1 = identical) and the matched span.
export function matchTemplate(template, segment) {
  const n = template.nFrames;
  const m = segment.nFrames;
  if (!n || !m) return { score: 0 };
  const nMels = template.nMels;
  // If the segment is much shorter than the template it cannot contain it.
  if (m < n * 0.5) return { score: 0 };
  const band = Math.max(4, Math.round(n * 0.5)); // limit warping to +-50% tempo
  let prevC = new Float32Array(m).fill(Infinity);
  let prevL = new Float32Array(m);
  let prevS = new Int32Array(m);
  let curC = new Float32Array(m);
  let curL = new Float32Array(m);
  let curS = new Int32Array(m);
  for (let j = 0; j < m; j++) {
    prevC[j] = frameCost(template, 0, segment, j, nMels);
    prevL[j] = 1;
    prevS[j] = j;
  }
  for (let i = 1; i < n; i++) {
    curC.fill(Infinity);
    for (let j = 0; j < m; j++) {
      // Disallow paths whose span already deviates too far from diagonal.
      let bestC = Infinity;
      let bestL = 0;
      let bestS = 0;
      const cands = [
        j > 0 ? [prevC[j - 1], prevL[j - 1], prevS[j - 1]] : null, // diagonal
        [prevC[j], prevL[j], prevS[j]], // template advances, segment stays
        j > 0 ? [curC[j - 1], curL[j - 1], curS[j - 1]] : null, // segment advances
      ];
      for (const c of cands) {
        if (!c || c[0] === Infinity) continue;
        if (c[0] / c[1] < (bestL ? bestC / bestL : Infinity)) {
          bestC = c[0];
          bestL = c[1];
          bestS = c[2];
        }
      }
      if (bestC === Infinity) continue;
      if (Math.abs(j - bestS - i) > band) continue;
      curC[j] = bestC + frameCost(template, i, segment, j, nMels);
      curL[j] = bestL + 1;
      curS[j] = bestS;
    }
    [prevC, curC] = [curC, prevC];
    [prevL, curL] = [curL, prevL];
    [prevS, curS] = [curS, prevS];
  }
  let best = Infinity;
  let bestJ = -1;
  for (let j = 0; j < m; j++) {
    if (prevC[j] === Infinity) continue;
    const avg = prevC[j] / prevL[j];
    if (avg < best) {
      best = avg;
      bestJ = j;
    }
  }
  if (bestJ < 0) return { score: 0 };
  return { score: Math.max(0, 1 - best), startFrame: prevS[bestJ], endFrame: bestJ };
}

// Compare a segment with every species' templates. Returns ranked list [{speciesId, score}].
export function rankSpecies(segment, templates) {
  const bySpecies = new Map();
  for (const t of templates) {
    const { score } = matchTemplate(t, segment);
    const prev = bySpecies.get(t.speciesId);
    if (!prev || score > prev.score) bySpecies.set(t.speciesId, { speciesId: t.speciesId, score, templateId: t.id });
  }
  return [...bySpecies.values()].sort((a, b) => b.score - a.score);
}
