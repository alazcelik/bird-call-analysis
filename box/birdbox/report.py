"""Daily report: species heard, threatened ones, call types and an hour-by-hour activity table
(the raw material for patterns such as dawn chorus timing and, over weeks, migration).

    python3 -m birdbox.report --data /var/lib/birdbox [--day 2026-12-18] [--csv out.csv]
"""
import argparse
import csv
import datetime as dt
import sqlite3
from pathlib import Path


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default="/var/lib/birdbox")
    ap.add_argument("--day", help="YYYY-MM-DD (default: today)")
    ap.add_argument("--csv", help="also write the encounters of that day to this CSV file")
    a = ap.parse_args(argv)
    day = dt.date.fromisoformat(a.day) if a.day else dt.date.today()
    t0 = dt.datetime.combine(day, dt.time()).timestamp()
    db = sqlite3.connect(Path(a.data) / "birdbox.sqlite")
    rows = db.execute(
        "SELECT common, scientific, grp, iucn, first_ts, detections, confidence, unusual, verdict, call_type"
        " FROM encounters WHERE first_ts >= ? AND first_ts < ? ORDER BY first_ts", (t0, t0 + 86400)).fetchall()
    print(f"birdbox report for {day}: {len(rows)} encounters")
    if not rows:
        return

    by_sp = {}
    for common, sci, grp, iucn, ts, n, conf, unusual, verdict, call in rows:
        s = by_sp.setdefault((common, sci, grp, iucn), {"enc": 0, "det": 0, "best": 0, "hours": [0] * 24,
                                                       "calls": {}, "verdicts": {}, "unusual": 0})
        s["enc"] += 1
        s["det"] += n
        s["best"] = max(s["best"], conf)
        s["hours"][dt.datetime.fromtimestamp(ts).hour] += 1
        s["unusual"] += unusual
        if call:
            s["calls"][call] = s["calls"].get(call, 0) + 1
        if verdict:
            s["verdicts"][verdict] = s["verdicts"].get(verdict, 0) + 1

    animals = {k: v for k, v in by_sp.items() if k[2] != "noise"}
    threatened = [k for k in animals if k[3] in ("CR", "EN", "VU", "EW")]
    print(f"{len(animals)} species, {len(threatened)} threatened\n")
    if threatened:
        print("THREATENED")
        for k in threatened:
            v = by_sp[k]
            print(f"  {k[0]} ({k[1]}, {k[3]}): {v['enc']} encounters, best {v['best']:.0%},"
                  f" Perch {v['verdicts'] or '-'}")
        print()

    print(f"{'species':32s} {'group':9s} {'IUCN':4s} {'enc':>4s} {'best':>5s}  activity by hour 00..23")
    for k, v in sorted(by_sp.items(), key=lambda kv: -kv[1]["enc"]):
        bar = "".join(" " if h == 0 else "." if h == 1 else ":" if h < 4 else "#" for h in v["hours"])
        print(f"{k[0][:32]:32s} {k[2]:9s} {k[3]:4s} {v['enc']:4d} {v['best']:5.0%}  |{bar}|")
    calls = {}
    for v in animals.values():
        for c, n in v["calls"].items():
            calls[c] = calls.get(c, 0) + n
    if calls:
        print("\ncall types (experimental):", ", ".join(f"{c} {n}" for c, n in sorted(calls.items(), key=lambda x: -x[1])))

    if a.csv:
        with open(a.csv, "w", newline="", encoding="utf-8") as f:
            w = csv.writer(f)
            w.writerow(["time", "common", "scientific", "group", "iucn", "detections", "confidence", "unusual", "verdict", "call_type"])
            for common, sci, grp, iucn, ts, n, conf, unusual, verdict, call in rows:
                w.writerow([dt.datetime.fromtimestamp(ts).isoformat(timespec="seconds"), common, sci, grp, iucn, n,
                            round(conf, 3), unusual, verdict or "", call or ""])
        print("\nwrote", a.csv)


if __name__ == "__main__":
    main()
