"""Detection rules (ported from the phone app's DetectionEngine) and encounter merging.
Pure logic, no models or hardware: covered by tests/test_engine.py."""
from dataclasses import dataclass

HUMAN_VOICE = 0.3
BOOST = 0.6  # threatened species are logged from 60 % of the threshold, flagged "possible"


@dataclass
class Hit:
    species: object          # catalog.Species
    confidence: float
    possible: bool           # only the lowered threatened-species threshold was met
    geo_prob: float          # None without a geo-model
    unusual: bool            # not expected at this place and week


def threshold_for(species, cfg) -> float:
    return cfg.threshold * BOOST if (cfg.threatened_boost and species.threatened) else cfg.threshold


def evaluate(scores, expected, catalog, cfg, expected_min=0.03):
    """Returns (hits sorted by confidence, human_voice_heard)."""
    human = False
    hits = []
    floor = cfg.threshold * BOOST
    n = min(len(scores), len(catalog))
    for ix in range(n):
        score = float(scores[ix])
        if ix == catalog.human_ix:
            human = human or score >= HUMAN_VOICE
            continue
        if score < floor:
            continue
        sp = catalog[ix]
        if sp.group == "human":
            continue
        if sp.group in ("amphibian", "insect", "mammal") and not cfg.include_other_animals:
            continue
        if sp.group == "noise" and not (cfg.log_noise or sp.threat_sound):
            continue
        if score < threshold_for(sp, cfg):
            continue
        geo = None
        if expected is not None and 0 <= sp.geo_ix < len(expected):
            geo = float(expected[sp.geo_ix])
        unusual = geo is not None and geo < expected_min
        if cfg.location_filter == "off":
            unusual = False
        elif cfg.location_filter == "hide" and unusual:
            continue
        hits.append(Hit(sp, score, possible=score < cfg.threshold, geo_prob=geo, unusual=unusual))
    hits.sort(key=lambda h: -h.confidence)
    return hits, human


class EncounterMerger:
    """Repeated detections of one species less than gap_s apart become one encounter."""

    def __init__(self, gap_s=30.0):
        self.gap = gap_s
        self.open = {}  # species ix -> [entry_id, last_t, best]

    def on_hit(self, hit, t):
        """Returns ("create", None) or ("extend", entry_id, improved)."""
        o = self.open.get(hit.species.ix)
        if o and t - o[1] <= self.gap and o[0] is not None:
            o[1] = t
            improved = hit.confidence > o[2]
            if improved:
                o[2] = hit.confidence
            return ("extend", o[0], improved)
        self.open[hit.species.ix] = [None, t, hit.confidence]
        return ("create", None, True)

    def created(self, species_ix, entry_id):
        if species_ix in self.open:
            self.open[species_ix][0] = entry_id


class AlertGate:
    """Decides which encounters go out over the radio, and stops repeats."""

    def __init__(self, watch, repeat_s):
        self.watch = {w.strip() for w in watch.split(",") if w.strip()}
        self.repeat = repeat_s
        self.last = {}

    def wants(self, species) -> bool:
        return species.threatened or species.threat_sound or species.scientific in self.watch

    def allow(self, species, t) -> bool:
        if not self.wants(species):
            return False
        prev = self.last.get(species.ix)
        if prev is not None and t - prev < self.repeat:
            return False
        self.last[species.ix] = t
        return True
