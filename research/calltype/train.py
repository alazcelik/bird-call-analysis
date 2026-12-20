"""Step 3: train and test a call-type classifier on the Perch embeddings.

Evaluation is per recording (window probabilities averaged), with two honest splits:
  * recordist split: no recordist appears in both training and test, so the model can't
    score points by recognising a person's microphone, site or habits;
  * species split (leave one species out): tests whether call types are recognised on a
    species the classifier never saw, the question for a general "danger call" detector.

    python3 train.py MANIFEST.csv EMB_DIR OUT_MODEL.json [--min-logit 0]
"""
import argparse
import csv
import warnings
import json
import os
from collections import Counter, defaultdict

import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import classification_report, confusion_matrix, roc_auc_score
from sklearn.model_selection import StratifiedGroupKFold
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

CLASSES = ["song", "call", "alarm", "flight", "begging"]
warnings.filterwarnings("ignore", category=FutureWarning)  # sklearn's C -> alpha rename; C still works

# Optional: give the classifier the species name (one-hot). On the box the species is already
# known from BirdNET/Perch before the call type is asked, so this is information it really has.
SPECIES = []
SPECIES_WEIGHT = 3.0


def features(r):
    if not SPECIES:
        return r["emb"]
    onehot = np.zeros((len(r["emb"]), len(SPECIES)), np.float32)
    if r["species"] in SPECIES:
        onehot[:, SPECIES.index(r["species"])] = SPECIES_WEIGHT
    return np.hstack([r["emb"], onehot])


def load(manifest, emb_dir, min_logit):
    recs = []
    for r in csv.DictReader(open(manifest, encoding="utf-8")):
        p = os.path.join(emb_dir, f"{r['xc']}.npz")
        if not os.path.exists(p):
            continue
        z = np.load(p)
        emb, lg = z["emb"].astype(np.float32), z["species_logit"]
        keep = lg >= min_logit
        if not keep.any():  # species never clearly heard: the label probably isn't about this audio
            continue
        recs.append({**r, "emb": emb[keep]})
    return recs


def model():
    return make_pipeline(
        StandardScaler(),
        LogisticRegression(C=0.05, max_iter=3000, class_weight="balanced"),
    )


def fit_predict(train, test):
    X = np.concatenate([features(r) for r in train])
    y = np.concatenate([[CLASSES.index(r["cls"])] * len(r["emb"]) for r in train])
    m = model().fit(X, y)
    present = list(m.classes_)
    probs = []
    for r in test:
        p = np.zeros(len(CLASSES))
        p[present] = m.predict_proba(features(r)).mean(axis=0)
        probs.append(p)
    return probs


