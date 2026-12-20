# BirdBox ↔ phone protocol (v1)

The phone app talks to the box over **Bluetooth Classic RFCOMM** (default) or **TCP** (same messages,
for Wi-Fi and testing).

| Transport | How to reach it |
|---|---|
| Bluetooth | RFCOMM, SDP service UUID `8f3c2a71-5b9e-4d1a-9c47-2e6b8d0f1a35`, service name `BirdBox`. Android: `device.createInsecureRfcommSocketToServiceRecord(UUID)`; no pairing needed. The box is discoverable with a name starting `BirdBox`. |
| TCP | port `8765` on the box's IP (config `tcp_port`). |

## Framing

UTF-8 JSON, **one object per line** (`\n`-terminated), both directions. Lines are at most 256 KiB.

- Request: `{"id": 7, "cmd": "status", ...args}`. `id` is a client-chosen integer, the request id
  (never a capture id: commands about one capture take it as `capture`).
- Reply: `{"id": 7, "ok": true, ...result}` or `{"id": 7, "ok": false, "error": "bad_code", "message": "..."}`.
- Push (no `id`), sent only after a successful `hello`: `{"push": "event", "event": {...}}` when a capture is
  created or updated, and `{"push": "status", "status": {...}}` every 5 s.

Error codes: `bad_code`, `need_hello`, `unknown_cmd`, `not_found`, `bad_args`, `internal`.

## Commands

### `hello`
Args: `code` (string, the 4-digit pairing code shown on the box screen), `client` (string), `version` (int, 1).
Reply: `box` = `{name, id, version, protocol: 1}` and `status` (below). Wrong code → `bad_code`.
Every other command needs a successful `hello` on the same connection first (`need_hello`).

### `status`
Reply `status`:
```json
{
  "time": 1797453793.2, "time_ok": true, "uptime_s": 5321,
  "recording": true, "paused": false,
  "mic": {"ok": true, "name": "DJI MIC MINI"},
  "level_db": -48.5,
  "latitude": 39.93, "longitude": 32.85, "location_source": "phone",
  "today": {"captures": 41, "species": 12, "threatened": 1, "unknown": 3},
  "total_captures": 230,
  "last_event": { /* event or null */ },
  "disk_free_mb": 20480, "cpu_temp_c": 51.2,
  "power_ok": true, "power_warning": false,
  "clients": 1,
  "settings": {"threshold": 0.5, "watch_list": ["Canis lupus"], "unknown_sounds": true, "other_animals": true}
}
```
`time_ok` is false when the clock was never synced (no internet, no phone): timestamps may be wrong.
`power_ok` false = under-voltage right now; `power_warning` = under-voltage happened since boot.

### `events`
Args: `after_id` (int, default 0), `limit` (int, default 100, max 500).
Reply: `events` (ascending `id`), `more` (bool). Event:
```json
{
  "id": 12, "kind": "species",            // "species" | "threat" (gunshot, chainsaw...) | "unknown"
  "scientific": "Geronticus eremita", "common": "Northern Bald Ibis",
  "group": "bird",                        // bird, mammal, amphibian, insect, noise, unknown
  "iucn": "EN",                           // "" if none
  "first_ts": 1797453815.0, "last_ts": 1797453840.0,
  "detections": 6, "confidence": 0.69, "possible": false, "unusual": true, "geo_prob": 0.0,
  "verdict": "likely",                    // confirmed | likely | disputed | n/a | "" (not checked yet)
  "perch_top": "Mallard 0.71, Northern Bald Ibis 0.36",
  "call_type": "flight", "call_type_prob": 0.81,   // "" / null when none
  "watch": false, "alerted": true,
  "clip": true, "clip_s": 8.0
}
```
An event is pushed again when it is updated (more detections, Perch verdict, clip saved).

### `thumb`
Args: `capture` (the event's `id`). Reply: `format` (`"jpeg"`), `image` (base64, ~15–20 KB): a 400×160
spectrogram of the clip (0–12 kHz, time left→right). Any image decoder (BitmapFactory) reads it.
`not_found` if the capture has no clip.

### `clip`
Args: `capture` (the event's `id`), `offset` (bytes, default 0), `size` (default 49152, max 131072).
Reply: `format` (`"webm-opus"`), `total` (bytes), `offset`, `data` (base64). Repeat with a growing
`offset` until `offset + len(data) >= total`. About 4 KB per second of audio.

### `set`
Any of: `paused` (bool), `threshold` (0.1–0.95), `watch_list` (list of scientific names),
`unknown_sounds` (bool), `latitude` + `longitude` (floats, from the phone's GPS), `time` (unix seconds:
the box sets its clock from it when its own clock is not synced).
Reply: `status`. Settings are kept across restarts.

### `summary`
Args: `day` (`YYYY-MM-DD`, box local time; default today).
Reply: `day`, `species`: list of `{scientific, common, group, iucn, captures, best, hours: [24 ints]}`
sorted by captures, `call_types`: `{song: 3, ...}`, `unknown`: int.
