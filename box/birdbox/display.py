"""Dashboard for a small screen on the box, e.g. the Waveshare 3.5" RPi LCD (A), 480×320.

Draws with Pillow straight into the Linux framebuffer (/dev/fbN, 16-bit RGB565), so no desktop is
needed. `display = png:/tmp/screen.png` writes the picture to a file instead (for testing).
"""
import datetime as dt
import threading
import time
from pathlib import Path

import numpy as np

from .media import LUT
from .state import cpu_temp, disk_free_mb, ip_addresses, throttled

W, H = 480, 320
FONT_DIR = Path("/usr/share/fonts/truetype/dejavu")

BG = (10, 14, 20)
PANEL = (20, 26, 36)
LINE = (38, 46, 60)
TEXT = (232, 236, 242)
MUTED = (140, 150, 166)
GREEN = (72, 200, 120)
AMBER = (240, 170, 40)
RED = (230, 72, 64)
IUCN_COLORS = {"CR": (214, 40, 40), "EN": (232, 106, 32), "VU": (230, 176, 30), "NT": (150, 170, 60),
               "LC": (70, 140, 100), "EW": (120, 40, 140), "DD": (110, 110, 120)}
THREATENED = {"CR", "EN", "VU", "EW"}


def find_framebuffer():
    """The first framebuffer that belongs to a small SPI screen, or None."""
    for d in sorted(Path("/sys/class/graphics").glob("fb*")):
        try:
            name = (d / "name").read_text().strip().lower()
        except OSError:
            continue
        if any(k in name for k in ("ili9486", "ili9488", "fb_ili", "fbtft", "piscreen", "waveshare", "mipi-dbi",
                                   "panel-mipi")):
            return Path("/dev") / d.name
    return None


class Framebuffer:
    def __init__(self, dev: Path, rotate=0):
        sysfs = Path("/sys/class/graphics") / dev.name
        self.width, self.height = (int(v) for v in (sysfs / "virtual_size").read_text().strip().split(","))
        self.bpp = int((sysfs / "bits_per_pixel").read_text().strip())
        self.dev, self.rotate = dev, rotate

    def show(self, img):
        if (self.width, self.height) != img.size:
            img = img.rotate(90, expand=True)  # portrait panel
            if (self.width, self.height) != img.size:
                img = img.resize((self.width, self.height))
        if self.rotate:
            img = img.rotate(self.rotate, expand=True)
        a = np.asarray(img.convert("RGB"), dtype=np.uint16)
        if self.bpp == 16:
            px = ((a[..., 0] >> 3) << 11) | ((a[..., 1] >> 2) << 5) | (a[..., 2] >> 3)
            data = px.astype("<u2").tobytes()
        else:  # 32-bit BGRA
            b = np.zeros(a.shape[:2] + (4,), np.uint8)
            b[..., 0], b[..., 1], b[..., 2], b[..., 3] = a[..., 2], a[..., 1], a[..., 0], 255
            data = b.tobytes()
        with open(self.dev, "wb") as f:
            f.write(data)


