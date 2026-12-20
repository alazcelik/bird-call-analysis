"""Live state shared by the listening loop, the phone link and the screen, plus the settings the
phone can change (kept in <data_dir>/state.json so they survive a restart)."""
import json
import os
import random
import shutil
import subprocess
import threading
import time
import uuid
from collections import deque
from pathlib import Path

# Settings the phone may change, and how to check them.
EDITABLE = {
    "paused": bool,
    "threshold": float,
    "watch_list": list,
    "unknown_sounds": bool,
    "latitude": float,
    "longitude": float,
}


class State:
    def __init__(self, cfg):
        self.cfg = cfg
        self.lock = threading.Lock()
        self.path = Path(cfg.data_dir) / "state.json"
        saved = {}
        if self.path.exists():
            try:
                saved = json.loads(self.path.read_text())
            except (OSError, ValueError):
                saved = {}
        self.box_id = saved.get("box_id") or uuid.uuid4().hex[:12]
        self.code = saved.get("code") or f"{random.randint(0, 9999):04d}"
        self.paused = bool(saved.get("paused", False))
        self.location_source = saved.get("location_source", "config")
        for k in ("threshold", "unknown_sounds", "latitude", "longitude"):
            if k in saved:
                setattr(cfg, k, EDITABLE[k](saved[k]))
        if "watch_list" in saved:
            cfg.watch_list = ", ".join(saved["watch_list"])
        self.save()

        # live values, written by the listening loop
        self.t_start = time.time()
        self.mic_ok = False
        self.mic_name = ""
        self.level_db = -120.0
        self.time_set_by_phone = False
        self.clients = 0
        self.last_event = None
        self.recent = deque(maxlen=8)      # newest events, for the screen
        self.spectrum = deque(maxlen=480)  # newest spectrogram columns (uint8 arrays), for the screen
        self.alert_until = 0.0             # screen flashes an alert until this time
        self.alert_text = ""
        self.alert_detail = ""

    # --- settings -----------------------------------------------------------------------------
    def watch(self):
        return [w.strip() for w in self.cfg.watch_list.split(",") if w.strip()]

    def settings(self):
        return {
            "threshold": self.cfg.threshold,
            "watch_list": self.watch(),
            "unknown_sounds": self.cfg.unknown_sounds,
            "other_animals": self.cfg.include_other_animals,
        }

    def apply(self, changes: dict):
        """Validates and applies settings from the phone. Raises ValueError on bad input."""
        with self.lock:
            for k, v in changes.items():
                if k not in EDITABLE:
                    continue
                kind = EDITABLE[k]
                if kind is bool:
                    if not isinstance(v, bool):
                        raise ValueError(f"{k} must be true or false")
                elif kind is float:
                    if isinstance(v, bool) or not isinstance(v, (int, float)):
                        raise ValueError(f"{k} must be a number")
                    v = float(v)
                elif kind is list:
                    if not isinstance(v, list) or not all(isinstance(x, str) for x in v):
                        raise ValueError(f"{k} must be a list of names")
            if "threshold" in changes and not 0.1 <= float(changes["threshold"]) <= 0.95:
                raise ValueError("threshold must be between 0.1 and 0.95")
            if ("latitude" in changes) != ("longitude" in changes):
                raise ValueError("send latitude and longitude together")
            if "latitude" in changes:
                lat, lon = float(changes["latitude"]), float(changes["longitude"])
                if not (-90 <= lat <= 90 and -180 <= lon <= 180):
                    raise ValueError("bad position")
                self.cfg.latitude, self.cfg.longitude = lat, lon
                self.location_source = "phone"
            if "paused" in changes:
                self.paused = changes["paused"]
            if "threshold" in changes:
                self.cfg.threshold = float(changes["threshold"])
            if "unknown_sounds" in changes:
                self.cfg.unknown_sounds = changes["unknown_sounds"]
            if "watch_list" in changes:
                self.cfg.watch_list = ", ".join(x.strip() for x in changes["watch_list"] if x.strip())
            self.save()

    def save(self):
        data = {
            "box_id": self.box_id, "code": self.code, "paused": self.paused,
            "location_source": self.location_source,
            "threshold": self.cfg.threshold, "unknown_sounds": self.cfg.unknown_sounds,
            "latitude": self.cfg.latitude, "longitude": self.cfg.longitude,
            "watch_list": self.watch(),
        }
        try:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            tmp = self.path.with_suffix(".tmp")
            tmp.write_text(json.dumps(data, indent=1))
            os.replace(tmp, self.path)
        except OSError as e:
            print("could not save state:", e, flush=True)

    # --- clock ----------------------------------------------------------------------------------
    def time_ok(self) -> bool:
        return self.time_set_by_phone or ntp_synced()

    def set_time(self, t: float) -> bool:
        """Sets the system clock from the phone when the box has no synced clock of its own."""
        if ntp_synced() or abs(time.time() - t) < 5:
            self.time_set_by_phone = True
            return False
        try:
            subprocess.run(["date", "-u", "-s", "@%.3f" % t], check=True, capture_output=True, timeout=5)
            self.t_start += t - time.time()  # keep uptime right
            self.time_set_by_phone = True
            return True
        except (OSError, subprocess.SubprocessError) as e:
            print("could not set the clock:", e, flush=True)
            return False


# --- system information ---------------------------------------------------------------------------

_ntp = [0.0, False]


def ntp_synced() -> bool:
    if time.monotonic() - _ntp[0] < 30:
        return _ntp[1]
    try:
        r = subprocess.run(["timedatectl", "show", "-p", "NTPSynchronized", "--value"],
                           capture_output=True, text=True, timeout=2)
        ok = r.stdout.strip() == "yes"
    except (OSError, subprocess.SubprocessError):
        ok = False
    _ntp[:] = [time.monotonic(), ok]
    return ok


def cpu_temp():
    try:
        return round(int(Path("/sys/class/thermal/thermal_zone0/temp").read_text()) / 1000, 1)
    except (OSError, ValueError):
        return None


def throttled():
    """Raspberry Pi firmware flags: (under-voltage now, under-voltage since boot)."""
    p = Path("/sys/devices/platform/soc/soc:firmware/get_throttled")
    try:
        v = int(p.read_text().strip(), 16)
    except (OSError, ValueError):
        try:
            out = subprocess.run(["vcgencmd", "get_throttled"], capture_output=True, text=True, timeout=2).stdout
            v = int(out.strip().split("=")[1], 16)
        except (OSError, subprocess.SubprocessError, IndexError, ValueError):
            return False, False
    return bool(v & 0x1), bool(v & 0x10000)


def disk_free_mb(path):
    try:
        return int(shutil.disk_usage(path).free / 1e6)
    except OSError:
        return None


def ip_addresses():
    try:
        out = subprocess.run(["hostname", "-I"], capture_output=True, text=True, timeout=2).stdout
        return [a for a in out.split() if ":" not in a]
    except (OSError, subprocess.SubprocessError):
        return []
