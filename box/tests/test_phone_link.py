"""Tests for the phone link, settings, captures store, microphone detection and the screen.
No models or hardware needed:  python3 -m unittest discover -s tests"""
import base64
import io
import json
import socket
import sqlite3
import sys
import tempfile
import threading
import time
import unittest
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from birdbox.audio import usb_microphones  # noqa: E402
from birdbox.catalog import Species  # noqa: E402
from birdbox.config import Config  # noqa: E402
from birdbox.engine import Hit  # noqa: E402
from birdbox.main import UNKNOWN, UnknownTrigger  # noqa: E402
from birdbox.server import Hub, serve_tcp  # noqa: E402
from birdbox.state import State  # noqa: E402
from birdbox.store import Store  # noqa: E402

IBIS = Species(1, "Geronticus eremita", "Northern Bald Ibis", "waldra1", "bird", 1, "EN")
TIT = Species(2, "Parus major", "Great Tit", "gretit1", "bird", 2, "LC")
GUN = Species(3, "Gun", "Gun", "#3", "noise", -1, "NE")


def make(tmp):
    cfg = Config()
    cfg.data_dir = Path(tmp)
    cfg.bluetooth = False
    state = State(cfg)
    store = Store(cfg.data_dir)
    return cfg, state, store


class StateTest(unittest.TestCase):
    def test_code_and_settings_persist(self):
        with tempfile.TemporaryDirectory() as tmp:
            cfg, state, _ = make(tmp)
            self.assertRegex(state.code, r"^\d{4}$")
            state.apply({"threshold": 0.4, "watch_list": ["Canis lupus"], "latitude": 39.9, "longitude": 32.8,
                         "paused": True})
            cfg2, state2, _ = make(tmp)
            self.assertEqual(state2.code, state.code)
            self.assertEqual(cfg2.threshold, 0.4)
            self.assertEqual(state2.watch(), ["Canis lupus"])
            self.assertEqual((cfg2.latitude, state2.location_source), (39.9, "phone"))
            self.assertTrue(state2.paused)

    def test_rejects_bad_settings(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, state, _ = make(tmp)
            for bad in ({"threshold": 2}, {"threshold": "x"}, {"paused": "yes"}, {"latitude": 1},
                        {"latitude": 99, "longitude": 0}, {"watch_list": "Canis lupus"}):
                with self.assertRaises(ValueError, msg=bad):
                    state.apply(bad)


class StoreTest(unittest.TestCase):
    def test_events_paging_kinds_and_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            _, _, store = make(tmp)
            t = time.time()
            a = store.create(Hit(IBIS, 0.7, False, 0.0, True), t, watch=False)
            store.extend(a, Hit(IBIS, 0.8, False, 0.0, True), t + 5)
            store.create(Hit(GUN, 0.9, False, None, False), t + 10, kind="threat")
            store.create(Hit(UNKNOWN, 0.0, False, None, False), t + 20, kind="unknown")
            store.save_clip(a, IBIS, np.zeros(32000, np.float32))
            evs, more = store.events(0, 2)
            self.assertEqual([e["kind"] for e in evs], ["species", "threat"])
            self.assertTrue(more)
            self.assertEqual(evs[0]["confidence"], 0.8)
            self.assertEqual(evs[0]["detections"], 2)
            self.assertEqual(evs[0]["iucn"], "EN")
            self.assertTrue(evs[0]["clip"])
            self.assertEqual(evs[0]["clip_s"], 1.0)
            evs, more = store.events(evs[-1]["id"])
            self.assertEqual([e["common"] for e in evs], ["Unidentified sound"])
            self.assertFalse(more)
            today, total = store.counts(t - 3600, t + 3600)
            self.assertEqual(today, {"captures": 3, "species": 1, "threatened": 1, "unknown": 1})
            self.assertEqual(total, 3)
            import datetime as dt
            s = store.summary(dt.date.fromtimestamp(t))
            self.assertEqual(s["unknown"], 1)
            self.assertEqual(sum(s["species"][0]["hours"]), 1)

    def test_old_database_is_upgraded(self):
        with tempfile.TemporaryDirectory() as tmp:
            db = sqlite3.connect(Path(tmp) / "birdbox.sqlite")
            db.execute("CREATE TABLE encounters (id INTEGER PRIMARY KEY, species_ix INTEGER, scientific TEXT,"
                       " common TEXT, grp TEXT, iucn TEXT, first_ts REAL, last_ts REAL, detections INTEGER,"
                       " confidence REAL, possible INTEGER, geo_prob REAL, unusual INTEGER, clip TEXT,"
                       " perch_prob REAL, perch_top TEXT, verdict TEXT, call_type TEXT, call_type_prob REAL,"
                       " alarm_prob REAL, alerted INTEGER DEFAULT 0)")
            db.execute("INSERT INTO encounters (common, first_ts) VALUES ('Old', 1)")
            db.commit()
            db.close()
            evs, _ = Store(Path(tmp)).events()
            self.assertEqual((evs[0]["common"], evs[0]["kind"]), ("Old", "species"))


class UnknownTriggerTest(unittest.TestCase):
    def test_loud_unrecognised_sound_triggers_with_limits(self):
        cfg = Config()
        cfg.merge_gap_s, cfg.unknown_max_per_hour = 30, 2
        u = UnknownTrigger(cfg)
        for i in range(60):
            self.assertFalse(u.check(-70, i, False))
        self.assertFalse(u.check(-30, 60, True))      # recognised: not unknown
        self.assertTrue(u.check(-30, 61, False))
        self.assertFalse(u.check(-30, 70, False))     # too soon after the last one
        self.assertTrue(u.check(-30, 100, False))
        self.assertFalse(u.check(-30, 200, False))    # hourly limit
        cfg.unknown_sounds = False
        self.assertFalse(u.check(-30, 5000, False))


class MicrophoneTest(unittest.TestCase):
    def test_finds_usb_receiver(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp) / "cards"
            p.write_text(" 0 [Headphones     ]: bcm2835_headpho - bcm2835 Headphones\n"
                         "                      bcm2835 Headphones\n"
                         " 1 [MINI           ]: USB-Audio - DJI MIC MINI\n"
                         "                      DJI DJI MIC MINI at usb-0000:01:00.0-1.3, full speed\n")
            self.assertEqual(usb_microphones(p), [("MINI", "DJI MIC MINI")])


class ProtocolTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.cfg, self.state, self.store = make(self.tmp.name)
        self.hub = Hub(self.cfg, self.state, self.store)
        self.srv = serve_tcp(self.hub, 0, "127.0.0.1")
        port = self.srv.getsockname()[1]
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=10)
        self.f = self.sock.makefile("rwb")
        self.n = 0
        self.pushes = []

    def tearDown(self):
        self.sock.close()
        self.srv.close()
        self.tmp.cleanup()

    def req(self, cmd, **kw):
        self.n += 1
        self.f.write((json.dumps({"id": self.n, "cmd": cmd, **kw}) + "\n").encode())
        self.f.flush()
        while True:
            m = json.loads(self.f.readline())
            if "push" in m:
                self.pushes.append(m)
                continue
            self.assertEqual(m["id"], self.n)
            return m

    def test_session(self):
        self.assertEqual(self.req("status")["error"], "need_hello")
        self.assertEqual(self.req("hello", code="nope")["error"], "bad_code")
        r = self.req("hello", code=self.state.code, client="test", version=1)
        self.assertTrue(r["ok"])
        self.assertEqual(r["box"]["protocol"], 1)
        self.assertIn("today", r["status"])

        t = time.time()
        a = self.store.create(Hit(IBIS, 0.7, False, 0.0, True), t)
        self.store.save_clip(a, IBIS, (np.random.default_rng(0).standard_normal(64000) * 0.05).astype(np.float32))
        self.store.create(Hit(TIT, 0.9, False, 0.5, False), t + 1)
        evs = self.req("events", after_id=0)["events"]
        self.assertEqual([e["common"] for e in evs], ["Northern Bald Ibis", "Great Tit"])
        self.assertTrue(any(p["push"] == "event" and p["event"]["common"] == "Great Tit" for p in self.pushes))

        th = self.req("thumb", capture=a)
        self.assertEqual(th["format"], "jpeg")
        self.assertEqual(base64.b64decode(th["image"])[:2], b"\xff\xd8")
        data, off = b"", 0
        while True:
            c = self.req("clip", capture=a, offset=off, size=4000)
            chunk = base64.b64decode(c["data"])
            data += chunk
            off += len(chunk)
            if off >= c["total"]:
                break
        self.assertEqual(len(data), c["total"])
        self.assertEqual(data[:4], b"\x1a\x45\xdf\xa3")  # WebM
        self.assertEqual(self.req("thumb", capture=999)["error"], "not_found")
        self.assertEqual(self.req("clip")["error"], "bad_args")

        st = self.req("set", paused=True, latitude=39.86, longitude=32.8, threshold=0.4)["status"]
        self.assertTrue(st["paused"])
        self.assertEqual(st["location_source"], "phone")
        self.assertEqual(st["settings"]["threshold"], 0.4)
        self.assertEqual(self.req("set", threshold=3)["error"], "bad_args")
        self.assertEqual(self.req("fly")["error"], "unknown_cmd")
        s = self.req("summary")
        self.assertEqual(len(s["species"]), 2)


class ScreenTest(unittest.TestCase):
    def test_dashboard_renders(self):
        try:
            import PIL  # noqa: F401
        except ImportError:
            self.skipTest("Pillow not installed")
        from birdbox.display import Dashboard
        with tempfile.TemporaryDirectory() as tmp:
            cfg, state, store = make(tmp)
            out = Path(tmp) / "screen.png"
            dash = Dashboard(cfg, state, store, out)
            state.mic_ok = True
            for i in range(200):
                state.spectrum.append(np.full(192, i % 255, np.uint8))
            ev = store.event(store.create(Hit(IBIS, 0.7, False, 0.0, True), time.time()))
            state.recent.append(ev)
            img = dash.render()
            self.assertEqual(img.size, (480, 320))
            state.alert_text, state.alert_detail, state.alert_until = "Northern Bald Ibis", "Endangered", time.time() + 5
            dash.render()


if __name__ == "__main__":
    unittest.main()