class Dashboard(threading.Thread):
    def __init__(self, cfg, state, store, target):
        super().__init__(daemon=True, name="display")
        self.cfg, self.state, self.store = cfg, state, store
        self.target = target  # Framebuffer, or a Path for png output
        self.fonts = _fonts()
        self._counts, self._counts_t = ({"captures": 0, "species": 0, "threatened": 0, "unknown": 0}, 0), 0.0
        self._sys, self._sys_t = {}, 0.0

    def run(self):
        while True:
            t0 = time.monotonic()
            try:
                img = self.render()
                if isinstance(self.target, Path):  # write then rename, so a viewer never reads half a file
                    tmp = self.target.with_name(self.target.name + ".tmp.png")
                    img.save(tmp)
                    tmp.replace(self.target)
                else:
                    self.target.show(img)
            except Exception as e:
                print("display failed:", repr(e), flush=True)
                time.sleep(10)
            time.sleep(max(0.1, 0.5 - (time.monotonic() - t0)))

    # --- data that is slow to collect: refreshed every few seconds ------------------------------
    def counts(self):
        if time.monotonic() - self._counts_t > 3:
            day0 = dt.datetime.combine(dt.date.today(), dt.time()).timestamp()
            self._counts = self.store.counts(day0, day0 + 86400)
            self._counts_t = time.monotonic()
        return self._counts

    def sysinfo(self):
        if time.monotonic() - self._sys_t > 10:
            under_now, under_boot = throttled()
            ips = ip_addresses()
            self._sys = {"temp": cpu_temp(), "disk": disk_free_mb(self.cfg.data_dir), "under_now": under_now,
                         "under_boot": under_boot, "ip": ips[0] if ips else ""}
            self._sys_t = time.monotonic()
        return self._sys

    # --- drawing ----------------------------------------------------------------------------------
    def render(self):
        from PIL import Image, ImageDraw

        st, f = self.state, self.fonts
        img = Image.new("RGB", (W, H), BG)
        d = ImageDraw.Draw(img)
        now = time.time()

        # top bar: state, name, clock
        if not st.mic_ok:
            label, col = "NO MIC", RED
        elif st.paused:
            label, col = "PAUSED", AMBER
        else:
            label, col = "REC", RED if int(now * 2) % 2 == 0 else (130, 40, 36)
        d.ellipse((10, 11, 22, 23), fill=col)
        d.text((28, 8), label, font=f["b16"], fill=TEXT if st.mic_ok else RED)
        lw = d.textlength(label, font=f["b16"])
        d.text((36 + lw, 9), self.cfg.box_name, font=f["r14"], fill=MUTED)
        clock = time.strftime("%H:%M:%S")
        d.text((W - 10 - d.textlength(clock, font=f["b16"]), 8), clock, font=f["b16"],
               fill=TEXT if st.time_ok() else AMBER)
        date = time.strftime("%d %b") if st.time_ok() else "clock not set"
        d.text((W - 18 - d.textlength(clock, font=f["b16"]) - d.textlength(date, font=f["r12"]), 11), date,
               font=f["r12"], fill=MUTED if st.time_ok() else AMBER)

        # live spectrogram
        top, sh = 34, 96
        cols = list(st.spectrum)
        if cols:
            arr = np.stack(cols[-(W - 44):])
            spec = Image.fromarray(LUT[arr.T[::-1]], "RGB").resize((len(arr), sh), Image.BILINEAR)
            img.paste(spec, (W - 44 - len(arr), top))
        else:
            d.rectangle((0, top, W - 45, top + sh - 1), fill=PANEL)
        for khz, y in ((10, top + sh * (2 / 12)), (5, top + sh * (7 / 12))):
            d.text((4, y - 6), f"{khz}k", font=f["r10"], fill=MUTED)
        # level meter
        lvl = max(0.0, min(1.0, (st.level_db + 90) / 80))
        mx = W - 36
        d.rectangle((mx, top, mx + 26, top + sh - 1), fill=PANEL)
        fill_h = int((sh - 4) * lvl)
        lcol = GREEN if st.level_db < -12 else AMBER if st.level_db < -3 else RED
        if fill_h > 1:
            d.rectangle((mx + 4, top + sh - 2 - fill_h, mx + 22, top + sh - 3), fill=lcol)
        d.text((mx + 13 - d.textlength("dB", font=f["r10"]) / 2, top + 2), "dB", font=f["r10"], fill=MUTED)

        # today's counters
        (today, total) = self.counts()
        y = top + sh + 6
        cells = [("captures", today["captures"], TEXT), ("species", today["species"], TEXT),
                 ("threatened", today["threatened"], RED if today["threatened"] else TEXT),
                 ("unknown", today["unknown"], TEXT)]
        cw = W / 4
        for i, (name, val, c) in enumerate(cells):
            x = int(i * cw)
            d.rounded_rectangle((x + 6, y, x + cw - 4, y + 40), 6, fill=PANEL)
            d.text((x + 14, y + 2), str(val), font=f["b20"], fill=c)
            d.text((x + 14, y + 25), name, font=f["r11"], fill=MUTED)

        # recent captures, or an alert banner
        y = top + sh + 52
        list_h = H - 24 - y
        if now < st.alert_until and st.alert_text:
            flash = RED if int(now * 2) % 2 == 0 else (150, 36, 32)
            d.rounded_rectangle((6, y, W - 6, y + list_h - 4), 8, fill=flash)
            d.text((18, y + 8), "ALERT", font=f["b14"], fill=(255, 220, 210))
            _fit(d, (18, y + 30), st.alert_text, f["b20"], W - 36, (255, 255, 255))
            _fit(d, (18, y + 60), st.alert_detail, f["r14"], W - 36, (255, 225, 220))
            d.text((18, y + list_h - 28), "Open the phone app to listen to the clip", font=f["r12"],
                   fill=(255, 200, 195))
        else:
            rows = list(st.recent)[:4]
            if not rows:
                d.text((14, y + 20), "Listening… captures will appear here", font=f["r14"], fill=MUTED)
            for i, ev in enumerate(rows):
                ry = y + i * 26
                d.line((6, ry + 25, W - 6, ry + 25), fill=LINE)
                d.text((10, ry + 5), time.strftime("%H:%M", time.localtime(ev["first_ts"])), font=f["r14"],
                       fill=MUTED)
                x = 62
                badge = ev.get("iucn") or ""
                if ev["kind"] == "threat":
                    badge, bcol = "!", RED
                elif ev["kind"] == "unknown":
                    badge, bcol = "?", (90, 100, 120)
                else:
                    bcol = IUCN_COLORS.get(badge, (70, 80, 96))
                if badge:
                    bw = max(26, d.textlength(badge, font=f["b12"]) + 10)
                    d.rounded_rectangle((x, ry + 5, x + bw, ry + 21), 4, fill=bcol)
                    d.text((x + bw / 2 - d.textlength(badge, font=f["b12"]) / 2, ry + 6), badge, font=f["b12"],
                           fill=(255, 255, 255))
                    x += bw + 8
                name = ev["common"] or "Unidentified sound"
                if ev["kind"] == "unknown" and ev.get("perch_top"):
                    name = "Unknown (" + ev["perch_top"].split(",")[0].rsplit(" ", 1)[0] + "?)"
                right = ""
                if ev["kind"] != "unknown":
                    right = f"{round(ev['confidence'] * 100)}%"
                    v = {"confirmed": " ✓", "disputed": " ✗", "likely": " ~"}.get(ev.get("verdict"), "")
                    right += v
                rw = d.textlength(right, font=f["r14"])
                hot = ev.get("iucn") in THREATENED or ev["kind"] == "threat" or ev.get("watch")
                _fit(d, (x, ry + 4), name, f["b14"] if hot else f["r14"], W - 20 - rw - x - 8,
                     RED if ev["kind"] == "threat" else TEXT)
                d.text((W - 10 - rw, ry + 4), right, font=f["r14"], fill=MUTED)

        # status bar
        s = self.sysinfo()
        d.rectangle((0, H - 22, W, H), fill=PANEL)
        parts = []
        if self.cfg.require_code:
            parts.append(("code " + st.code, TEXT))
        parts.append((f"{st.clients} phone" + ("s" if st.clients != 1 else "") if st.clients else "phone: none",
                      GREEN if st.clients else MUTED))
        if s.get("ip"):
            parts.append((s["ip"], MUTED))
        if s.get("temp") is not None:
            parts.append((f"{s['temp']:.0f}°C", AMBER if s["temp"] >= 75 else MUTED))
        if s.get("disk") is not None:
            parts.append((f"{s['disk'] / 1000:.1f} GB free", RED if s["disk"] < 1000 else MUTED))
        if s.get("under_now"):
            parts.append(("LOW POWER", RED))
        elif s.get("under_boot"):
            parts.append(("power dipped", AMBER))
        x = 8
        for text, c in parts:
            d.text((x, H - 19), text, font=f["r12"], fill=c)
            x += d.textlength(text, font=f["r12"]) + 14
        return img


