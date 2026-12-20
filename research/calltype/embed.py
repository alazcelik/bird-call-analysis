"""Step 2: turn each recording into Perch 2.0 embeddings of the windows where the species calls.

For every manifest row: download the audio (streamed to a temp file, deleted afterwards),
decode the first 60 s to 32 kHz mono with ffmpeg, run Perch on 5 s windows (2.5 s hop), and
keep the TOP_K windows with the highest Perch score for the labelled species. That drops
silence and other birds, which is most of the label noise in recording-level types.

    python3 embed.py MANIFEST.csv PERCH_DIR OUT_DIR [--workers 4]

PERCH_DIR holds perch-v2-fp32-no-dft.onnx and labels.txt (https://huggingface.co/tphakala/Perch-v2).
Output: OUT_DIR/<xc>.npz with emb [k,1536], species_logit [k], plus OUT_DIR/done.csv.
"""
import argparse
import concurrent.futures as cf
import csv
import os
import subprocess
import tempfile
import threading
import time
import urllib.request

import numpy as np
import onnxruntime as ort

SR = 32_000
WIN = 5 * SR
HOP = WIN // 2
MAX_S = 60
TOP_K = 3
UA = "bird-calltype-research/0.1"
# Only the first MAX_S seconds are used, so stop downloading after this much
# (a minute of 48 kHz stereo WAV is ~11.5 MB; truncated WAV/MP3 still decode fine).
MAX_BYTES = 12_000_000


def download(url, path):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=120) as r, open(path, "wb") as f:
        n = 0
        while True:
            b = r.read(1 << 16)
            if not b:
                break
            f.write(b)
            n += len(b)
            if n >= MAX_BYTES:
                break


def decode(path):
    out = subprocess.run(
        ["ffmpeg", "-v", "error", "-nostdin", "-t", str(MAX_S), "-i", path, "-ac", "1", "-ar", str(SR), "-f", "f32le", "-"],
        capture_output=True, timeout=300,
    )
    if out.returncode != 0:
        raise ValueError(out.stderr.decode(errors="replace")[:200])
    return np.frombuffer(out.stdout, dtype="<f4").copy()


def windows(a):
    if len(a) < WIN:
        a = np.pad(a, (0, WIN - len(a)))
    starts = range(0, len(a) - WIN + 1, HOP)
    return np.stack([a[s:s + WIN] for s in starts])


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("manifest")
    ap.add_argument("perch_dir")
    ap.add_argument("out_dir")
    ap.add_argument("--workers", type=int, default=4, help="parallel downloads")
    a = ap.parse_args()
    os.makedirs(a.out_dir, exist_ok=True)

    labels = [l.strip() for l in open(os.path.join(a.perch_dir, "labels.txt"), encoding="utf-8")][1:]  # first line is a header
    index = {n: i for i, n in enumerate(labels)}
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = os.cpu_count() or 4
    sess = ort.InferenceSession(os.path.join(a.perch_dir, "perch-v2-fp32-no-dft.onnx"), opts, providers=["CPUExecutionProvider"])
    model_lock = threading.Lock()

    rows = list(csv.DictReader(open(a.manifest, encoding="utf-8")))
    done_path = os.path.join(a.out_dir, "done.csv")
    done = set()
    if os.path.exists(done_path):
        done = {r["xc"] for r in csv.DictReader(open(done_path, encoding="utf-8"))}
    todo = [r for r in rows if r["xc"] not in done]
    print(f"{len(rows)} in manifest, {len(done)} done, {len(todo)} to do", flush=True)

    done_f = open(done_path, "a", newline="", encoding="utf-8")
    dw = csv.DictWriter(done_f, fieldnames=["xc", "status", "windows", "best_logit"])
    if not done:
        dw.writeheader()
    write_lock = threading.Lock()

    def work(r):
        status, nwin, best = "ok", 0, ""
        with tempfile.TemporaryDirectory() as td:
            try:
                p = os.path.join(td, "audio")
                download(r["url"], p)
                audio = decode(p)
                if len(audio) < SR:
                    raise ValueError("shorter than 1 s")
                w = windows(audio)
                with model_lock:
                    out = sess.run(["embedding", "label"], {"inputs": w})
                emb, logits = out
                ix = index.get(r["species"])
                if ix is not None:
                    score = logits[:, ix]
                else:  # name not in Perch's taxonomy: fall back to the loudest windows
                    score = np.sqrt((w ** 2).mean(axis=1))
                top = np.argsort(-score)[:TOP_K]
                np.savez_compressed(
                    os.path.join(a.out_dir, f"{r['xc']}.npz"),
                    emb=emb[top].astype(np.float16), species_logit=score[top].astype(np.float32),
                )
                nwin, best = len(top), f"{float(score[top[0]]):.2f}"
            except Exception as e:  # keep going; record why
                status = "error:" + str(e)[:80].replace(",", ";")
        with write_lock:
            dw.writerow({"xc": r["xc"], "status": status, "windows": nwin, "best_logit": best})
            done_f.flush()
        return status

    t0 = time.time()
    n_ok = 0
    with cf.ThreadPoolExecutor(a.workers) as ex:
        for i, st in enumerate(ex.map(work, todo), 1):
            n_ok += st == "ok"
            if i % 50 == 0 or i == len(todo):
                print(f"{i}/{len(todo)} ok={n_ok} {time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
