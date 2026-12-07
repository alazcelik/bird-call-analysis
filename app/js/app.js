import { computeFrames, encodeWav } from './dsp.js';
import { EventDetector, detectEventsInBuffer } from './detector.js';
import { makeTemplate } from './matcher.js';
import { triangulate, toLocal, distanceM, bearingDeg } from './locate.js';
import { db, uid, requestPersistentStorage } from './store.js';
import { MicCapture, GpsTracker, Compass } from './sensors.js';

const $ = (s) => document.querySelector(s);
const esc = (s) => String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const fmtTime = (iso) => new Date(iso).toLocaleString([], { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' });
const fmtCoord = (lat, lon) => (Number.isFinite(lat) ? `${lat.toFixed(6)}, ${lon.toFixed(6)}` : 'no GPS');

const state = {
  species: new Map(),
  templates: [],
  settings: { sensitivity: 10, threshold: 0.7, saveUnmatched: false, alert: true },
  listening: false,
  locSpecies: null,
};

function toast(msg, ms = 2500) {
  const t = $('#toast');
  t.textContent = msg;
  t.classList.add('show');
  clearTimeout(toast._t);
  toast._t = setTimeout(() => t.classList.remove('show'), ms);
}

function download(name, data, type) {
  const blob = data instanceof Blob ? data : new Blob([data], { type });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = name;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 5000);
}

// ---------- Tabs ----------
document.querySelectorAll('nav button').forEach((b) =>
  b.addEventListener('click', () => {
    document.querySelectorAll('nav button').forEach((x) => x.classList.toggle('active', x === b));
    document.querySelectorAll('.tab').forEach((t) => t.classList.toggle('active', t.id === `tab-${b.dataset.tab}`));
    if (b.dataset.tab === 'detections') renderDetections();
    if (b.dataset.tab === 'locate') renderLocate();
    if (b.dataset.tab === 'help') renderStorageInfo();
  }),
);

// ---------- Sensors ----------
const gps = new GpsTracker((pos, err) => {
  const chip = $('#chip-gps');
  if (pos && !err) {
    chip.textContent = `GPS ±${Math.round(pos.accuracy)} m`;
    chip.className = `chip ${pos.accuracy <= 25 ? 'ok' : 'warn'}`;
  } else {
    chip.textContent = err ? 'GPS: waiting…' : 'GPS off';
    chip.className = 'chip warn';
  }
  updateNavigation();
});

const compass = new Compass((h, absolute) => {
  $('#heading').textContent = Math.round(h);
  $('#compass-needle').style.transform = `rotate(${-h}deg)`;
  $('#compass-info').textContent = absolute ? 'True heading (magnetic)' : 'Relative only – no north reference';
  $('#compass-info').className = absolute ? 'muted' : 'warn';
  updateNavigation();
});

// ---------- Matching worker ----------
const worker = new Worker(new URL('./match-worker.js', import.meta.url), { type: 'module' });
const pending = new Map();
worker.onmessage = (e) => {
  const cb = pending.get(e.data.id);
  pending.delete(e.data.id);
  cb?.(e.data);
};
function matchInWorker(event) {
  return new Promise((resolve) => {
    const id = uid();
    pending.set(id, resolve);
    worker.postMessage({ type: 'match', id, event: { melFrames: event.melFrames, noiseFloor: event.noiseFloor } });
  });
}
function syncTemplates() {
  worker.postMessage({ type: 'templates', templates: state.templates });
}

// ---------- Spectrogram ----------
const spec = {
  canvas: $('#spectrogram'),
  ctx: null,
  columns: [],
  lo: -100,
  maxHz: 11000,
};
function setupCanvas(c) {
  const dpr = Math.min(2, window.devicePixelRatio || 1);
  c.width = Math.round(c.clientWidth * dpr);
  c.height = Math.round(c.clientHeight * dpr);
}
function initSpectrogram() {
  setupCanvas(spec.canvas);
  spec.ctx = spec.canvas.getContext('2d');
  spec.ctx.fillStyle = '#000';
  spec.ctx.fillRect(0, 0, spec.canvas.width, spec.canvas.height);
}
function colour(v) {
  // v in [0,1] -> dark blue / green / yellow / white
  const r = Math.min(255, Math.max(0, 255 * (v * 2.2 - 1.1)));
  const g = Math.min(255, Math.max(0, 255 * (v * 1.6 - 0.15)));
  const b = Math.min(255, Math.max(0, 255 * (v < 0.4 ? v * 1.6 : 1.2 - v * 1.1)));
  return [r, g, b];
}
function drawSpectrogram() {
  const { ctx, canvas, columns } = spec;
  if (columns.length) {
    const w = canvas.width;
    const h = canvas.height;
    const n = Math.min(columns.length, w);
    const pxPerCol = Math.max(1, Math.round(w / 500));
    ctx.drawImage(canvas, -n * pxPerCol, 0);
    const img = ctx.createImageData(pxPerCol, h);
    for (let c = columns.length - n; c < columns.length; c++) {
      const { power, inEvent, sampleRate } = columns[c];
      const binHz = sampleRate / ((power.length - 1) * 2);
      const maxBin = Math.min(power.length - 1, Math.floor(spec.maxHz / binHz));
      for (let y = 0; y < h; y++) {
        const k = Math.round(((h - 1 - y) / (h - 1)) * maxBin);
        const db = 10 * Math.log10(power[k] + 1e-12);
        const v = Math.max(0, Math.min(1, (db - spec.lo) / 55));
        const [r, g, b] = colour(v);
        for (let x = 0; x < pxPerCol; x++) {
          const o = (y * pxPerCol + x) * 4;
          img.data[o] = r; img.data[o + 1] = g; img.data[o + 2] = b; img.data[o + 3] = 255;
        }
      }
      if (inEvent) for (let x = 0; x < pxPerCol; x++) { const o = x * 4; img.data[o] = 255; img.data[o + 1] = 80; img.data[o + 2] = 80; }
      ctx.putImageData(img, w - (columns.length - c) * pxPerCol, 0);
    }
    spec.columns = [];
  }
  if (state.listening) requestAnimationFrame(drawSpectrogram);
}

// ---------- Listening ----------
let mic = null;
let detector = null;
let eventCount = 0;
let audioCtxBeep = null;

function beep() {
  try {
    audioCtxBeep ||= new (window.AudioContext || window.webkitAudioContext)();
    const o = audioCtxBeep.createOscillator();
    const g = audioCtxBeep.createGain();
    o.frequency.value = 880;
    g.gain.value = 0.15;
    o.connect(g).connect(audioCtxBeep.destination);
    o.start();
    o.stop(audioCtxBeep.currentTime + 0.15);
  } catch { /* ignore */ }
}

let wakeLock = null;
async function keepAwake(on) {
  try {
    if (on && 'wakeLock' in navigator) wakeLock = await navigator.wakeLock.request('screen');
    else if (!on && wakeLock) { await wakeLock.release(); wakeLock = null; }
  } catch { /* not supported */ }
}

async function startListening() {
  initSpectrogram();
  mic = new MicCapture((samples) => {
    if (!detector) return;
    const events = detector.push(samples);
    for (const ev of events) handleEvent(ev);
  });
  try {
    await mic.start();
  } catch (e) {
    toast(`Microphone unavailable: ${e.message}`, 5000);
    mic = null;
    return;
  }
  detector = new EventDetector(mic.sampleRate, { onDb: state.settings.sensitivity });
  let levelAcc = 0;
  detector.onFrame = (fr, st) => {
    spec.columns.push({ power: fr.power, inEvent: st.inEvent, sampleRate: detector.sampleRate });
    if (spec.columns.length > 1500) spec.columns.splice(0, spec.columns.length - 1000);
    if (st.floorDb !== null) spec.lo += 0.02 * (st.floorDb - 25 - spec.lo);
    levelAcc = 0.8 * levelAcc + 0.2 * (fr.energyDb - (st.floorDb ?? fr.energyDb));
  };
  state.listening = true;
  gps.start();
  keepAwake(true);
  $('#btn-listen').textContent = '■ Stop';
  $('#btn-listen').classList.add('recording');
  requestAnimationFrame(drawSpectrogram);
  const tick = () => {
    if (!state.listening) return;
    $('#meter-bar').style.width = `${Math.max(0, Math.min(100, levelAcc * 3))}%`;
    const t = state.templates.length;
    $('#listen-status').textContent = `Listening @ ${mic.sampleRate} Hz · noise floor ${Math.round(detector.noiseFloorDb ?? 0)} dB · ${eventCount} sounds analysed` + (t ? '' : ' · ⚠ library empty – add species first');
    setTimeout(tick, 250);
  };
  tick();
}

async function stopListening() {
  state.listening = false;
  await mic?.stop();
  mic = null;
  detector = null;
  keepAwake(false);
  $('#btn-listen').textContent = '▶ Start listening';
  $('#btn-listen').classList.remove('recording');
  $('#meter-bar').style.width = '0';
  $('#listen-status').textContent = `Stopped. ${eventCount} sounds analysed this session.`;
}

$('#btn-listen').addEventListener('click', () => (state.listening ? stopListening() : startListening()));

async function handleEvent(ev) {
  eventCount++;
  const time = new Date().toISOString();
  const pos = gps.current();
  const heading = compass.heading;
  const { ranked } = await matchInWorker(ev);
  const top = ranked[0];
  const matched = top && top.score >= state.settings.threshold;
  if (!matched && !state.settings.saveUnmatched) return;
  const det = {
    id: uid(),
    time,
    speciesId: matched ? top.speciesId : null,
    score: top?.score ?? 0,
    candidates: ranked.slice(0, 3),
    lat: pos?.lat ?? null,
    lon: pos?.lon ?? null,
    accuracy: pos?.accuracy ?? null,
    heading: heading ?? null,
    duration: ev.duration,
    peakSnr: ev.peakSnr,
    sampleRate: ev.sampleRate,
    wav: encodeWav(ev.samples, ev.sampleRate),
    status: 'unreviewed',
  };
  await db.put('detections', det);
  if (matched) {
    const sp = state.species.get(det.speciesId);
    toast(`🐦 ${sp?.name ?? 'Target'} (${Math.round(det.score * 100)}%)`);
    if (state.settings.alert) {
      navigator.vibrate?.([120, 60, 120]);
      beep();
    }
  }
  prependRecent(det);
}

function prependRecent(det) {
  const ul = $('#recent');
  ul.prepend(detectionItem(det, { compact: true }));
  while (ul.children.length > 15) ul.lastChild.remove();
}

// ---------- Settings ----------
async function loadSettings() {
  state.settings = { ...state.settings, ...(await db.getSetting('settings', {})) };
  const s = state.settings;
  $('#set-sens').value = s.sensitivity;
  $('#set-thr').value = s.threshold;
  $('#set-unmatched').checked = s.saveUnmatched;
  $('#set-alert').checked = s.alert;
  updateSettingLabels();
}
function updateSettingLabels() {
  $('#lbl-sens').textContent = `(${state.settings.sensitivity} dB)`;
  $('#lbl-thr').textContent = `(${Math.round(state.settings.threshold * 100)}%)`;
}
function saveSettings() {
  const s = state.settings;
  s.sensitivity = Number($('#set-sens').value);
  s.threshold = Number($('#set-thr').value);
  s.saveUnmatched = $('#set-unmatched').checked;
  s.alert = $('#set-alert').checked;
  detector?.setSensitivity(s.sensitivity);
  updateSettingLabels();
  db.setSetting('settings', s);
}
['#set-sens', '#set-thr', '#set-unmatched', '#set-alert'].forEach((id) => $(id).addEventListener('input', saveSettings));

// ---------- Library ----------
async function loadLibrary() {
  state.species = new Map((await db.all('species')).map((s) => [s.id, s]));
  state.templates = await db.all('templates');
  syncTemplates();
  renderLibrary();
  renderSpeciesSelects();
}

function renderSpeciesSelects() {
  const opts = [...state.species.values()].map((s) => `<option value="${s.id}">${esc(s.name)}</option>`).join('');
  $('#det-filter').innerHTML = `<option value="">All detections</option>${opts}<option value="__unknown">Unrecognised</option>`;
  const loc = $('#loc-species');
  loc.innerHTML = opts || '<option value="">(add species first)</option>';
  if (state.locSpecies && state.species.has(state.locSpecies)) loc.value = state.locSpecies;
  state.locSpecies = loc.value || null;
}

function renderLibrary() {
  const ul = $('#species-list');
  ul.innerHTML = '';
  if (!state.species.size) {
    ul.innerHTML = '<li class="muted">No species yet. Add the birds you are looking for above.</li>';
    return;
  }
  for (const sp of state.species.values()) {
    const n = state.templates.filter((t) => t.speciesId === sp.id).length;
    const li = document.createElement('li');
    li.innerHTML = `
      <div class="head"><b>${esc(sp.name)}</b><span class="badge ${esc(sp.status)}">${esc(sp.status)}</span></div>
      <div class="muted"><i>${esc(sp.sci)}</i> · ${n} call template${n === 1 ? '' : 's'}${n ? '' : ' – <span class="warn">add recordings</span>'}</div>
      <div class="actions">
        <label class="button small">＋ Reference recordings<input type="file" accept="audio/*,.wav,.mp3,.m4a,.ogg,.flac" multiple hidden></label>
        <button class="small" data-act="clear">Clear templates</button>
        <button class="small danger" data-act="delete">Delete</button>
      </div>`;
    li.querySelector('input[type=file]').addEventListener('change', (e) => addReferenceFiles(sp.id, [...e.target.files]));
    li.querySelector('[data-act=clear]').addEventListener('click', async () => {
      if (!confirm(`Remove all templates of ${sp.name}?`)) return;
      await db.delBySpecies('templates', sp.id);
      await loadLibrary();
    });
    li.querySelector('[data-act=delete]').addEventListener('click', async () => {
      if (!confirm(`Delete ${sp.name} and its templates? Detections are kept.`)) return;
      await db.delBySpecies('templates', sp.id);
      await db.del('species', sp.id);
      await loadLibrary();
    });
    ul.appendChild(li);
  }
}

$('#form-species').addEventListener('submit', async (e) => {
  e.preventDefault();
  const f = new FormData(e.target);
  const sp = { id: uid(), name: f.get('name').trim(), sci: f.get('sci').trim(), status: f.get('status'), created: new Date().toISOString() };
  await db.put('species', sp);
  e.target.reset();
  await loadLibrary();
  toast(`Added ${sp.name}. Now add reference recordings.`);
});

async function decodeToMono(arrayBuffer) {
  const Ctx = window.AudioContext || window.webkitAudioContext;
  const ctx = new Ctx();
  try {
    const buf = await new Promise((res, rej) => {
      const p = ctx.decodeAudioData(arrayBuffer, res, rej);
      if (p?.then) p.then(res, rej);
    });
    const out = new Float32Array(buf.length);
    for (let c = 0; c < buf.numberOfChannels; c++) {
      const d = buf.getChannelData(c);
      for (let i = 0; i < d.length; i++) out[i] += d[i] / buf.numberOfChannels;
    }
    return { samples: out, sampleRate: buf.sampleRate };
  } finally {
    ctx.close?.();
  }
}

// Cut calls out of a reference recording and turn the strongest ones into templates.
function templatesFromAudio(samples, sampleRate, maxPerFile = 8) {
  let events = detectEventsInBuffer(samples, sampleRate, { onDb: 8 });
  if (!events.length) {
    // Very short / clean clip: use the whole thing.
    const { frames } = computeFrames(samples.subarray(0, Math.min(samples.length, sampleRate * 3)), sampleRate);
    if (frames.length < 5) return [];
    events = [{ melFrames: frames.map((f) => f.mel), noiseFloor: null, peakSnr: 0 }];
  }
  return events
    .sort((a, b) => b.peakSnr - a.peakSnr)
    .slice(0, maxPerFile)
    .map((ev) => makeTemplate(ev))
    .filter((t) => t.nFrames >= 5 && t.active.reduce((s, x) => s + x, 0) >= 4);
}

async function addReferenceFiles(speciesId, files) {
  let added = 0;
  for (const file of files) {
    toast(`Analysing ${file.name}…`, 10000);
    try {
      const { samples, sampleRate } = await decodeToMono(await file.arrayBuffer());
      for (const t of templatesFromAudio(samples, sampleRate)) {
        await db.put('templates', { id: uid(), speciesId, source: file.name, ...t });
        added++;
      }
    } catch (e) {
      toast(`Could not read ${file.name}: ${e.message ?? e}`, 4000);
    }
  }
  await loadLibrary();
  toast(added ? `Added ${added} call template${added === 1 ? '' : 's'}.` : 'No clear calls found in those files.', 3500);
}

async function useDetectionAsReference(det, speciesId) {
  const { samples, sampleRate } = await decodeToMono(det.wav.slice(0));
  const ts = templatesFromAudio(samples, sampleRate, 2);
  for (const t of ts) await db.put('templates', { id: uid(), speciesId, source: `detection ${det.time}`, ...t });
  await loadLibrary();
  toast(ts.length ? `Added ${ts.length} template(s) to ${state.species.get(speciesId)?.name}.` : 'Clip too faint to use.');
}

$('#btn-export-lib').addEventListener('click', async () => {
  const species = await db.all('species');
  const templates = (await db.all('templates')).map((t) => ({ ...t, data: Array.from(t.data, (x) => +x.toFixed(4)), active: Array.from(t.active) }));
  download(`bird-library-${new Date().toISOString().slice(0, 10)}.json`, JSON.stringify({ format: 'birdcall-library-v1', species, templates }), 'application/json');
});

$('#inp-import-lib').addEventListener('change', async (e) => {
  const file = e.target.files[0];
  if (!file) return;
  try {
    const lib = JSON.parse(await file.text());
    if (lib.format !== 'birdcall-library-v1') throw new Error('not a library file');
    for (const s of lib.species) await db.put('species', s);
    for (const t of lib.templates) await db.put('templates', { ...t, data: Float32Array.from(t.data), active: Uint8Array.from(t.active) });
    await loadLibrary();
    toast(`Imported ${lib.species.length} species, ${lib.templates.length} templates.`);
  } catch (err) {
    toast(`Import failed: ${err.message}`);
  }
  e.target.value = '';
});

// ---------- Detections ----------
function detectionItem(det, { compact = false } = {}) {
  const sp = det.speciesId ? state.species.get(det.speciesId) : null;
  const li = document.createElement('li');
  li.className = `${det.speciesId ? '' : 'unknown'} ${det.status}`;
  const alt = (det.candidates || [])
    .filter((c) => c.speciesId !== det.speciesId)
    .slice(0, 2)
    .map((c) => `${esc(state.species.get(c.speciesId)?.name ?? '?')} ${Math.round(c.score * 100)}%`)
    .join(', ');
  li.innerHTML = `
    <div class="head">
      <b>${sp ? esc(sp.name) : 'Unrecognised call'} ${sp ? `<span class="badge ${esc(sp.status)}">${esc(sp.status)}</span>` : ''}</b>
      <span class="score">${Math.round(det.score * 100)}%</span>
    </div>
    <div class="muted">${fmtTime(det.time)} · ${det.duration.toFixed(1)} s · ${fmtCoord(det.lat, det.lon)}${det.accuracy ? ` (±${Math.round(det.accuracy)} m)` : ''}</div>
    ${!compact && alt ? `<div class="muted">Also similar: ${alt}</div>` : ''}
    <div class="actions"></div>`;
  const actions = li.querySelector('.actions');
  const play = document.createElement('button');
  play.className = 'small';
  play.textContent = '▶ Play';
  play.addEventListener('click', () => {
    const a = document.createElement('audio');
    a.controls = true;
    a.src = URL.createObjectURL(new Blob([det.wav], { type: 'audio/wav' }));
    play.replaceWith(a);
    a.play();
  });
  actions.append(play);
  if (!compact) {
    const btn = (label, fn, cls = 'small') => {
      const b = document.createElement('button');
      b.className = cls;
      b.textContent = label;
      b.addEventListener('click', fn);
      actions.append(b);
    };
    btn(det.status === 'confirmed' ? '✓ Confirmed' : 'Confirm', async () => { det.status = det.status === 'confirmed' ? 'unreviewed' : 'confirmed'; await db.put('detections', det); renderDetections(); });
    btn(det.status === 'rejected' ? '✗ Rejected' : 'Reject', async () => { det.status = det.status === 'rejected' ? 'unreviewed' : 'rejected'; await db.put('detections', det); renderDetections(); });
    if (state.species.size) {
      const sel = document.createElement('select');
      sel.className = 'small';
      sel.innerHTML = `<option value="">Use as reference for…</option>${[...state.species.values()].map((s) => `<option value="${s.id}">${esc(s.name)}</option>`).join('')}`;
      sel.addEventListener('change', async () => {
        if (!sel.value) return;
        const spId = sel.value;
        if (!det.speciesId) { det.speciesId = spId; det.status = 'confirmed'; await db.put('detections', det); }
        await useDetectionAsReference(det, spId);
        renderDetections();
      });
      actions.append(sel);
    }
    btn('⬇ WAV', () => download(`${(sp?.name ?? 'unknown').replace(/\W+/g, '_')}_${det.time.replace(/[:.]/g, '-')}.wav`, det.wav, 'audio/wav'));
    btn('🗑', async () => { await db.del('detections', det.id); li.remove(); }, 'small danger');
  }
  return li;
}

async function filteredDetections() {
  const f = $('#det-filter').value;
  let all = await db.all('detections');
  if (f === '__unknown') all = all.filter((d) => !d.speciesId);
  else if (f) all = all.filter((d) => d.speciesId === f);
  return all.sort((a, b) => b.time.localeCompare(a.time));
}

async function renderDetections() {
  const list = await filteredDetections();
  const ul = $('#det-list');
  ul.innerHTML = '';
  const confirmed = list.filter((d) => d.status === 'confirmed').length;
  $('#det-summary').textContent = `${list.length} detection(s), ${confirmed} confirmed.`;
  list.slice(0, 200).forEach((d) => ul.appendChild(detectionItem(d)));
}
$('#det-filter').addEventListener('change', renderDetections);

function detRow(d) {
  const sp = d.speciesId ? state.species.get(d.speciesId) : null;
  return {
    time: d.time,
    species: sp?.name ?? '',
    scientific_name: sp?.sci ?? '',
    iucn_status: sp?.status ?? '',
    score: d.score.toFixed(3),
    status: d.status,
    lat: d.lat ?? '',
    lon: d.lon ?? '',
    gps_accuracy_m: d.accuracy ? Math.round(d.accuracy) : '',
    heading_deg: d.heading !== null && d.heading !== undefined ? Math.round(d.heading) : '',
    duration_s: d.duration.toFixed(2),
    peak_snr_db: d.peakSnr.toFixed(1),
  };
}

$('#btn-csv').addEventListener('click', async () => {
  const rows = (await filteredDetections()).map(detRow);
  if (!rows.length) return toast('Nothing to export.');
  const cols = Object.keys(rows[0]);
  const q = (v) => (/[",\n]/.test(String(v)) ? `"${String(v).replace(/"/g, '""')}"` : v);
  const csv = [cols.join(','), ...rows.map((r) => cols.map((c) => q(r[c])).join(','))].join('\n');
  download(`detections-${new Date().toISOString().slice(0, 10)}.csv`, csv, 'text/csv');
});

$('#btn-geojson').addEventListener('click', async () => {
  const feats = (await filteredDetections())
    .filter((d) => d.lat !== null)
    .map((d) => ({ type: 'Feature', geometry: { type: 'Point', coordinates: [d.lon, d.lat] }, properties: detRow(d) }));
  if (!feats.length) return toast('No detections with GPS position.');
  download(`detections-${new Date().toISOString().slice(0, 10)}.geojson`, JSON.stringify({ type: 'FeatureCollection', features: feats }, null, 1), 'application/geo+json');
});

$('#btn-clear-det').addEventListener('click', async () => {
  if (!confirm('Delete ALL detections and audio clips? Export first if you need them.')) return;
  await db.clear('detections');
  $('#recent').innerHTML = '';
  renderDetections();
});

// ---------- Locate ----------
let lastFix = null;

$('#loc-species').addEventListener('change', (e) => { state.locSpecies = e.target.value; renderLocate(); });

$('#btn-compass').addEventListener('click', async () => {
  gps.start();
  const ok = await compass.start().catch(() => false);
  if (!ok) toast('Compass not available – type bearings manually (use a hand compass).', 4000);
  else $('#btn-compass').textContent = 'Compass on';
});

async function addBearing(bearing, source) {
  if (!state.locSpecies) return toast('Add a species first.');
  gps.start();
  const pos = gps.current(15000);
  if (!pos) return toast('Waiting for GPS fix… try again in a moment.');
  await db.put('bearings', {
    id: uid(), speciesId: state.locSpecies, time: new Date().toISOString(),
    lat: pos.lat, lon: pos.lon, accuracy: pos.accuracy, bearing, source,
  });
  toast(`Bearing ${Math.round(bearing)}° saved.`);
  renderLocate();
}

$('#btn-bearing').addEventListener('click', async () => {
  if (!compass.active) await compass.start().catch(() => false);
  if (compass.heading === null) return toast('No compass reading. Enable compass or type the bearing.');
  if (!compass.absolute) toast('Warning: compass has no north reference on this device.', 4000);
  addBearing(compass.heading, compass.absolute ? 'compass' : 'compass-relative');
});

$('#btn-manual-bearing').addEventListener('click', () => {
  const v = Number($('#manual-bearing').value);
  if (!Number.isFinite(v) || v < 0 || v >= 360 || $('#manual-bearing').value === '') return toast('Enter 0–359°.');
  addBearing(v, 'manual');
  $('#manual-bearing').value = '';
});

async function renderLocate() {
  gps.start();
  const sid = state.locSpecies;
  const bearings = sid ? (await db.bySpecies('bearings', sid)).sort((a, b) => a.time.localeCompare(b.time)) : [];
  const dets = sid ? (await db.bySpecies('detections', sid)).filter((d) => d.lat !== null && d.status !== 'rejected') : [];
  const ul = $('#bearing-list');
  ul.innerHTML = '';
  bearings.forEach((b, i) => {
    const li = document.createElement('li');
    li.innerHTML = `<div class="head"><b>#${i + 1} → ${Math.round(b.bearing)}°</b><button class="small danger">🗑</button></div>
      <div class="muted">${fmtTime(b.time)} · ${fmtCoord(b.lat, b.lon)} ±${Math.round(b.accuracy)} m · ${esc(b.source)}</div>`;
    li.querySelector('button').addEventListener('click', async () => { await db.del('bearings', b.id); renderLocate(); });
    ul.appendChild(li);
  });

  const fix = triangulate(bearings);
  lastFix = fix.ok ? fix : null;
  const res = $('#loc-result');
  if (!bearings.length) {
    res.innerHTML = `<span class="muted">No bearings yet for this species.${dets.length ? ` ${dets.length} detection(s) with GPS are plotted.` : ''}</span>`;
  } else if (!fix.ok) {
    res.innerHTML = `<span class="warn">${esc(fix.reason)}</span>`;
  } else {
    res.innerHTML = `
      <div><b>Estimated position</b></div>
      <div class="big-num" style="font-size:1.3rem">${fix.lat.toFixed(6)}, ${fix.lon.toFixed(6)}</div>
      <div class="muted">Spread of bearing lines: ±${Math.round(fix.rmsM)} m · baseline ${Math.round(fix.baselineM)} m · ${bearings.length} bearings</div>
      ${fix.warnings.map((w) => `<div class="warn">⚠ ${esc(w)}</div>`).join('')}
      <div id="nav-info" class="big-num" style="font-size:1.2rem;margin-top:8px"></div>
      <div class="row"><button id="btn-copy-fix" class="small">Copy coordinates</button><button id="btn-save-fix" class="small">Save as GeoJSON</button></div>`;
    $('#btn-copy-fix').addEventListener('click', () => navigator.clipboard?.writeText(`${fix.lat.toFixed(6)}, ${fix.lon.toFixed(6)}`).then(() => toast('Copied.')));
    $('#btn-save-fix').addEventListener('click', () => {
      const sp = state.species.get(sid);
      const gj = {
        type: 'FeatureCollection',
        features: [
          { type: 'Feature', geometry: { type: 'Point', coordinates: [fix.lon, fix.lat] }, properties: { kind: 'estimated_bird_position', species: sp?.name, rms_m: Math.round(fix.rmsM), n_bearings: bearings.length, time: new Date().toISOString() } },
          ...bearings.map((b) => ({ type: 'Feature', geometry: { type: 'Point', coordinates: [b.lon, b.lat] }, properties: { kind: 'observer', bearing_deg: b.bearing, time: b.time } })),
        ],
      };
      download(`fix-${(sp?.name ?? 'bird').replace(/\W+/g, '_')}.geojson`, JSON.stringify(gj, null, 1), 'application/geo+json');
    });
    updateNavigation();
  }
  drawPlot(bearings, dets, fix.ok ? fix : null);
}

// Live "walk to the bird" guidance from current GPS + compass.
function updateNavigation() {
  const el = document.getElementById('nav-info');
  if (!el || !lastFix) return;
  const pos = gps.current();
  if (!pos) { el.textContent = 'Waiting for GPS to guide you…'; return; }
  const d = distanceM(pos, lastFix);
  const brg = bearingDeg(pos, lastFix);
  let turn = '';
  if (compass.heading !== null && compass.absolute) {
    const rel = ((brg - compass.heading + 540) % 360) - 180;
    turn = Math.abs(rel) < 10 ? ' · straight ahead ⬆' : rel > 0 ? ` · turn right ${Math.round(rel)}° ↱` : ` · turn left ${Math.round(-rel)}° ↰`;
  }
  el.textContent = `${d < 1000 ? `${Math.round(d)} m` : `${(d / 1000).toFixed(2)} km`} at ${Math.round(brg)}°${turn}`;
}

function drawPlot(bearings, dets, fix) {
  const c = $('#loc-plot');
  setupCanvas(c);
  const ctx = c.getContext('2d');
  const W = c.width;
  const H = c.height;
  ctx.fillStyle = '#0b130e';
  ctx.fillRect(0, 0, W, H);
  const pts = [...bearings, ...dets];
  const me = gps.current();
  if (me) pts.push(me);
  if (fix) pts.push(fix);
  if (!pts.length) {
    ctx.fillStyle = '#9bb3a3';
    ctx.font = `${14 * (W / c.clientWidth)}px system-ui`;
    ctx.fillText('Bearings, detections and the estimate appear here.', 12, H / 2);
    return;
  }
  const ref = { lat: pts.reduce((s, p) => s + p.lat, 0) / pts.length, lon: pts.reduce((s, p) => s + p.lon, 0) / pts.length };
  const loc = pts.map((p) => toLocal(ref, p));
  const span = Math.max(50, ...loc.map((p) => Math.max(Math.abs(p.x), Math.abs(p.y)))) * 1.25;
  const scale = Math.min(W, H) / 2 / span;
  const X = (p) => W / 2 + p.x * scale;
  const Y = (p) => H / 2 - p.y * scale;
  const k = W / c.clientWidth;

  // Scale bar
  const nice = [10, 20, 50, 100, 200, 500, 1000, 2000, 5000].find((m) => m * scale > W / 6) ?? 5000;
  ctx.strokeStyle = '#9bb3a3';
  ctx.fillStyle = '#9bb3a3';
  ctx.lineWidth = 2 * k;
  ctx.beginPath(); ctx.moveTo(10 * k, H - 12 * k); ctx.lineTo(10 * k + nice * scale, H - 12 * k); ctx.stroke();
  ctx.font = `${11 * k}px system-ui`;
  ctx.fillText(nice >= 1000 ? `${nice / 1000} km` : `${nice} m`, 10 * k, H - 18 * k);
  ctx.fillText('N ↑', W - 30 * k, H - 12 * k);

  // Detections
  ctx.fillStyle = '#fbbf24';
  dets.forEach((d) => { const p = toLocal(ref, d); ctx.beginPath(); ctx.arc(X(p), Y(p), 3 * k, 0, 7); ctx.fill(); });

  // Bearing rays
  bearings.forEach((b) => {
    const p = toLocal(ref, b);
    const r = (b.bearing * Math.PI) / 180;
    const L = span * 3;
    ctx.strokeStyle = '#4ade80aa';
    ctx.lineWidth = 1.5 * k;
    ctx.beginPath();
    ctx.moveTo(X(p), Y(p));
    ctx.lineTo(X({ x: p.x + Math.sin(r) * L }), Y({ y: p.y + Math.cos(r) * L }));
    ctx.stroke();
    ctx.fillStyle = '#4ade80';
    ctx.beginPath(); ctx.arc(X(p), Y(p), 5 * k, 0, 7); ctx.fill();
  });

  if (me) {
    const p = toLocal(ref, me);
    ctx.strokeStyle = '#60a5fa';
    ctx.lineWidth = 2 * k;
    ctx.beginPath(); ctx.arc(X(p), Y(p), 7 * k, 0, 7); ctx.stroke();
  }
  if (fix) {
    const p = toLocal(ref, fix);
    ctx.strokeStyle = '#f87171';
    ctx.fillStyle = '#f8717133';
    ctx.lineWidth = 2 * k;
    ctx.beginPath(); ctx.arc(X(p), Y(p), Math.max(8 * k, fix.rmsM * scale), 0, 7); ctx.fill(); ctx.stroke();
    ctx.fillStyle = '#f87171';
    ctx.font = `bold ${16 * k}px system-ui`;
    ctx.fillText('🐦', X(p) - 8 * k, Y(p) + 6 * k);
  }
  ctx.fillStyle = '#9bb3a3';
  ctx.font = `${11 * k}px system-ui`;
  ctx.fillText('blue: you · green: bearings · yellow: detections · red: estimate', 10 * k, 16 * k);
}

// ---------- Offline / storage ----------
async function renderStorageInfo() {
  if (!navigator.storage?.estimate) return;
  const { usage, quota } = await navigator.storage.estimate();
  const persisted = await navigator.storage.persisted?.();
  $('#storage-info').textContent = `Storage used: ${(usage / 1e6).toFixed(1)} MB of ${(quota / 1e6).toFixed(0)} MB${persisted ? ' (protected from automatic cleanup)' : ''}.`;
}

async function registerSW() {
  const chip = $('#chip-offline');
  if (!('serviceWorker' in navigator)) {
    chip.textContent = 'no offline support';
    chip.className = 'chip warn';
    return;
  }
  try {
    await navigator.serviceWorker.register('sw.js');
    await navigator.serviceWorker.ready;
    chip.textContent = 'works offline';
    chip.className = 'chip ok';
  } catch {
    chip.textContent = 'offline cache failed';
    chip.className = 'chip warn';
  }
}

window.addEventListener('resize', () => { if (!state.listening) initSpectrogram(); });

(async function init() {
  initSpectrogram();
  await loadSettings();
  await loadLibrary();
  registerSW();
  requestPersistentStorage();
  const recent = (await db.all('detections')).sort((a, b) => a.time.localeCompare(b.time)).slice(-10);
  recent.forEach(prependRecent);
})();
