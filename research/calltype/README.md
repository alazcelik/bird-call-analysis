# Call-type classifier

Tells a box what kind of sound a bird made: **song**, **call** (contact call), **alarm**, **flight** call
or **begging** (young asking for food, so a nest is near). It runs on the Perch 2.0 embedding the box
already computes, so it adds almost nothing to the load.

## Data

- 3,425 xeno-canto recordings of 20 common European songbirds, found through GBIF's copy of xeno-canto
  (no API key needed). 3,415 downloaded and decoded; 466 recordists.
- Up to 40 recordings per species and call type. Recordings with several types, or marked uncertain or
  mimicry, are left out.
- Most recordings are **CC BY-NC**, so the trained model is for **non-commercial use** only.

## Method

1. `collect.py`: builds the list of recordings (manifest.csv).
2. `embed.py`: downloads the first 60 s of each, runs Perch on 5 s windows and keeps the 3 windows where
   Perch hears the labelled species most clearly.
3. `train.py`: tests on recordists and species the model never saw, then exports the final model.
4. `compare.py`: compares classifier variants.

The box uses one shared classifier averaged 50/50 with a classifier for the species it heard.

## Results (3,415 recordings, tested on recordists the model never saw)

| | Accuracy | Alarm vs rest AUC | When ≥70% sure |
|---|---|---|---|
| Shared only | 0.56 | 0.79 | 58% of calls, 68% right |
| **Shared + per species (used)** | **0.60** | **0.82** | **49% of calls, 77% right** |
| Species never seen in training | 0.45 | 0.65 | not usable |

F1 per type (used model): song 0.71, begging 0.74, flight 0.68, alarm 0.52, call 0.39.

- Song, begging and flight calls are recognised well. Alarm and contact calls are often confused with
  each other; partly that is the labels themselves, since recordists don't agree where one ends.
- On species outside the 20 it is close to guessing, so the box only labels those 20 by default
  (`calltype_all_species = no`), and only reports a type when it is at least 70% sure.
- Accuracy varies a lot by species: Yellowhammer, Blackcap and Chaffinch ~0.7, Hooded Crow and
  Long-tailed Tit below 0.4.

## Reproducing

```
python3 research/calltype/collect.py manifest.csv
python3 research/calltype/embed.py manifest.csv <perch dir> emb --workers 6
python3 research/calltype/train.py manifest.csv emb box/models/calltype.json
python3 research/calltype/compare.py manifest.csv emb
```

Fingerprinting took about 85 minutes on 6 CPU cores; training takes a few minutes. No GPU is needed.

## Next steps

- Add the species that matter locally (more data per species helps most).
- Label clips from the box itself and retrain: recordings from the real microphone beat xeno-canto.
