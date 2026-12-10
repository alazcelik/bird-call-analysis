#!/usr/bin/env python3
"""Build app/src/main/assets/iucn_status.csv: IUCN Red List category per species.

Source: Wikidata (CC0), property P141 "IUCN conservation status", matched on the
scientific name (P225) of each species in the model's labels file. Names that are not
found on Wikidata (often recent genus changes) are retried through iNaturalist (global
"IUCN Red List" status, looked up by the label file's iNaturalist taxon ID) and then GBIF.

Usage: python3 scripts/build_iucn_status.py <labels.csv> <output.csv>
Run it again when the model (and so its species list) is updated.
"""
import csv
import json
import sys
import time
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

UA = {"User-Agent": "bird-call-analysis-build/1.0 (open-source research tool)"}
STATUS = {  # Wikidata item -> IUCN code
    "Q237350": "EX", "Q239509": "EW", "Q219127": "CR", "Q11394": "EN", "Q278113": "VU",
    "Q719675": "NT", "Q211005": "LC", "Q3245245": "DD",
}
GBIF = {
    "EXTINCT": "EX", "EXTINCT_IN_THE_WILD": "EW", "CRITICALLY_ENDANGERED": "CR", "ENDANGERED": "EN",
    "VULNERABLE": "VU", "NEAR_THREATENED": "NT", "LEAST_CONCERN": "LC", "DATA_DEFICIENT": "DD",
}


def get(url, data=None, tries=4):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, data=data, headers={**UA, "Accept": "application/json"})
            with urllib.request.urlopen(req, timeout=120) as r:
                return json.load(r)
        except Exception as e:  # noqa: BLE001
            if i == tries - 1:
                raise
            time.sleep(3 * (i + 1))


def wikidata(names):
    values = " ".join(json.dumps(n) for n in names)
    q = f"""SELECT ?name ?status WHERE {{
      VALUES ?name {{ {values} }}
      ?item wdt:P225 ?name ; wdt:P141 ?status .
    }}"""
    body = urllib.parse.urlencode({"query": q, "format": "json"}).encode()
    res = get("https://query.wikidata.org/sparql", data=body)
    out = {}
    for b in res["results"]["bindings"]:
        code = STATUS.get(b["status"]["value"].rsplit("/", 1)[-1])
        if code:
            out.setdefault(b["name"]["value"], code)
    return out


INAT_WORDS = {
    "extinct": "EX", "extinct in the wild": "EW", "critically endangered": "CR", "endangered": "EN",
    "vulnerable": "VU", "near threatened": "NT", "least concern": "LC", "data deficient": "DD",
}


def inaturalist(ids):
    """ids: {inat_id: scientific_name}. Returns {scientific_name: code}."""
    out = {}
    keys = list(ids)
    for i in range(0, len(keys), 30):
        chunk = keys[i : i + 30]
        res = get("https://api.inaturalist.org/v1/taxa/" + ",".join(chunk))
        for t in res.get("results", []):
            for s in t.get("conservation_statuses") or []:
                if s.get("authority") == "IUCN Red List" and s.get("place") is None:
                    st = (s.get("status") or "").strip()
                    code = st.upper() if st.upper() in STATUS.values() else INAT_WORDS.get(st.lower())
                    if code and str(t["id"]) in ids:
                        out[ids[str(t["id"])]] = code
        time.sleep(1.1)  # iNaturalist asks for <= 1 request/second
    return out


def gbif(name):
    try:
        m = get("https://api.gbif.org/v1/species/match?" + urllib.parse.urlencode({"name": name, "strict": "true"}))
        key = m.get("usageKey") if m.get("matchType") in ("EXACT", "FUZZY") else None
        if not key:
            return name, None
        r = get(f"https://api.gbif.org/v1/species/{key}/iucnRedListCategory")
        return name, GBIF.get(r.get("category"))
    except Exception:  # noqa: BLE001
        return name, None


def main(labels_path, out_path):
    with open(labels_path, encoding="utf-8", newline="") as f:
        rows = [r for r in csv.DictReader(f) if r["record_type"] == "species"]
    names = sorted({r["scientific_name"] for r in rows})
    inat_ids = {r["scientific_name"]: r["inat_id"] for r in rows if r.get("inat_id")}
    status = {}
    for i in range(0, len(names), 250):
        status.update(wikidata(names[i : i + 250]))
        print(f"wikidata {min(i + 250, len(names))}/{len(names)} -> {len(status)} found", file=sys.stderr)
        time.sleep(1)
    missing = {inat_ids[n]: n for n in names if n not in status and n in inat_ids}
    print(f"retrying {len(missing)} names via iNaturalist", file=sys.stderr)
    status.update(inaturalist(missing))
    missing = [n for n in names if n not in status]
    print(f"retrying {len(missing)} names via GBIF", file=sys.stderr)
    with ThreadPoolExecutor(8) as ex:
        for name, code in ex.map(gbif, missing):
            if code:
                status[name] = code
    with open(out_path, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f)
        w.writerow(["scientific_name", "iucn"])
        for n in names:
            if n in status:
                w.writerow([n, status[n]])
    print(f"wrote {len(status)} / {len(names)} statuses", file=sys.stderr)


if __name__ == "__main__":
    main(*sys.argv[1:3])
