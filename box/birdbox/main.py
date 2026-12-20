"""The listening loop.

    python3 -m birdbox.main --config /etc/birdbox.ini

Every hop (1 s) the newest 3 s are classified by BirdNET. New captures are stored at once;
a moment later, when the post-roll audio has arrived, a worker thread saves the clip, asks
Perch for a second opinion and the call type, and sends a radio alert if the species matters.
Like a camera trap, loud sounds that nothing recognises are captured too ("unknown").
Phones connect over Bluetooth or Wi-Fi (server.py), and a small screen shows a dashboard (display.py).
"""
import argparse
import datetime as dt
import queue
import signal
import threading
import time
from collections import deque

import numpy as np

from . import __version__, bt, display
from .audio import Ring, Source, resolve_input
from .catalog import Catalog, Species
from .config import Config
from .engine import AlertGate, EncounterMerger, Hit, evaluate
from .link import Link
from .media import columns, noise_floor, scale
from .models import BIRDNET_WINDOW, EXPECTED_MIN, PERCH_WINDOW, SR, BirdNet, CallType, Perch, birdnet_week, is_silent
from .server import Hub, serve_tcp
from .state import State
from .store import Store

UNKNOWN = Species(ix=-1, scientific="", common="Unidentified sound", code="unk", group="unknown", geo_ix=-1, iucn="")
SCREEN_POOL = 8  # spectrogram columns merged into one screen column (~16 per second)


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

    def finish(self, entry_id, hit, t, clip, focus, human, kind="species"):
        sp = hit.species
        cols, flags, call = {}, "", ""
        if self.cfg.save_clips and not (self.cfg.skip_human_clips and human) and len(clip):
            self.store.save_clip(entry_id, sp, clip)
        if kind == "unknown":
            if self.perch is not None:  # a hint only: what Perch thinks it might be
                _, prob = self.perch.run(focus)
                top = np.argsort(-prob)[:3]
                cols["perch_top"] = ", ".join(f"{self.perch.labels[i]} {prob[i]:.2f}" for i in top if prob[i] >= 0.05)
            self.store.update(entry_id, **cols)
            print(f"  #{entry_id} unidentified sound" + (f" | Perch: {cols['perch_top']}" if cols.get("perch_top") else ""),
                  flush=True)
            return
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

        if sp.threat_sound:
            if self.gate.allow(sp, t):
                self.link.threat_sound(t, sp, hit.confidence)
                cols["alerted"] = 1
        elif self.gate.allow(sp, t):
            flags = ("P" if hit.possible else "") + ("U" if hit.unusual else "") + flags
            if sp.scientific in self.gate.watch:
                flags += "W"
            self.link.species_alert(t, sp, hit.confidence, flags, "" if call == "uncertain" else call)
            cols["alerted"] = 1
        self.store.update(entry_id, **cols)
        verdict = cols.get("verdict", "")
        print(f"  #{entry_id} {sp.common} ({sp.iucn}) {hit.confidence:.2f}"
              + (f" | Perch: {verdict}" if verdict else "") + (f" | call type: {call}" if call else ""), flush=True)


class UnknownTrigger:
    """Camera-trap style: a sound clearly louder than the background that nothing recognised."""

    def __init__(self, cfg):
        self.cfg = cfg
        self.levels = deque(maxlen=300)  # last 5 minutes of 1 s levels
        self.last = -1e9
        self.recent = deque()

    def check(self, level_db, t, recognised) -> bool:
        self.levels.append(level_db)
        if not self.cfg.unknown_sounds or recognised or len(self.levels) < 30:
            return False
        floor = float(np.percentile(self.levels, 20))
        if level_db < floor + self.cfg.unknown_trigger_db or t - self.last < self.cfg.merge_gap_s:
            return False
        while self.recent and t - self.recent[0] > 3600:
            self.recent.popleft()
        if len(self.recent) >= self.cfg.unknown_max_per_hour:
            return False
        self.last = t
        self.recent.append(t)
        return True


def level_db(x) -> float:
    return float(20 * np.log10(np.sqrt(np.mean(np.square(x))) + 1e-9)) if len(x) else -120.0


