// Runs species matching off the main thread so the UI stays smooth.
import { prepareSegment, rankSpecies } from './matcher.js';

let templates = [];

self.onmessage = (e) => {
  const msg = e.data;
  if (msg.type === 'templates') {
    templates = msg.templates;
  } else if (msg.type === 'match') {
    const t0 = performance.now();
    const segment = prepareSegment(msg.event);
    const ranked = templates.length ? rankSpecies(segment, templates) : [];
    self.postMessage({ type: 'result', id: msg.id, ranked, ms: performance.now() - t0 });
  }
};
