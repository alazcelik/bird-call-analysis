"""Field log: SQLite database of encounters plus 16-bit WAV clips (stdlib only)."""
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


class Store:
    def __init__(self, data_dir: Path):
        self.dir = Path(data_dir)
        (self.dir / "clips").mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(self.dir / "birdbox.sqlite", check_same_thread=False)
        self.db.executescript(SCHEMA)
        self.lock = threading.Lock()

    def create(self, hit, t) -> int:
        s = hit.species
        with self.lock:
            cur = self.db.execute(
                "INSERT INTO encounters (species_ix, scientific, common, grp, iucn, first_ts, last_ts, detections,"
                " confidence, possible, geo_prob, unusual) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                (s.ix, s.scientific, s.common, s.group, s.iucn, t, t, 1, hit.confidence,
                 int(hit.possible), hit.geo_prob, int(hit.unusual)),
            )
            self.db.commit()
            return cur.lastrowid

    def extend(self, entry_id, hit, t):
        with self.lock:
            self.db.execute(
                "UPDATE encounters SET last_ts=?, detections=detections+1,"
                " confidence=MAX(confidence, ?), possible=CASE WHEN ? >= confidence THEN ? ELSE possible END"
                " WHERE id=?",
                (t, hit.confidence, hit.confidence, int(hit.possible), entry_id),
            )
            self.db.commit()

    def update(self, entry_id, **cols):
        if not cols:
            return
        with self.lock:
            keys = ", ".join(f"{k}=?" for k in cols)
            self.db.execute(f"UPDATE encounters SET {keys} WHERE id=?", (*cols.values(), entry_id))
            self.db.commit()

    def save_clip(self, entry_id, species, audio: np.ndarray) -> str:
        name = time.strftime("%Y%m%d-%H%M%S") + f"_{entry_id}_{species.scientific.replace(' ', '_')}.wav"
        path = self.dir / "clips" / name
        pcm = (np.clip(audio, -1, 1) * 32767).round().astype("<i2")
        with wave.open(str(path), "wb") as w:
            w.setnchannels(1)
            w.setsampwidth(2)
            w.setframerate(SR)
            w.writeframes(pcm.tobytes())
        self.update(entry_id, clip=str(path))
        return str(path)

    def day_summary(self, start_ts, end_ts):
        with self.lock:
            return self.db.execute(
                "SELECT COUNT(DISTINCT species_ix), COUNT(DISTINCT CASE WHEN iucn IN ('CR','EN','VU','EW') THEN species_ix END),"
                " COUNT(*) FROM encounters WHERE first_ts >= ? AND first_ts < ? AND grp != 'noise'",
                (start_ts, end_ts),
            ).fetchone()
