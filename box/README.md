# birdbox: sound camera trap for a Raspberry Pi

birdbox turns a Raspberry Pi and a microphone into an unattended acoustic monitor: the sound version of a camera trap (*fotokapan*). It listens all the time and captures every animal it hears, with a short recording, and loud sounds nothing recognises too. A small screen on the box shows what is happening; the phone app connects over Bluetooth to browse the captures and listen to them.

- **Recognises** about 9,000 bird species and many mammals, frogs/toads and insects (BirdNET+ V3.0), plus threat sounds (gun, chainsaw, fire…).
- **Captures unidentified sounds** too, like a camera trap triggered by motion: anything clearly louder than the background that no model recognised.
- **Knows what to expect** at its location this week and marks unusual species.
- **Double-checks** every detection with a second model (Google Perch 2.0): *confirmed*, *likely* or *disputed*.
- **Labels the call type** of 20 common songbirds (song / call / alarm / flight / begging). Experimental: reported only when at least 70% sure, then right about 77% of the time (`research/calltype/README.md`).
- **Screen dashboard** (Waveshare 3.5" (A)): live spectrogram, today's counts, latest captures, a flashing alert for threatened species, the pairing code and health (temperature, disk, power).
- **Phone link** over Bluetooth (or Wi-Fi): the app's **Box** tab shows a gallery of captures, plays the clips, shows a day report, and sends the phone's time and GPS position to the box. See `PROTOCOL.md`.
- Everything runs offline.

## Your setup

| Part | Notes |
|---|---|
| Raspberry Pi 4 (8 GB) | Plenty: both models use ~1.2 GB. A heatsink or fan case helps in a closed box. |
| microSD, 32 GB or more | "High endurance" cards last longer when recording 24/7. |
| Waveshare 3.5" RPi LCD (A) | Plugs onto the 40 GPIO pins (pin 1 to pin 1, screen over the board). |
| DJI Mic Mini 2 | Receiver in a USB port of the Pi (USB-C to USB-A adapter). Transmitter clipped outside, within ~20 m. **Turn noise cancellation off.** |
| Power bank | 5 V **3 A** output (USB-C PD or a 3 A USB-A port) and a good cable. The Pi 4 + screen + receiver use about 4–5 W, so a 20,000 mAh bank lasts roughly **10–14 hours**; for a full 24 hours use ~40,000 mAh or swap banks. If the screen shows **LOW POWER**, the bank or cable is too weak. |

The DJI transmitter runs ~11 h per charge: swap in the second transmitter (they are both paired to the receiver) or charge it from the case during the day.

## Set up the Pi (over SSH)

### 1. Prepare the SD card (on your computer)

1. Install **Raspberry Pi Imager** and choose **Raspberry Pi 4** → **Raspberry Pi OS Lite (64-bit)**.
2. In the settings (the gear / "Edit settings"):
   - hostname: `tarlaibase` (this Pi is shared with other projects; birdbox is one service on it)
   - username and password, e.g. `pi` and a password you choose
   - your Wi-Fi name and password (home or phone hotspot: needed for the install, not afterwards)
   - **Services → Enable SSH** (password authentication)
3. Write the card, put it in the Pi, attach the screen, power it on and wait ~2 minutes.

### 2. Connect and install

From a terminal on your computer (Windows PowerShell, macOS or Linux):

```bash
ssh pi@tarlaibase.local
```

Replace `pi` with the username you chose in the Imager. If `tarlaibase.local` is not found, look up the Pi's IP address in your router or phone hotspot and use `ssh pi@<ip>`.

On the Pi:

```bash
sudo apt-get update && sudo apt-get install -y git
```

```bash
git clone --depth 1 https://github.com/alazcelik/bird-call-analysis.git
```

```bash
cd bird-call-analysis/box && sudo ./install.sh
```

(Until the box code is merged into `main`, clone with `-b claude/charming-faraday-6h9nr5` added.)

The installer takes 5–15 minutes. It installs the packages, downloads the models (~500 MB, checksum-checked), sets up Bluetooth, adds the screen driver and starts birdbox. Then reboot once so the screen turns on:

```bash
sudo reboot
```

To update later: `cd bird-call-analysis && git pull && cd box && sudo ./install.sh` (settings and recordings are kept).

### 3. Check it

```bash
journalctl -u birdbox -f
```

You should see `audio input: DJI MIC MINI` (or similar), `Bluetooth on: discoverable as 'tarlaibase'`, `screen: /dev/fb1 480x320` and the pairing code. `arecord -l` lists the microphones the Pi sees.

## Using it with the phone

1. Open the app → **Box** tab. The box appears under the Pi's Bluetooth name, **tarlaibase** (no Bluetooth pairing needed). To show it as "BirdBox" instead, set `bluetooth_alias = BirdBox` in `/etc/birdbox.ini`.
2. Enter the **4-digit code** shown at the bottom left of the box's screen.
3. The phone sends its time and GPS position to the box (the Pi has no clock battery or GPS), then syncs the captures. New captures appear live while connected.

The box keeps recording when the phone is away or the app is closed. The phone's own field log is separate and unchanged.

On the same Wi-Fi you can also connect by IP (port 8765), e.g. when the Pi is on your phone's hotspot.

## Screen

**Raspberry Pi OS with desktop, screen already working** (e.g. set up with Waveshare's tools): the installer leaves the screen driver alone. The desktop keeps the screen, and the dashboard opens as a full-screen window after login (`birdbox-screen` opens it by hand; double-click or Escape closes it, recording continues).

**Raspberry Pi OS Lite:** the installer adds the driver for the Waveshare 3.5" (A) to `/boot/firmware/config.txt` (a copy of the original is kept as `config.txt.before-birdbox`):

```
dtparam=spi=on
dtoverlay=piscreen,speed=16000000,rotate=90
```

- **Upside down:** set `display_rotate = 180` in `/etc/birdbox.ini` and run `sudo systemctl restart birdbox`.
- **Stays white or black:** check the line above is there (`sudo nano /boot/firmware/config.txt`) and that after a reboot `cat /sys/class/graphics/fb*/name` lists `fb_ili9486`. Some batches need Waveshare's own overlay instead: download `waveshare35a.dtbo` from Waveshare's LCD-show repository into `/boot/firmware/overlays/` and replace the `dtoverlay=piscreen…` line with `dtoverlay=waveshare35a`.
- The text console is turned off on the screens while birdbox runs; use SSH.
- **Touch is switched off** by the installer (birdbox doesn't use it, and a cracked touch layer sends phantom taps that steal keyboard focus). To keep it: `sudo ./install.sh --keep-touch`. To undo by hand: `sudo rm /etc/modprobe.d/birdbox-no-touch.conf` and reboot.

## Settings

`/etc/birdbox.ini` (comments explain each one). After changes: `sudo systemctl restart birdbox`. The phone can change the threshold, unknown-sound capture, watch list and pause/resume; those are saved in `/var/lib/birdbox/state.json`.

Recordings and the database are in `/var/lib/birdbox`. To copy everything to your computer:

```bash
scp -r pi@tarlaibase.local:/var/lib/birdbox ./birdbox-data
```

Daily report on the Pi: `sudo /opt/birdbox/venv/bin/python -m birdbox.report --data /var/lib/birdbox`.

## Optional: ESP32 + LoRa

Short alert messages can go to an ESP32 + LoRa radio on the Pi's serial port (`serial_port = /dev/serial0`; enable the serial port in `raspi-config` and wire Pi TX → ESP32 RX, Pi RX → ESP32 TX, GND–GND). Format, one line per message (see `birdbox/link.py`):

```
$BB,D,1797452109,waldra1,69,EN,UL,alarm*39     species alert: Northern Bald Ibis, 69 %, Endangered, Unusual here, Likely (Perch)
$BB,T,1797452300,Gun,81*5A                     threat sound
$BB,H,1797452087,120,14,1,37*4C                heartbeat: up 120 min, 14 species / 1 threatened / 37 captures today
```

## Test without hardware

```bash
python3 -m unittest discover -s tests
python3 -m birdbox.main --config my.ini --input recording.wav --keep-running
```

The second command runs the box on a recording and keeps the phone link up afterwards, so the app can connect over Wi-Fi (TCP 8765) to a laptop. With `display = png:/tmp/screen.png` the screen is drawn to a file.

## Limits

- Bats are ultrasonic: they need an ultrasonic microphone and a higher sample rate.
- Confidence is not a probability of being right. Listen to the clip before reporting a threatened species.
- Red List categories are global, not Turkey's national list.
- The DJI receiver's noise cancellation must be off, and its automatic power-off disabled in the DJI Mimo app.
- Wind on the microphone causes unidentified-sound captures; a furry windscreen helps (`unknown_trigger_db` raises the trigger level).
- Exact locations of threatened species are sensitive. Share them only with conservation authorities.
