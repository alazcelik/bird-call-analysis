"""Audio input through ffmpeg (microphone via ALSA, or a file for testing), resampled to
32 kHz mono, plus a ring buffer that keeps the last minute for clips with pre-roll."""
import subprocess
import threading

import numpy as np

from .models import SR


class Source:
    def __init__(self, cfg):
        cmd = ["ffmpeg", "-v", "error", "-nostdin"]
        if cfg.input_format:
            cmd += ["-f", cfg.input_format]
            if cfg.input_format == "alsa":
                cmd += ["-thread_queue_size", "1024"]
        elif cfg.realtime_file:
            cmd += ["-re"]
        cmd += ["-i", cfg.input, "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"]
        self.proc = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, bufsize=0)

    def read(self, n_samples):
        """Blocks until n_samples are read; returns fewer only at end of input."""
        want = n_samples * 4
        buf = bytearray()
        while len(buf) < want:
            chunk = self.proc.stdout.read(want - len(buf))
            if not chunk:
                break
            buf += chunk
        usable = len(buf) - len(buf) % 4
        return np.frombuffer(bytes(buf[:usable]), dtype="<f4")

    def error(self):
        if self.proc.poll() is None:
            return ""
        return self.proc.stderr.read().decode(errors="replace")[-500:]

    def close(self):
        if self.proc.poll() is None:
            self.proc.terminate()


class Ring:
    """Circular buffer of the newest `seconds` of audio, addressed by absolute sample index."""

    def __init__(self, seconds=60):
        self.buf = np.zeros(int(seconds * SR), np.float32)
        self.total = 0  # samples written since start
        self.lock = threading.Lock()

    def write(self, x):
        with self.lock:
            n = len(self.buf)
            x = x[-n:]
            start = self.total % n
            end = start + len(x)
            if end <= n:
                self.buf[start:end] = x
            else:
                k = n - start
                self.buf[start:] = x[:k]
                self.buf[: end - n] = x[k:]
            self.total += len(x)

    def get(self, start, end):
        """Samples [start, end) by absolute index, clipped to what is still in the buffer."""
        with self.lock:
            n = len(self.buf)
            start = max(start, self.total - n, 0)
            end = min(end, self.total)
            if end <= start:
                return np.zeros(0, np.float32)
            idx = np.arange(start, end) % n
            return self.buf[idx].copy()
