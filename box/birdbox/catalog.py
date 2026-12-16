"""Species list (model output order) with sound group and global IUCN Red List status."""
import csv
from dataclasses import dataclass
from pathlib import Path

THREATENED = {"CR", "EN", "VU", "EW"}
THREAT_SOUNDS = {"Gun", "Chainsaw", "Explosion", "Fire", "Fireworks", "Sawing"}


@dataclass(frozen=True)
class Species:
    ix: int
    scientific: str
    common: str
    code: str        # eBird code when there is one, else "#<ix>": used in short radio messages
    group: str       # bird | amphibian | insect | mammal | human | noise
    geo_ix: int
    iucn: str

    @property
    def threatened(self) -> bool:
        return self.group != "noise" and self.iucn in THREATENED

    @property
    def threat_sound(self) -> bool:
        return self.group == "noise" and self.common in THREAT_SOUNDS

    @property
    def animal(self) -> bool:
        return self.group in ("bird", "amphibian", "insect", "mammal")


def _group(taxon: str, scientific: str) -> str:
    return {
        "Aves": "bird", "Amphibia": "amphibian", "Insecta": "insect",
    }.get(taxon) or ("human" if scientific == "Homo sapiens" else "mammal" if taxon == "Mammalia" else "noise")


class Catalog:
    def __init__(self, species):
        self.all = species
        self.by_scientific = {s.scientific: s for s in species}
        self.human_ix = next((s.ix for s in species if s.group == "human"), -1)

    def __getitem__(self, ix):
        return self.all[ix]

    def __len__(self):
        return len(self.all)

    @staticmethod
    def load(labels_csv, iucn_csv=None) -> "Catalog":
        status = {}
        iucn_csv = iucn_csv or Path(__file__).with_name("iucn_status.csv")
        if Path(iucn_csv).exists():
            with open(iucn_csv, encoding="utf-8", newline="") as f:
                for row in csv.DictReader(f):
                    status[row["scientific_name"]] = (row.get("iucn") or "NE").strip().upper()
        out = []
        with open(labels_csv, encoding="utf-8", newline="") as f:
            for r in csv.DictReader(f):
                sci = r["scientific_name"]
                group = _group(r["taxon_group"], sci)
                ix = int(r["ix"])
                out.append(Species(
                    ix=ix, scientific=sci,
                    common=r.get("common_name_en") or r.get("common_name") or sci,
                    code=(r.get("ebird_code") or "").strip() or f"#{ix}",
                    group=group,
                    geo_ix=int(r["geo_ix"]) if r.get("geo_ix", "").strip().lstrip("-").isdigit() else -1,
                    iucn=status.get(sci, "NE") if group in ("bird", "amphibian", "insect", "mammal") else "NE",
                ))
        out.sort(key=lambda s: s.ix)
        return Catalog(out)