def _fit(d, xy, text, font, max_w, fill):
    if d.textlength(text, font=font) > max_w:
        while text and d.textlength(text + "…", font=font) > max_w:
            text = text[:-1]
        text += "…"
    d.text(xy, text, font=font, fill=fill)


def _fonts():
    from PIL import ImageFont

    def load(bold, size):
        name = "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"
        try:
            return ImageFont.truetype(str(FONT_DIR / name), size)
        except OSError:
            return ImageFont.load_default(size)

    return {"b20": load(True, 20), "b16": load(True, 16), "b14": load(True, 14), "b12": load(True, 12),
            "r14": load(False, 14), "r12": load(False, 12), "r11": load(False, 11), "r10": load(False, 10)}


def _release_console():
    """Stops the Linux text console drawing on the framebuffers (it would flicker over the dashboard).
    Log in over SSH instead; the console comes back after a reboot if birdbox is stopped."""
    for d in Path("/sys/class/vtconsole").glob("vtcon*"):
        try:
            if "frame buffer" in (d / "name").read_text().lower():
                (d / "bind").write_text("0")
        except OSError:
            pass


def start(cfg, state, store):
    spec = cfg.display.strip()
    if spec in ("", "off", "no"):
        return None
    try:
        import PIL  # noqa: F401
    except ImportError:
        print("screen off: Pillow is not installed", flush=True)
        return None
    if spec.startswith("png:"):
        target = Path(spec[4:])
        target.parent.mkdir(parents=True, exist_ok=True)
    else:
        dev = find_framebuffer() if spec == "auto" else Path(spec)
        if dev is None or not dev.exists():
            print("screen: no small SPI screen found (see README: Screen)", flush=True)
            return None
        target = Framebuffer(dev, cfg.display_rotate)
        _release_console()
        print(f"screen: {dev} {target.width}x{target.height} {target.bpp}-bit", flush=True)
    dash = Dashboard(cfg, state, store, target)
    dash.start()
    return dash
