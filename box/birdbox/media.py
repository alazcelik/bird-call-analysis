"""Spectrograms (for the screen and the phone's capture thumbnails) and compressed clips for the phone."""
import subprocess
import wave
from pathlib import Path

import numpy as np

from .models import SR

FFT = 512
MAX_HZ = 12000

# A dark-to-warm colour map (night sky → teal → yellow), 256 entries of RGB.
_ANCHORS = [(0.0, (8, 12, 22)), (0.25, (18, 52, 86)), (0.5, (22, 128, 128)),
            (0.75, (150, 200, 80)), (1.0, (255, 236, 150))]


def _lut():
    xs = np.linspace(0, 1, 256)
    out = np.zeros((256, 3), np.uint8)
    for c in range(3):
        out[:, c] = np.interp(xs, [a[0] for a in _ANCHORS], [a[1][c] for a in _ANCHORS])
    return out


LUT = _lut()
_WINDOW = np.hanning(FFT).astype(np.float32)
_BINS = int(MAX_HZ / (SR / 2) * (FFT // 2))  # frequency bins up to MAX_HZ


def columns(audio: np.ndarray, hop: int = 256) -> np.ndarray:
    """Spectrogram in dB, shape (time, _BINS), low frequencies first."""
    audio = np.asarray(audio, np.float32)
    if len(audio) < FFT:
        audio = np.pad(audio, (0, FFT - len(audio)))
    n = 1 + (len(audio) - FFT) // hop
    idx = np.arange(FFT)[None, :] + hop * np.arange(n)[:, None]
    frames = audio[idx] * _WINDOW
    mag = np.abs(np.fft.rfft(frames, axis=1))[:, :_BINS]
    return 20 * np.log10(mag + 1e-9)


def scale(db: np.ndarray, floor: float, span: float = 50.0) -> np.ndarray:
    """dB → 0..255, with the background noise level (floor) near black."""
    return np.clip((db - floor + 3) / span * 255, 0, 255).astype(np.uint8)


def noise_floor(db: np.ndarray) -> float:
    return float(np.percentile(db, 40))


def image(cols: np.ndarray, width: int, height: int):
    """Columns → a PIL RGB image of width × height (time left→right, high frequencies on top)."""
    from PIL import Image

    if len(cols) == 0:
        cols = np.zeros((1, _BINS), np.uint8)
    rgb = LUT[cols.T[::-1]]  # (freq, time, 3)
    return Image.fromarray(rgb, "RGB").resize((width, height), Image.BILINEAR)


def read_wav(path) -> np.ndarray:
    with wave.open(str(path), "rb") as w:
        pcm = np.frombuffer(w.readframes(w.getnframes()), "<i2")
    return pcm.astype(np.float32) / 32768


def wav_seconds(path) -> float:
    try:
        with wave.open(str(path), "rb") as w:
            return round(w.getnframes() / w.getframerate(), 1)
    except (OSError, wave.Error, EOFError):
        return 0.0


def thumb(wav_path) -> Path:
    """400×160 JPEG next to the clip (made once), ~15–20 KB so it is quick over Bluetooth."""
    jpg = Path(wav_path).with_suffix(".jpg")
    if not jpg.exists():
        audio = read_wav(wav_path)
        db = columns(audio, hop=max(128, len(audio) // 400))
        image(scale(db, noise_floor(db)), 400, 160).save(jpg, quality=80, optimize=True)
    return jpg


def compressed(wav_path) -> Path:
    """Opus in WebM next to the clip (made once): ~4 KB per second, quick over Bluetooth."""
    out = Path(wav_path).with_suffix(".webm")
    if not out.exists():
        tmp = out.with_suffix(".part.webm")
        subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(wav_path), "-c:a", "libopus",
                        "-b:a", "32k", "-application", "audio", str(tmp)], check=True, timeout=60)
        tmp.replace(out)
    return out
