"""The listening loop.

    python3 -m birdbox.main --config /etc/birdbox.ini

Every hop (1 s) the newest 3 s are classified by BirdNET. New encounters are stored at once;
a moment later, when the post-roll audio has arrived, a worker thread saves the clip, asks
Perch for a second opinion and the call type, and sends a radio alert if the species matters.
"""
import argparse
import datetime as dt
import queue
import signal
import threading
import time

import numpy as np

from . import __version__
from .audio import Ring, Source
from .catalog import Catalog
from .config import Config
from .engine import AlertGate, EncounterMerger, evaluate
from .link import Link
from .models import BIRDNET_WINDOW, EXPECTED_MIN, PERCH_WINDOW, SR, BirdNet, CallType, Perch, birdnet_week, is_silent
from .store import Store


class Finisher(threading.Thread):
    """Saves clips, runs Perch and sends alerts off the real-time path."""

    def __init__(self, cfg, store, link, gate, perch, calltype):
        super().__init__(daemon=True)
        self.cfg, self.store, self.link, self.gate = cfg, store, link, gate
        self.perch, self.calltype = perch, calltype
        self.jobs = queue.Queue()

    def run(self):
        while True:
            job = self.jobs.get()
            if job is None:
                break
            try:
                self.finish(**job)
            except Exception as e:
                print("finish failed:", repr(e), flush=True)
            self.jobs.task_done()

    def finish(self, entry_id, hit, t, clip, focus, human):
        sp = hit.species
        cols, flags, call = {}, "", ""
        if self.cfg.save_clips and not (self.cfg.skip_human_clips and human) and len(clip):
            self.store.save_clip(entry_id, sp, clip)
        run_perch = self.perch is not None and sp.animal and (
            self.cfg.verify_all or sp.threatened or hit.unusual or self.gate.wants(sp))
        if run_perch:
            emb, prob = self.perch.run(focus)
            top = np.argsort(-prob)[:5]
            cols["perch_top"] = ", ".join(f"{self.perch.labels[i]} {prob[i]:.2f}" for i in top[:3])
            i = self.perch.index.get(sp.scientific)
            if i is None:
                verdict = "n/a"
            else:
                cols["perch_prob"] = round(float(prob[i]), 3)
                verdict = "confirmed" if i == top[0] else "likely" if (i in top or prob[i] >= 0.1) else "disputed"
            cols["verdict"] = verdict
            flags += {"confirmed": "C", "likely": "L", "disputed": "X"}.get(verdict, "")
            if self.calltype is not None and sp.group == "bird" and (
                    self.cfg.calltype_all_species or self.calltype.knows(sp.scientific)):
                ct = self.calltype.predict(emb, sp.scientific)
                best = max(ct, key=ct.get)
                call = best if ct[best] >= self.cfg.calltype_min_prob else "uncertain"
                cols.update(call_type=call, call_type_prob=ct[best], alarm_prob=ct.get("alarm"))
        self.store.update(entry_id, **cols)

        if sp.threat_sound:
            if self.gate.allow(sp, t):
                self.link.threat_sound(t, sp, hit.confidence)
                self.store.update(entry_id, alerted=1)
        elif self.gate.allow(sp, t):
            flags = ("P" if hit.possible else "") + ("U" if hit.unusual else "") + flags
            if sp.scientific in self.gate.watch:
                flags += "W"
            self.link.species_alert(t, sp, hit.confidence, flags, "" if call == "uncertain" else call)
            self.store.update(entry_id, alerted=1)
        verdict = cols.get("verdict", "")
        print(f"  #{entry_id} {sp.common} ({sp.iucn}) {hit.confidence:.2f}"
              + (f" | Perch: {verdict}" if verdict else "") + (f" | call type: {call}" if call else ""), flush=True)


