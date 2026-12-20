"""Field log: SQLite database of encounters ("captures") plus 16-bit WAV clips."""
import datetime as dt
import sqlite3
import threading
import time
import wave
from pathlib import Path

import numpy as np

from .models import SR

SCHEMA = """
CREATE TABLE IF NOT EXISTS encounters (
  id INTEGER PRIMARY KEY,
  species_ix INTEGER, scientific TEXT, common TEXT, grp TEXT, iucn TEXT,
  first_ts REAL, last_ts REAL, detections INTEGER, confidence REAL,
  possible INTEGER, geo_prob REAL, unusual INTEGER, clip TEXT,
  perch_prob REAL, perch_top TEXT, verdict TEXT,
  call_type TEXT, call_type_prob REAL, alarm_prob REAL,
  alerted INTEGER DEFAULT 0
);
CREATE INDEX IF NOT EXISTS enc_time ON encounters(first_ts);
"""
# columns added after the first version: (name, type)
MIGRATIONS = [("kind", "TEXT DEFAULT 'species'"), ("watch", "INTEGER DEFAULT 0")]
THREATENED = ("CR", "EN", "VU", "EW")
EVENT_COLS = ("id, kind, scientific, common, grp, iucn, first_ts, last_ts, detections, confidence, possible,"
              " unusual, geo_prob, verdict, perch_top, call_type, call_type_prob, watch, alerted, clip")


