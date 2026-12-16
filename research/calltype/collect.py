"""Step 1: build a manifest of xeno-canto recordings labelled with one call type.

Uses GBIF's copy of the xeno-canto dataset (no API key needed): each occurrence has
`behavior` (xeno-canto's "type" field), the audio URL, the licence and the recordist.
Only recordings whose type maps to exactly one of our classes are kept.

    python3 collect.py OUT.csv [--per-class 40] [--species-file species.txt]
"""
import argparse
import csv
import json
import time
import urllib.parse
import urllib.request

DATASET = "b1047888-ae52-4179-9dd5-5448ea342a24"  # Xeno-canto bird sounds on GBIF
UA = "bird-calltype-research/0.1"

# xeno-canto type -> our class. Anything else (subsong, imitation, uncertain, ...) is ignored.
CLASS_OF = {
    "song": "song", "dawn song": "song",
    "call": "call",
    "alarm call": "alarm", "evening alarm": "alarm", "distress call": "alarm",
    "flight call": "flight", "nocturnal flight call": "flight",
    "begging call": "begging",
}
CLASSES = ["song", "call", "alarm", "flight", "begging"]

# Common species in Turkey with plenty of xeno-canto recordings of several call types.
DEFAULT_SPECIES = [
    "Parus major", "Cyanistes caeruleus", "Turdus merula", "Turdus philomelos",
    "Erithacus rubecula", "Fringilla coelebs", "Garrulus glandarius", "Pica pica",
    "Sitta europaea", "Troglodytes troglodytes", "Phylloscopus collybita", "Sylvia atricapilla",
    "Aegithalos caudatus", "Dendrocopos major", "Hirundo rustica", "Passer domesticus",
    "Sturnus vulgaris", "Carduelis carduelis", "Emberiza citrinella", "Corvus cornix",
]


def gbif(params):
    url = "https://api.gbif.org/v1/occurrence/search?" + urllib.parse.urlencode(params)
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    for attempt in range(5):
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.load(r)
        except Exception:
            time.sleep(5 * (attempt + 1))
    raise RuntimeError("GBIF request failed: " + url)


def classes_of(behavior: str) -> set:
    types = {t.strip().lower().rstrip(".") for t in (behavior or "").split(",") if t.strip()}
    return {CLASS_OF[t] for t in types if t in CLASS_OF}, types


def audio_url(rec):
    media = [m for m in rec.get("media", []) if m.get("type") == "Sound" or str(m.get("format", "")).startswith("audio")]
    mp3 = [m for m in media if m.get("format") == "audio/mpeg"]
    pick = (mp3 or media or [None])[0]
    return pick and pick.get("identifier"), pick and pick.get("format")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("out")
    ap.add_argument("--per-class", type=int, default=40, help="max recordings per species and class")
    ap.add_argument("--max-records", type=int, default=3000, help="max GBIF records scanned per species")
    ap.add_argument("--species-file")
    a = ap.parse_args()
    species = DEFAULT_SPECIES
    if a.species_file:
        species = [l.strip() for l in open(a.species_file, encoding="utf-8") if l.strip() and not l.startswith("#")]

    rows = []
    for sp in species:
        got = {c: 0 for c in CLASSES}
        offset = 0
        while offset < a.max_records and any(v < a.per_class for v in got.values()):
            d = gbif({"datasetKey": DATASET, "scientificName": sp, "mediaType": "Sound", "limit": 300, "offset": offset})
            for r in d["results"]:
                cls, types = classes_of(r.get("behavior"))
                # One class only, and no "uncertain"/"imitation" mixed in: cleaner labels.
                if len(cls) != 1 or types & {"uncertain", "imitation", "mimicry"}:
                    continue
                c = cls.pop()
                if got[c] >= a.per_class:
                    continue
                url, fmt = audio_url(r)
                if not url:
                    continue
                got[c] += 1
                rows.append({
                    "xc": r.get("catalogNumber"), "species": sp, "cls": c, "types": "|".join(sorted(types)),
                    "url": url, "format": fmt, "license": r.get("license", ""),
                    "recordist": r.get("recordedBy", ""), "country": r.get("countryCode", ""),
                    "month": r.get("month", ""),
                })
            if d.get("endOfRecords"):
                break
            offset += 300
            time.sleep(0.5)
        print(f"{sp:28s} " + "  ".join(f"{c}={got[c]}" for c in CLASSES), flush=True)

    with open(a.out, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        w.writerows(rows)
    print("total", len(rows))


if __name__ == "__main__":
    main()
