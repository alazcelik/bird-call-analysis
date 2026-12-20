"""Settings, read from an INI file (configparser: in every Python, nothing to install)."""
import configparser
from dataclasses import dataclass, field, fields
from pathlib import Path


@dataclass
class Config:
    # --- where things are -------------------------------------------------------------
    data_dir: Path = Path("/var/lib/birdbox")          # log database + clips
    model_dir: Path = Path("/opt/birdbox/models")      # audio.onnx, geo.onnx, labels.csv, perch/...

    # --- place (for the "expected here this week" geo-model) ------------------------------
    latitude: float = 39.93
    longitude: float = 32.85

    # --- audio input ------------------------------------------------------------------------
    # ffmpeg input: "auto" (first USB microphone, e.g. a DJI Mic receiver), an ALSA device such as
    # "plughw:1" or "default", or a file path for testing.
    input: str = "auto"
    input_format: str = "alsa"     # "alsa" for a microphone, "" to let ffmpeg detect a file
    realtime_file: bool = False    # read files at real-time speed (for demos)

    # --- detection rules (same meaning as in the phone app) --------------------------------
    threshold: float = 0.5
    threatened_boost: bool = True  # threatened species logged from 60 % of the threshold, flagged "possible"
    location_filter: str = "mark"  # off | mark | hide
    include_other_animals: bool = True   # mammals, frogs/toads, insects as well as birds
    log_noise: bool = True
    hop_s: float = 1.0             # analyse a 3 s window every hop_s seconds
    merge_gap_s: float = 30.0      # detections closer than this are one encounter

    # --- clips --------------------------------------------------------------------------------
    save_clips: bool = True
    skip_human_clips: bool = True  # privacy: no clip when a human voice is heard
    clip_pre_s: float = 3.0        # audio kept from before the detected window
    clip_post_s: float = 2.0       # and after it

    # --- second opinion and call type (Perch 2.0) ---------------------------------------------
    verify: bool = True            # needs ~900 MB RAM; turn off on 1 GB boards
    verify_all: bool = True        # every animal encounter; False: only threatened, unusual and watch-list species
    calltype_model: str = "calltype.json"
    # Call types are experimental (see research/calltype): only report one when the classifier is
    # at least this sure, otherwise "uncertain". Radio alerts carry it only above this too.
    calltype_min_prob: float = 0.7
    # The classifier was trained on 20 common European songbirds. On other species it is close to
    # guessing (45% in tests), so by default it only labels those 20.
    calltype_all_species: bool = False

    # --- ESP32 / LoRa link ------------------------------------------------------------------------
    serial_port: str = ""          # e.g. /dev/ttyS5; empty = write messages to outbox.log only
    serial_baud: int = 115200
    alert_repeat_min: float = 10.0 # don't repeat an alert for the same species within this
    # Extra species (scientific names, comma-separated) that always send a radio alert, e.g.
    # "Canis lupus, Canis aureus, Sus scrofa". Threatened species and threat sounds always do.
    watch_list: str = ""
    heartbeat_min: float = 30.0

    # --- unidentified sounds (camera-trap style: capture loud sounds nothing recognised) ---------
    unknown_sounds: bool = True
    unknown_trigger_db: float = 18.0   # this much louder than the background noise
    unknown_max_per_hour: int = 12

    # --- phone link (see PROTOCOL.md) ------------------------------------------------------------
    box_name: str = "BirdBox"
    bluetooth: bool = True
    # Rename the Pi's Bluetooth to this (e.g. "BirdBox"). Empty = keep the Pi's own name (its hostname),
    # which is better when other projects share the Pi.
    bluetooth_alias: str = ""
    tcp_port: int = 8765           # 0 = off
    require_code: bool = True      # the phone must enter the 4-digit code shown on the screen

    # --- screen ------------------------------------------------------------------------------------
    # "auto" finds a small SPI screen (e.g. Waveshare 3.5" (A)); "off"; "/dev/fb1"; or "png:/path.png"
    display: str = "auto"
    display_rotate: int = 0        # 0 or 180 if the picture is upside down

    threads: int = 2

    @staticmethod
    def load(path) -> "Config":
        c = Config()
        p = configparser.ConfigParser()
        if path:
            with open(path, encoding="utf-8") as f:
                p.read_file(f)
        values = {}
        for section in p.sections():
            values.update(p[section])
        for f in fields(Config):
            if f.name not in values:
                continue
            raw = values[f.name].strip()
            cur = getattr(c, f.name)
            if isinstance(cur, bool):
                val = raw.lower() in ("1", "true", "yes", "on")
            elif isinstance(cur, int):
                val = int(raw)
            elif isinstance(cur, float):
                val = float(raw)
            elif isinstance(cur, Path):
                val = Path(raw)
            else:
                val = raw
            setattr(c, f.name, val)
        if c.location_filter not in ("off", "mark", "hide"):
            raise ValueError("location_filter must be off, mark or hide")
        return c
