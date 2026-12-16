"""Compare classifier variants on the same honest split (no recordist in both train and test).

    python3 compare.py MANIFEST.csv EMB_DIR

For each variant: accuracy, macro F1, alarm-vs-rest AUC, and the trade-off the box uses:
how often the classifier is >= 70 % sure ("coverage") and how accurate it is then.
"""
import sys
import warnings
from collections import defaultdict

import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.metrics import f1_score, roc_auc_score
from sklearn.model_selection import StratifiedGroupKFold
from sklearn.neural_network import MLPClassifier
from sklearn.pipeline import make_pipeline
from sklearn.preprocessing import StandardScaler

from train import CLASSES, load

warnings.filterwarnings("ignore")


def logreg(C):
    return lambda: make_pipeline(StandardScaler(), LogisticRegression(C=C, max_iter=3000, class_weight="balanced"))


def mlp():
    return make_pipeline(StandardScaler(), MLPClassifier(hidden_layer_sizes=(256,), alpha=1e-2, early_stopping=True,
                                                         max_iter=300, random_state=0))


def xy(recs):
    X = np.concatenate([r["emb"] for r in recs])
    y = np.concatenate([[CLASSES.index(r["cls"])] * len(r["emb"]) for r in recs])
    return X, y


def predict(m, recs):
    out = []
    for r in recs:
        p = np.zeros(len(CLASSES))
        p[list(m.classes_)] = m.predict_proba(r["emb"]).mean(axis=0)
        out.append(p)
    return out


def pooled(factory):
    def run(train, test):
        return predict(factory().fit(*xy(train)), test)
    return run


def per_species(factory, blend=0.0, pooled_factory=None):
    """One classifier per species (the box knows the species); optionally blended with a pooled one."""
    def run(train, test):
        pool = pooled_factory().fit(*xy(train)) if blend else None
        by_sp = defaultdict(list)
        for r in train:
            by_sp[r["species"]].append(r)
        models = {}
        for sp, rs in by_sp.items():
            if len({r["cls"] for r in rs}) >= 2:
                models[sp] = factory().fit(*xy(rs))
        out = []
        for r in test:
            m = models.get(r["species"])
            p = predict(m, [r])[0] if m is not None else np.full(len(CLASSES), 1 / len(CLASSES))
            if pool is not None:
                p = (1 - blend) * p + blend * predict(pool, [r])[0]
            out.append(p)
        return out
    return run


def evaluate(name, run, recs, folds):
    probs = [None] * len(recs)
    for tr, te in folds:
        for i, p in zip(te, run([recs[i] for i in tr], [recs[i] for i in te])):
            probs[i] = p
    y = np.array([CLASSES.index(r["cls"]) for r in recs])
    P = np.array(probs)
    pred = P.argmax(1)
    sure = P.max(1) >= 0.7
    a = CLASSES.index("alarm")
    per_class = f1_score(y, pred, average=None, labels=range(len(CLASSES)))
    print(f"{name:34s} acc {np.mean(pred == y):.2f}  F1 {f1_score(y, pred, average='macro'):.2f}"
          f"  alarmAUC {roc_auc_score(y == a, P[:, a]):.2f}"
          f"  | >=70% sure: {sure.mean():.0%} of calls, {np.mean(pred[sure] == y[sure]) if sure.any() else 0:.2f} acc"
          f"  | F1 " + " ".join(f"{c[:4]} {v:.2f}" for c, v in zip(CLASSES, per_class)), flush=True)


def main():
    recs = load(sys.argv[1], sys.argv[2], 0.0)
    print(len(recs), "recordings,", len({r["species"] for r in recs}), "species\n")
    y = [r["cls"] for r in recs]
    groups = [r["recordist"] or r["xc"] for r in recs]
    folds = list(StratifiedGroupKFold(n_splits=5, shuffle=True, random_state=0).split(recs, y, groups))
    evaluate("pooled logreg C=0.05", pooled(logreg(0.05)), recs, folds)
    evaluate("pooled logreg C=0.01", pooled(logreg(0.01)), recs, folds)
    evaluate("pooled logreg C=0.2", pooled(logreg(0.2)), recs, folds)
    evaluate("pooled MLP", pooled(mlp), recs, folds)
    evaluate("per-species logreg C=0.05", per_species(logreg(0.05)), recs, folds)
    evaluate("per-species + pooled (50/50)", per_species(logreg(0.05), 0.5, logreg(0.05)), recs, folds)


if __name__ == "__main__":
    main()