class Store:
    def __init__(self, data_dir: Path):
        self.dir = Path(data_dir)
        (self.dir / "clips").mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(self.dir / "birdbox.sqlite", check_same_thread=False)
        self.db.executescript(SCHEMA)
        have = {r[1] for r in self.db.execute("PRAGMA table_info(encounters)")}
        for name, kind in MIGRATIONS:
            if name not in have:
                self.db.execute(f"ALTER TABLE encounters ADD COLUMN {name} {kind}")
        self.db.commit()
        self.lock = threading.Lock()
        self.on_change = None  # callback(entry_id), e.g. to push the capture to a connected phone

    def _changed(self, entry_id):
        if self.on_change:
            try:
                self.on_change(entry_id)
            except Exception as e:  # never let a phone problem stop the recording
                print("on_change failed:", repr(e), flush=True)

    def create(self, hit, t, kind="species", watch=False) -> int:
        s = hit.species
        with self.lock:
            cur = self.db.execute(
                "INSERT INTO encounters (species_ix, scientific, common, grp, iucn, first_ts, last_ts, detections,"
                " confidence, possible, geo_prob, unusual, kind, watch) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                (s.ix, s.scientific, s.common, s.group, s.iucn, t, t, 1, hit.confidence,
                 int(hit.possible), hit.geo_prob, int(hit.unusual), kind, int(watch)),
            )
            self.db.commit()
            entry_id = cur.lastrowid
        self._changed(entry_id)
        return entry_id

    def extend(self, entry_id, hit, t):
        with self.lock:
            self.db.execute(
                "UPDATE encounters SET last_ts=?, detections=detections+1,"
                " confidence=MAX(confidence, ?), possible=CASE WHEN ? >= confidence THEN ? ELSE possible END"
                " WHERE id=?",
                (t, hit.confidence, hit.confidence, int(hit.possible), entry_id),
            )
            self.db.commit()
        self._changed(entry_id)

    def update(self, entry_id, **cols):
        if not cols:
            return
        with self.lock:
            keys = ", ".join(f"{k}=?" for k in cols)
            self.db.execute(f"UPDATE encounters SET {keys} WHERE id=?", (*cols.values(), entry_id))
            self.db.commit()
        self._changed(entry_id)

    def save_clip(self, entry_id, species, audio: np.ndarray) -> str:
        label = species.scientific.replace(" ", "_") or "unknown"
        name = time.strftime("%Y%m%d-%H%M%S") + f"_{entry_id}_{label}.wav"
        path = self.dir / "clips" / name
        pcm = (np.clip(audio, -1, 1) * 32767).round().astype("<i2")
        with wave.open(str(path), "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(SR)
            w.writeframes(pcm.tobytes())
        self.update(entry_id, clip=str(path))
        return str(path)

    # --- reading, for the phone and the screen ---------------------------------------------------
    @staticmethod
    def _event(row):
        (i, kind, sci, common, grp, iucn, t0, t1, n, conf, possible, unusual, geo, verdict, top, call, call_p,
         watch, alerted, clip) = row
        from .media import wav_seconds
        has_clip = bool(clip) and Path(clip).exists()
        return {
            "id": i, "kind": kind or "species", "scientific": sci or "", "common": common or "", "group": grp or "",
            "iucn": iucn if iucn and iucn != "NE" else "", "first_ts": t0, "last_ts": t1, "detections": n,
            "confidence": round(conf or 0, 3), "possible": bool(possible), "unusual": bool(unusual),
            "geo_prob": None if geo is None else round(geo, 4), "verdict": verdict or "", "perch_top": top or "",
            "call_type": call or "", "call_type_prob": None if call_p is None else round(call_p, 3),
            "watch": bool(watch), "alerted": bool(alerted),
            "clip": has_clip, "clip_s": wav_seconds(clip) if has_clip else 0.0,
        }

    def event(self, entry_id):
        with self.lock:
            row = self.db.execute(f"SELECT {EVENT_COLS} FROM encounters WHERE id=?", (entry_id,)).fetchone()
        return self._event(row) if row else None

    def events(self, after_id=0, limit=100):
        with self.lock:
            rows = self.db.execute(f"SELECT {EVENT_COLS} FROM encounters WHERE id > ? ORDER BY id LIMIT ?",
                                   (after_id, limit + 1)).fetchall()
        return [self._event(r) for r in rows[:limit]], len(rows) > limit

    def clip_path(self, entry_id):
        with self.lock:
            row = self.db.execute("SELECT clip FROM encounters WHERE id=?", (entry_id,)).fetchone()
        return Path(row[0]) if row and row[0] and Path(row[0]).exists() else None

    def counts(self, start_ts, end_ts):
        with self.lock:
            c, sp, thr, unk = self.db.execute(
                "SELECT COUNT(*), COUNT(DISTINCT CASE WHEN kind='species' THEN species_ix END),"
                f" COUNT(DISTINCT CASE WHEN kind='species' AND iucn IN {THREATENED} THEN species_ix END),"
                " SUM(kind='unknown') FROM encounters WHERE first_ts >= ? AND first_ts < ?",
                (start_ts, end_ts)).fetchone()
            total = self.db.execute("SELECT COUNT(*) FROM encounters").fetchone()[0]
        return {"captures": c, "species": sp, "threatened": thr, "unknown": unk or 0}, total

    def summary(self, day: dt.date):
        t0 = dt.datetime.combine(day, dt.time()).timestamp()
        with self.lock:
            rows = self.db.execute(
                "SELECT kind, scientific, common, grp, iucn, first_ts, confidence, call_type FROM encounters"
                " WHERE first_ts >= ? AND first_ts < ?", (t0, t0 + 86400)).fetchall()
        species, calls, unknown = {}, {}, 0
        for kind, sci, common, grp, iucn, ts, conf, call in rows:
            if kind == "unknown":
                unknown += 1
                continue
            s = species.setdefault(sci, {"scientific": sci, "common": common, "group": grp,
                                         "iucn": iucn if iucn != "NE" else "", "captures": 0, "best": 0.0,
                                         "hours": [0] * 24})
            s["captures"] += 1
            s["best"] = round(max(s["best"], conf or 0), 3)
            s["hours"][dt.datetime.fromtimestamp(ts).hour] += 1
            if call and call != "uncertain":
                calls[call] = calls.get(call, 0) + 1
        out = sorted(species.values(), key=lambda s: (-s["captures"], s["common"]))
        return {"day": day.isoformat(), "species": out, "call_types": calls, "unknown": unknown}

    def day_summary(self, start_ts, end_ts):
        with self.lock:
            return self.db.execute(
                "SELECT COUNT(DISTINCT species_ix), COUNT(DISTINCT CASE WHEN iucn IN ('CR','EN','VU','EW') THEN species_ix END),"
                " COUNT(*) FROM encounters WHERE first_ts >= ? AND first_ts < ? AND grp != 'noise'",
                (start_ts, end_ts),
            ).fetchone()
