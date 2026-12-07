// Locating a calling bird by triangulating compass bearings taken from different positions.
// Pure math, no browser APIs.

const R = 6371008.8; // mean Earth radius (m)
const rad = (d) => (d * Math.PI) / 180;
const deg = (r) => (r * 180) / Math.PI;

// Local tangent-plane projection around a reference point (accurate to a few km).
export function toLocal(ref, p) {
  const x = rad(p.lon - ref.lon) * R * Math.cos(rad(ref.lat));
  const y = rad(p.lat - ref.lat) * R;
  return { x, y }; // x = east, y = north (metres)
}

export function fromLocal(ref, { x, y }) {
  return {
    lat: ref.lat + deg(y / R),
    lon: ref.lon + deg(x / (R * Math.cos(rad(ref.lat)))),
  };
}

export function distanceM(a, b) {
  const dLat = rad(b.lat - a.lat);
  const dLon = rad(b.lon - a.lon);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.sin(dLon / 2) ** 2;
  return 2 * R * Math.asin(Math.sqrt(h));
}

export function bearingDeg(a, b) {
  const y = Math.sin(rad(b.lon - a.lon)) * Math.cos(rad(b.lat));
  const x = Math.cos(rad(a.lat)) * Math.sin(rad(b.lat)) - Math.sin(rad(a.lat)) * Math.cos(rad(b.lat)) * Math.cos(rad(b.lon - a.lon));
  return (deg(Math.atan2(y, x)) + 360) % 360;
}

// observations: [{lat, lon, bearing (deg, clockwise from true north), weight?}]
// Least-squares point minimising the squared perpendicular distance to every bearing line.
export function triangulate(observations) {
  const obs = observations.filter((o) => Number.isFinite(o.lat) && Number.isFinite(o.lon) && Number.isFinite(o.bearing));
  if (obs.length < 2) return { ok: false, reason: 'Need at least two bearings from different positions.' };
  const ref = {
    lat: obs.reduce((s, o) => s + o.lat, 0) / obs.length,
    lon: obs.reduce((s, o) => s + o.lon, 0) / obs.length,
  };
  let a11 = 0, a12 = 0, a22 = 0, b1 = 0, b2 = 0;
  const lines = obs.map((o) => {
    const p = toLocal(ref, o);
    const d = { x: Math.sin(rad(o.bearing)), y: Math.cos(rad(o.bearing)) };
    const w = o.weight ?? 1;
    // Projector onto the line normal: I - d d^T
    const m11 = 1 - d.x * d.x;
    const m12 = -d.x * d.y;
    const m22 = 1 - d.y * d.y;
    a11 += w * m11; a12 += w * m12; a22 += w * m22;
    b1 += w * (m11 * p.x + m12 * p.y);
    b2 += w * (m12 * p.x + m22 * p.y);
    return { p, d };
  });
  const det = a11 * a22 - a12 * a12;
  // Spread of observer positions; tiny baseline => unreliable.
  const baseline = Math.max(...lines.map((l) => Math.hypot(l.p.x, l.p.y))) * 2;
  if (Math.abs(det) < 1e-3) return { ok: false, reason: 'Bearings are (nearly) parallel. Move sideways and take another bearing.' };
  const x = (a22 * b1 - a12 * b2) / det;
  const y = (a11 * b2 - a12 * b1) / det;
  const residuals = lines.map(({ p, d }) => {
    const vx = x - p.x;
    const vy = y - p.y;
    const along = vx * d.x + vy * d.y;
    const perp = Math.abs(vx * d.y - vy * d.x);
    return { along, perp };
  });
  const rms = Math.sqrt(residuals.reduce((s, r) => s + r.perp * r.perp, 0) / residuals.length);
  const behind = residuals.filter((r) => r.along < 0).length;
  const est = fromLocal(ref, { x, y });
  const distances = obs.map((o) => distanceM(o, est));
  const warnings = [];
  if (behind) warnings.push(`${behind} bearing(s) point away from the estimate — check them.`);
  if (baseline < 10) warnings.push('Observer positions are very close together; spread out (>20 m) for a better fix.');
  if (Math.max(...distances) > 3000) warnings.push('Estimate is far away (>3 km); bearings may be inaccurate.');
  return {
    ok: true,
    lat: est.lat,
    lon: est.lon,
    rmsM: rms,
    baselineM: baseline,
    distances,
    warnings,
    ref,
    local: { x, y, lines },
  };
}