def main(argv=None):
    ap = argparse.ArgumentParser(description="birdbox acoustic monitor")
    ap.add_argument("--config", help="INI file (see birdbox.ini.example)")
    ap.add_argument("--input", help="override the audio input (device or file)")
    ap.add_argument("--keep-running", action="store_true",
                    help="after a file ends, keep the phone link and screen up (for demos and testing the app)")
    a = ap.parse_args(argv)
    cfg = Config.load(a.config)
    if a.input:
        cfg.input = a.input
        cfg.input_format = "alsa" if a.input.startswith(("plughw", "hw:", "default")) else ""
    live = cfg.input == "auto" or cfg.input_format == "alsa"

    print(f"birdbox {__version__}: loading models from {cfg.model_dir}", flush=True)
    catalog = Catalog.load(cfg.model_dir / "labels.csv")
    birdnet = BirdNet(cfg.model_dir, cfg.threads)
    perch = calltype = None
    if cfg.verify and (cfg.model_dir / "perch").exists():
        perch = Perch(cfg.model_dir / "perch", cfg.threads)
        ct_path = cfg.model_dir / cfg.calltype_model
        calltype = CallType(ct_path) if ct_path.exists() else None
    print(f"  {len(catalog)} classes; Perch {'on' if perch else 'off'}; call types {'on' if calltype else 'off'}", flush=True)

    state = State(cfg)
    store = Store(cfg.data_dir)
    hub = Hub(cfg, state, store)
    if cfg.tcp_port:
        try:
            serve_tcp(hub, cfg.tcp_port)
            print(f"phone link: TCP port {cfg.tcp_port}", flush=True)
        except OSError as e:
            print(f"phone link: TCP port {cfg.tcp_port} unavailable: {e}", flush=True)
    if cfg.bluetooth:
        bt.start(hub, cfg.bluetooth_alias)
    display.start(cfg, state, store)
    print(f"pairing code for the phone app: {state.code}", flush=True)

    link = Link(cfg.serial_port, cfg.serial_baud, cfg.data_dir)
    gate = AlertGate(cfg.watch_list, cfg.alert_repeat_min * 60)
    merger = EncounterMerger(cfg.merge_gap_s)
    finisher = Finisher(cfg, store, link, gate, perch, calltype)
    finisher.start()
    unknown = UnknownTrigger(cfg)

    ring = Ring(60)
    hop = int(cfg.hop_s * SR)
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

    def open_source():
        device, fmt, name = resolve_input(cfg)
        if device is None:
            return None
        src = Source(cfg, device, fmt)
        state.mic_name = name
        print(f"audio input: {name or device}", flush=True)
        return src

    def capture(hit, t, end, human, kind):
        entry_id = store.create(hit, t, kind=kind, watch=hit.species.scientific in gate.watch)
        sp = hit.species
        if kind == "threat" or (kind == "species" and gate.wants(sp)):
            state.alert_text = sp.common
            why = {"CR": "Critically Endangered", "EN": "Endangered", "VU": "Vulnerable",
                   "EW": "Extinct in the Wild"}.get(sp.iucn) if sp.threatened else (
                "Threat sound" if kind == "threat" else "On the watch list")
            state.alert_detail = (f"{why} · {round(hit.confidence * 100)}% · "
                                  + time.strftime("%H:%M", time.localtime(t))
                                  + (" · not expected here" if hit.unusual else "")
                                  + (" · possible" if hit.possible else ""))
            state.alert_until = time.time() + 20
        w0 = end - BIRDNET_WINDOW
        pre, post = int(cfg.clip_pre_s * SR), int(cfg.clip_post_s * SR)
        f_lo = w0 - (PERCH_WINDOW - BIRDNET_WINDOW) // 2  # 5 s for Perch, centred on the 3 s window
        pending.append({
            "entry_id": entry_id, "hit": hit, "t": t, "human": human, "kind": kind,
            "span": (w0 - pre, end + post, f_lo, f_lo + PERCH_WINDOW),
            "need": max(end + post, f_lo + PERCH_WINDOW),
        })
        return entry_id

    source = open_source()
    pool_buf = []
    screen_floor = None
    while not stop.is_set():
        if source is None:  # no microphone: wait for one to be plugged in
            state.mic_ok = False
            stop.wait(3)
            source = open_source()
            continue
        x = source.read(hop)
        if len(x) == 0:
            err = source.error()
            source.close()
            if not live:
                state.mic_ok = False
                if err:
                    print("audio input ended:", err, flush=True)
                break
            print("microphone lost" + (f": {err.strip()}" if err else "") + "; retrying", flush=True)
            state.mic_ok = False
            source = None
            continue
        state.mic_ok = True
        ring.write(x)
        submit_ready()
        t = now()
        lvl = level_db(x)
        state.level_db = lvl
        db = columns(x)
        screen_floor = noise_floor(db) if screen_floor is None else 0.9 * screen_floor + 0.1 * noise_floor(db)
        pool_buf.extend(scale(db, screen_floor))
        while len(pool_buf) >= SCREEN_POOL:
            state.spectrum.append(np.max(pool_buf[:SCREEN_POOL], axis=0))
            del pool_buf[:SCREEN_POOL]
        gate.watch = set(state.watch())

        if t >= next_heartbeat:
            day0 = dt.datetime.combine(dt.date.fromtimestamp(t), dt.time()).timestamp()
            n_sp, n_thr, n_enc = store.day_summary(day0, day0 + 86400)
            link.heartbeat(t, (t - t_start) / 60, n_sp, n_thr, n_enc)
            next_heartbeat = t + cfg.heartbeat_min * 60
        if state.paused or ring.total < BIRDNET_WINDOW:
            continue
        end = ring.total
        window = ring.get(end - BIRDNET_WINDOW, end)
        if is_silent(window):
            unknown.check(lvl, t, True)  # still learn the background level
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
            entry_id = capture(hit, t, end, human, "threat" if hit.species.threat_sound else "species")
            merger.created(hit.species.ix, entry_id)
            print(f"{time.strftime('%H:%M:%S', time.localtime(t))} new: {hit.species.common}"
                  f" {hit.confidence:.2f}{' possible' if hit.possible else ''}{' unusual' if hit.unusual else ''}", flush=True)
        if unknown.check(lvl, t, recognised=bool(hits) or human):
            capture(Hit(UNKNOWN, 0.0, possible=False, geo_prob=None, unusual=False), t, end, human, "unknown")
            print(f"{time.strftime('%H:%M:%S', time.localtime(t))} new: unidentified sound ({lvl:.0f} dB)", flush=True)

    submit_ready(final=True)
    finisher.jobs.join()
    finisher.jobs.put(None)
    if source is not None:
        source.close()
    if a.keep_running and not live:
        print("file finished; phone link still up (Ctrl+C to stop)", flush=True)
        stop.wait()
    print("stopped", flush=True)


if __name__ == "__main__":
    main()
