"""The neural networks: BirdNET+ V3.0 (species + geo-model) and Google Perch 2.0 (second opinion),
plus the small call-type classifier trained on Perch embeddings (research/calltype)."""
import datetime as dt
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort

SR = 32_000
BIRDNET_WINDOW = 3 * SR
PERCH_WINDOW = 5 * SR
EXPECTED_MIN = 0.03  # geo-model probability above which a species counts as "expected here"


def _session(path, threads):
    o = ort.SessionOptions()
    o.intra_op_num_threads = threads
    o.inter_op_num_threads = 1
    o.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    return ort.InferenceSession(str(path), o, providers=["CPUExecutionProvider"])


def birdnet_week(day: dt.date) -> int:
    """BirdNET week: four "weeks" per month, 1..48 (same as the phone app)."""
    return (day.month - 1) * 4 + min(4, (day.day - 1) // 7 + 1)


def is_silent(window, peak=1e-4) -> bool:
    """Digital silence (muted or unplugged mic). The model gives some classes ~0.25 on pure zeros."""
    return float(np.max(np.abs(window))) < peak


class BirdNet:
    def __init__(self, model_dir: Path, threads=2):
        self.audio = _session(model_dir / "audio.onnx", threads)
        self.geo = _session(model_dir / "geo.onnx", 1)

    def classify(self, window: np.ndarray) -> np.ndarray:
        assert window.shape == (BIRDNET_WINDOW,), window.shape
        return self.audio.run(["predictions"], {"input": window[None].astype(np.float32)})[0][0]

    def expected(self, lat, lon, week) -> np.ndarray:
        x = np.array([[lat, lon, week]], dtype=np.float32)
        return self.geo.run(["probabilities"], {"input": x})[0][0]


class Perch:
    """Google Perch 2.0 (Apache-2.0), ONNX build from huggingface.co/tphakala/Perch-v2."""

    def __init__(self, perch_dir: Path, threads=2):
        self.sess = _session(perch_dir / "perch-v2-fp32-no-dft.onnx", threads)
        with open(perch_dir / "labels.txt", encoding="utf-8") as f:
            self.labels = [l.strip() for l in f][1:]  # first line is a header
        self.index = {n: i for i, n in enumerate(self.labels)}

    def run(self, audio: np.ndarray):
        """audio: 5 s at 32 kHz. Returns (embedding[1536], probabilities[n_classes])."""
        if len(audio) < PERCH_WINDOW:
            audio = np.pad(audio, (0, PERCH_WINDOW - len(audio)))
        emb, logits = self.sess.run(["embedding", "label"], {"inputs": audio[None, :PERCH_WINDOW].astype(np.float32)})
        lg = logits[0]
        p = np.exp(lg - lg.max())
        return emb[0], p / p.sum()


class _Head:
    """One logistic-regression head: standardise, linear layer, softmax."""

    def __init__(self, m):
        self.classes = m["classes"]
        self.mean = np.array(m["mean"], np.float32)
        self.scale = np.array(m["scale"], np.float32)
        self.coef = np.array(m["coef"], np.float32)
        self.intercept = np.array(m["intercept"], np.float32)

    def probs(self, x, classes):
        z = ((x - self.mean) / self.scale) @ self.coef.T + self.intercept
        if z.ndim == 0 or z.shape == ():  # two-class heads export a single logit
            z = np.array([-z, z])
        if len(self.classes) == 2 and z.shape[-1] == 1:
            z = np.array([-z[0], z[0]])
        p = np.exp(z - z.max())
        p /= p.sum()
        out = np.zeros(len(classes), np.float32)
        for c, v in zip(self.classes, p):
            out[classes.index(c)] = v
        return out


class CallType:
    """Call-type classifier exported by research/calltype/train.py (plain numbers, no sklearn).
    Format 2: a shared head averaged with a per-species head when the species has one."""

    def __init__(self, path: Path):
        m = json.loads(Path(path).read_text())
        self.classes = m["classes"]
        if m.get("format") == 2:
            self.pooled = _Head(m["pooled"])
            self.per_species = {sp: _Head(h) for sp, h in m["per_species"].items()}
            self.blend = float(m.get("blend", 0.5))
        else:  # format 1: a single head
            self.pooled = _Head(m)
            self.per_species = {}
            self.blend = 1.0

    def knows(self, scientific: str) -> bool:
        return scientific in self.per_species

    def predict(self, embedding: np.ndarray, scientific: str = ""):
        x = embedding.astype(np.float32)
        p = self.pooled.probs(x, self.classes)
        h = self.per_species.get(scientific)
        if h is not None:
            p = self.blend * p + (1 - self.blend) * h.probs(x, self.classes)
        return dict(zip(self.classes, np.round(p, 3).tolist()))
