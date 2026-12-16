"""Tests for the pure logic (no models, no hardware): python3 -m unittest discover -s tests"""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

import numpy as np  # noqa: E402

from birdbox.audio import Ring  # noqa: E402
from birdbox.catalog import Catalog, Species  # noqa: E402
from birdbox.config import Config  # noqa: E402
from birdbox.engine import AlertGate, EncounterMerger, evaluate  # noqa: E402
from birdbox.link import frame, parse  # noqa: E402
from birdbox.models import birdnet_week, is_silent  # noqa: E402

SPECIES = [
    Species(0, "Fringilla coelebs", "Eurasian Chaffinch", "comcha", "bird", 0, "LC"),
    Species(1, "Geronticus eremita", "Northern Bald Ibis", "waldra1", "bird", 1, "EN"),
    Species(2, "Canis lupus", "Gray Wolf", "#2", "mammal", 2, "LC"),
    Species(3, "Homo sapiens", "Human", "#3", "human", -1, "NE"),
    Species(4, "Gun", "Gun", "#4", "noise", -1, "NE"),
    Species(5, "Music", "Music", "#5", "noise", -1, "NE"),
]
CAT = Catalog(SPECIES)


def scores(**kw):
    s = np.zeros(len(SPECIES), np.float32)
    names = {"chaffinch": 0, "ibis": 1, "wolf": 2, "human": 3, "gun": 4, "music": 5}
    for k, v in kw.items():
        s[names[k]] = v
    return s


class EngineTest(unittest.TestCase):
    def setUp(self):
        self.cfg = Config()

    def ixs(self, hits):
        return [h.species.ix for h in hits]

    def test_threshold(self):
        hits, _ = evaluate(scores(chaffinch=0.55), None, CAT, self.cfg)
        self.assertEqual(self.ixs(hits), [0])
        hits, _ = evaluate(scores(chaffinch=0.45), None, CAT, self.cfg)
        self.assertEqual(hits, [])

    def test_threatened_boost_marks_possible(self):
        hits, _ = evaluate(scores(ibis=0.35), None, CAT, self.cfg)
        self.assertEqual(self.ixs(hits), [1])
        self.assertTrue(hits[0].possible)
        self.cfg.threatened_boost = False
        self.assertEqual(evaluate(scores(ibis=0.35), None, CAT, self.cfg)[0], [])

    def test_other_animals_on_by_default_and_switchable(self):
        self.assertEqual(self.ixs(evaluate(scores(wolf=0.8), None, CAT, self.cfg)[0]), [2])
        self.cfg.include_other_animals = False
        self.assertEqual(evaluate(scores(wolf=0.8), None, CAT, self.cfg)[0], [])

    def test_human_voice_is_flag_not_hit(self):
        hits, human = evaluate(scores(human=0.9, chaffinch=0.7), None, CAT, self.cfg)
        self.assertTrue(human)
        self.assertEqual(self.ixs(hits), [0])

    def test_noise_and_threat_sounds(self):
        self.cfg.log_noise = False
        hits, _ = evaluate(scores(gun=0.8, music=0.8), None, CAT, self.cfg)
        self.assertEqual(self.ixs(hits), [4])  # gunshots still pass

    def test_location_filter(self):
        expected = np.array([0.5, 0.001, 0.5], np.float32)
        hits, _ = evaluate(scores(ibis=0.8), expected, CAT, self.cfg)
        self.assertTrue(hits[0].unusual)
        self.cfg.location_filter = "hide"
        self.assertEqual(evaluate(scores(ibis=0.8), expected, CAT, self.cfg)[0], [])
        self.cfg.location_filter = "off"
        self.assertFalse(evaluate(scores(ibis=0.8), expected, CAT, self.cfg)[0][0].unusual)

    def test_sorted_by_confidence(self):
        hits, _ = evaluate(scores(chaffinch=0.6, ibis=0.9), None, CAT, self.cfg)
        self.assertEqual(self.ixs(hits), [1, 0])


class MergerTest(unittest.TestCase):
    def test_merges_within_gap(self):
        m = EncounterMerger(30)
        h = evaluate(scores(chaffinch=0.7), None, CAT, Config())[0][0]
        self.assertEqual(m.on_hit(h, 0)[0], "create")
        m.created(0, 11)
        self.assertEqual(m.on_hit(h, 20)[:2], ("extend", 11))
        self.assertEqual(m.on_hit(h, 45)[:2], ("extend", 11))   # gap counts from the last detection
        self.assertEqual(m.on_hit(h, 100)[0], "create")


class AlertGateTest(unittest.TestCase):
    def test_who_gets_alerts_and_repeat_limit(self):
        g = AlertGate("Canis lupus", repeat_s=600)
        self.assertFalse(g.allow(SPECIES[0], 0))   # common bird: no alert
        self.assertTrue(g.allow(SPECIES[1], 0))    # endangered
        self.assertFalse(g.allow(SPECIES[1], 300)) # repeat suppressed
        self.assertTrue(g.allow(SPECIES[1], 700))
        self.assertTrue(g.allow(SPECIES[2], 0))    # watch list
        self.assertTrue(g.allow(SPECIES[4], 0))    # gunshot


class LinkTest(unittest.TestCase):
    def test_frame_roundtrip_and_size(self):
        line = frame("D", 1797452109, "waldra1", 69, "EN", "UL", "alarm")
        self.assertLess(len(line), 60)
        self.assertEqual(parse(line), ["D", "1797452109", "waldra1", "69", "EN", "UL", "alarm"])

    def test_damaged_line_rejected(self):
        line = frame("T", 1, "Gun", 80)
        self.assertIsNone(parse(line.replace("Gun", "Gum")))


class RingTest(unittest.TestCase):
    def test_wraps_and_indexes_absolutely(self):
        r = Ring(seconds=1)  # 32000 samples
        r.write(np.arange(30000, dtype=np.float32))
        r.write(np.arange(30000, 40000, dtype=np.float32))
        got = r.get(39990, 40000)
        np.testing.assert_array_equal(got, np.arange(39990, 40000, dtype=np.float32))
        self.assertEqual(r.get(0, 10).size, 0)  # overwritten


class MiscTest(unittest.TestCase):
    def test_week_and_silence(self):
        import datetime as dt
        self.assertEqual(birdnet_week(dt.date(2026, 1, 1)), 1)
        self.assertEqual(birdnet_week(dt.date(2026, 12, 31)), 48)
        self.assertTrue(is_silent(np.zeros(100)))
        self.assertFalse(is_silent(np.r_[np.zeros(99), 0.01]))

    def test_config_file(self):
        import tempfile
        with tempfile.NamedTemporaryFile("w", suffix=".ini", delete=False) as f:
            f.write("[a]\nthreshold = 0.6\nverify = no\nlocation_filter = hide\n")
        c = Config.load(f.name)
        os.unlink(f.name)
        self.assertEqual((c.threshold, c.verify, c.location_filter), (0.6, False, "hide"))


if __name__ == "__main__":
    unittest.main()