def report(title, recs, probs):
    y = [CLASSES.index(r["cls"]) for r in recs]
    preds = [int(np.argmax(p)) for p in probs]
    print(f"\n=== {title} ({len(recs)} recordings) ===")
    a = CLASSES.index("alarm")
    print("alarm-vs-rest AUC: %.2f" % roc_auc_score([v == a for v in y], [p[a] for p in probs]))
    print(classification_report(y, preds, labels=range(len(CLASSES)), target_names=CLASSES, digits=2, zero_division=0))
    print("confusion (rows = true, cols = predicted):", " ".join(f"{c[:5]:>6}" for c in CLASSES))
    for c, row in zip(CLASSES, confusion_matrix(y, preds, labels=range(len(CLASSES)))):
        print(f"  {c:>8}", " ".join(f"{v:6d}" for v in row))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("manifest")
    ap.add_argument("emb_dir")
    ap.add_argument("out_model")
    ap.add_argument("--min-logit", type=float, default=0.0, help="drop windows where Perch barely hears the species")
    ap.add_argument("--species-feature", action="store_true", help="also give the classifier the species name")
    ap.add_argument("--skip-species-split", action="store_true")
    a = ap.parse_args()

    recs = load(a.manifest, a.emb_dir, a.min_logit)
    print("recordings:", len(recs), dict(Counter(r["cls"] for r in recs)))
    print("species:", len({r["species"] for r in recs}), " recordists:", len({r["recordist"] for r in recs}))
    if a.species_feature:
        SPECIES.extend(sorted({r["species"] for r in recs}))

    # 1. Recordist split
    y = [r["cls"] for r in recs]
    groups = [r["recordist"] or r["xc"] for r in recs]
    probs = [None] * len(recs)
    for tr, te in StratifiedGroupKFold(n_splits=5, shuffle=True, random_state=0).split(recs, y, groups):
        p = fit_predict([recs[i] for i in tr], [recs[i] for i in te])
        for i, v in zip(te, p):
            probs[i] = v
    report("Unseen recordists (5-fold)" + (" + species known" if SPECIES else ""), recs, probs)
    print("\nper-species accuracy (unseen recordists):")
    by_sp0 = defaultdict(list)
    for i, r in enumerate(recs):
        by_sp0[r["species"]].append(i)
    for sp, idx in sorted(by_sp0.items()):
        acc = np.mean([int(np.argmax(probs[i])) == CLASSES.index(recs[i]["cls"]) for i in idx])
        print(f"  {sp:28s} {acc:.2f}  (n={len(idx)})")

    # 2. Leave one species out (species feature is useless here: the test species is never seen)
    by_sp = defaultdict(list)
    for i, r in enumerate(recs):
        by_sp[r["species"]].append(i)
    if not a.skip_species_split:
        probs2 = [None] * len(recs)
        for sp, te in by_sp.items():
            tr = [i for i in range(len(recs)) if recs[i]["species"] != sp]
            p = fit_predict([recs[i] for i in tr], [recs[i] for i in te])
            for i, v in zip(te, p):
                probs2[i] = v
        report("Unseen species (leave one species out)", recs, probs2)
        print("\nper-species accuracy (unseen species):")
        for sp, te in sorted(by_sp.items()):
            acc = np.mean([int(np.argmax(probs2[i])) == CLASSES.index(recs[i]["cls"]) for i in te])
            print(f"  {sp:28s} {acc:.2f}  (n={len(te)})")

    # Final model on everything, exported as plain numbers so the box needs no scikit-learn.
    # Format 2 = one shared ("pooled") head plus one head per species, averaged 50/50: the best
    # variant in compare.py (most accurate when it is sure). The box knows the species already.
    def head(rs):
        X = np.concatenate([r["emb"] for r in rs])
        yy = np.concatenate([[CLASSES.index(r["cls"])] * len(r["emb"]) for r in rs])
        m = model().fit(X, yy)
        sc, lr = m.named_steps["standardscaler"], m.named_steps["logisticregression"]
        return {
            "classes": [CLASSES[i] for i in lr.classes_],
            "mean": sc.mean_.round(5).tolist(), "scale": sc.scale_.round(5).tolist(),
            "coef": lr.coef_.round(5).tolist(), "intercept": lr.intercept_.round(5).tolist(),
        }

    SPECIES.clear()  # the exported heads take the embedding only
    per_species = {}
    for sp in sorted(by_sp):
        rs = [recs[i] for i in by_sp[sp]]
        if len({r["cls"] for r in rs}) >= 2:
            per_species[sp] = head(rs)
    json.dump({
        "format": 2,
        "classes": CLASSES,
        "input": "Perch 2.0 embedding (1536), 5 s window at 32 kHz",
        "blend": 0.5,
        "pooled": head(recs),
        "per_species": per_species,
        "trained_on": {"recordings": len(recs), "species": sorted(by_sp)},
        "data": "xeno-canto recordings via GBIF; mostly CC BY-NC: non-commercial use",
    }, open(a.out_model, "w"))
    print("\nsaved", a.out_model)


if __name__ == "__main__":
    main()
