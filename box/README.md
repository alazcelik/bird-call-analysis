# birdbox: sound camera trap for a small Linux board

birdbox turns a single-board computer and a microphone into an unattended acoustic monitor. It is the sound version of a camera trap (*fotokapan*). It runs on, for example, an Orange Pi Zero 3 (4 GB) with a USB microphone or a DJI Mic receiver.

- **Recognises** about 9,000 bird species and many mammals, frogs/toads and insects with BirdNET+ V3.0. It also detects threat sounds (gun, chainsaw, fire…).
- **Knows what to expect** at its location in the current week (BirdNET geo-model) and marks unusual species.
- **Double-checks** every detection with a second, independent model (Google Perch 2.0): *confirmed*, *likely* or *disputed*.
- **Labels the call type** of birds (song / call / alarm / flight / begging) for 20 common songbirds. Experimental: it reports a type only when at least 70% sure, and is then right about 77% of the time (see `research/calltype/README.md`).
- **Keeps a field log** (SQLite) with a clip of every encounter, including 3 s from before the call.
- **Sends short alerts** for threatened species, threat sounds and your watch list to an ESP32 + LoRa radio over a serial port.
- **Daily report** with an hour-by-hour activity table for every species.

Everything runs offline on the board.

## Hardware

| Part | Notes |
|---|---|
| Orange Pi Zero 3 (4 GB), or any 64-bit board with ≥ 2 GB | ~1.2 GB RAM is used with both models. With 1 GB, set `verify = no` |
| microSD 64 GB "high endurance" | |
| Microphone | USB microphone, USB sound card + electret capsule, or DJI Mic receiver (USB-C → USB-A adapter). Turn off any noise cancellation |
| Power | 5 V 3 A supply, or a 20,000 mAh power bank (~1 day) |
| Optional: ESP32 + LoRa (e.g. Heltec V3) | Connected to a UART: Pi TX → ESP32 RX, Pi RX → ESP32 TX, GND–GND (3.3 V both sides) |

## Install

On the board (64-bit Debian/Ubuntu-based OS, internet needed once):

```bash
git clone https://github.com/alazcelik/bird-call-analysis.git
cd bird-call-analysis/box
sudo ./install.sh
```

Then:

1. Run `arecord -l` to find the microphone's card number.
2. In `/etc/birdbox.ini`, set `input = plughw:<card>`, your `latitude`/`longitude`, and optionally the `serial_port`.
3. Start it with `sudo systemctl start birdbox` and watch it with `journalctl -u birdbox -f`.

The installer downloads the models with checksum checks:

- BirdNET+ V3.0 from Zenodo, ~70 MB.
- Perch 2.0 from Hugging Face, ~410 MB.

Both models are Apache-2.0.

## Radio messages

Each message is one line, under 60 bytes, so it fits one LoRa packet. The ESP32 forwards the line unchanged. See `birdbox/link.py` for the full format.

```
$BB,D,1797452109,waldra1,69,EN,UL,alarm*39     species alert: Northern Bald Ibis, 69 %, Endangered, Unusual here, Likely (Perch)
$BB,T,1797452300,Gun,81*5A                     threat sound
$BB,H,1797452087,120,14,1,37*4C                heartbeat: up 120 min, 14 species / 1 threatened / 37 encounters today
```

## Test without hardware

```bash
python3 -m unittest discover -s tests                       # logic tests
python3 -m birdbox.main --config my.ini --input recording.wav   # run on a file instead of a microphone
python3 -m birdbox.report --data <data_dir>                 # report
```

## Limits

- Bats are ultrasonic. They need an ultrasonic microphone and a much higher sample rate.
- Confidence is not a probability of being right. Check threatened-species records by listening to the clip.
- Red List categories are global, not Turkey's national list.
- Exact locations of threatened species are sensitive. Share them only with conservation authorities.