def main(argv=None):
    ap = argparse.ArgumentParser(description="birdbox acoustic monitor")
    ap.add_argument("--config", help="INI file (see birdbox.ini.example)")
    ap.add_argument("--input", help="override the audio input (device or file)")
    a = ap.parse_args(argv)
    cfg = Config.load(a.config)
    if a.input:
        cfg.input = a.input
        cfg.input_format = "" if not a.input.startswith(("plughw", "hw:", "default")) else "alsa"

    print(f"birdbox {__version__}: loading models from {cfg.model_dir}", flush=True)
    catalog = Catalog.load(cfg.model_dir / "labels.csv")
    birdnet = BirdNet(cfg.model_dir, cfg.threads)
    perch = calltype = None
    if cfg.verify and (cfg.model_dir / "perch").exists():
        perch = Perch(cfg.model_dir / "perch", cfg.threads)
        ct_path = cfg.model_dir / cfg.calltype_model
        calltype = CallType(ct_path) if ct_path.exists() else None
    print(f"  {len(catalog)} classes; Perch {'on' if perch else 'off'}; call types {'on' if calltype else 'off'}", flush=True)

    store = Store(cfg.data_dir)
    link = Link(cfg.serial_port, cfg.serial_baud, cfg.data_dir)
    gate = AlertGate(cfg.watch_list, cfg.alert_repeat_min * 60)
    merger = EncounterMerger(cfg.merge_gap_s)
    finisher = Finisher(cfg, store, link, gate, perch, calltype)
    finisher.start()

    ring = Ring(60)
    source = Source(cfg)
    hop = int(cfg.hop_s * SR)
    live = cfg.input_format == "alsa"
    t_start = time.time()
    pending = []  # finish jobs waiting for their post-roll audio
    expected_key, expected = None, None
    next_heartbeat = 0.0
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    signal.signal(signal.SIGINT, lambda *_: stop.set())

    def now():  # wall clock for a microphone; file time for a file, so tests are reproducible
        return time.time() if live else t_start + ring.total / SR

    def submit_ready(final=False):
        for job in list(pending):
            if final or ring.total >= job["need"]:
                pending.remove(job)
                lo, hi, f_lo, f_hi = job.pop("span")
                job.pop("need")
                job["clip"] = ring.get(lo, hi)
                job["focus"] = ring.get(f_lo, f_hi)
                finisher.jobs.put(job)

    while not stop.is_set():
        x = source.read(hop)
        if len(x) == 0:
            err = source.error()
            if err:
                print("audio input ended:", err, flush=True)
            break
        ring.write(x)
        submit_ready()
        t = now()
        if t >= next_heartbeat:
            day0 = dt.datetime.combine(dt.date.fromtimestamp(t), dt.time()).timestamp()
            n_sp, n_thr, n_enc = store.day_summary(day0, day0 + 86400)
            link.heartbeat(t, (t - t_start) / 60, n_sp, n_thr, n_enc)
            next_heartbeat = t + cfg.heartbeat_min * 60
        if ring.total < BIRDNET_WINDOW:
            continue
        end = ring.total
        window = ring.get(end - BIRDNET_WINDOW, end)
        if is_silent(window):
            continue
        day = dt.date.fromtimestamp(t)
        key = (birdnet_week(day), cfg.latitude, cfg.longitude)
        if key != expected_key:
            expected = birdnet.expected(cfg.latitude, cfg.longitude, key[0])
            expected_key = key
        hits, human = evaluate(birdnet.classify(window), expected, catalog, cfg, EXPECTED_MIN)
        for hit in hits:
            action = merger.on_hit(hit, t)
            if action[0] == "extend":
                store.extend(action[1], hit, t)
                continue
            entry_id = store.create(hit, t)
            merger.created(hit.species.ix, entry_id)
            w0 = end - BIRDNET_WINDOW
            pre, post = int(cfg.clip_pre_s * SR), int(cfg.clip_post_s * SR)
            f_lo = w0 - (PERCH_WINDOW - BIRDNET_WINDOW) // 2  # 5 s for Perch, centred on the 3 s window
            pending.append({
                "entry_id": entry_id, "hit": hit, "t": t, "human": human,
                "span": (w0 - pre, end + post, f_lo, f_lo + PERCH_WINDOW),
                "need": max(end + post, f_lo + PERCH_WINDOW),
            })
            print(f"{time.strftime('%H:%M:%S', time.localtime(t))} new: {hit.species.common}"
                  f" {hit.confidence:.2f}{' possible' if hit.possible else ''}{' unusual' if hit.unusual else ''}", flush=True)

    submit_ready(final=True)
    finisher.jobs.join()
    finisher.jobs.put(None)
    source.close()
    print("stopped", flush=True)


if __name__ == "__main__":
    main()
