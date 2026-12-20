#!/usr/bin/env bash
# Install birdbox on Raspberry Pi OS (64-bit, Bookworm or newer) or another Debian-based board.
# Run from the box/ folder:  sudo ./install.sh          (add --no-screen if there is no SPI screen)
# Needs internet once (packages + ~500 MB of models); the box then runs fully offline.
# Running it again updates the program and keeps your settings and recordings.
set -euo pipefail

PREFIX=/opt/birdbox
MODELS=$PREFIX/models
DATA=/var/lib/birdbox
HERE="$(cd "$(dirname "$0")" && pwd)"
SCREEN=yes
TOUCH=no   # birdbox never uses the touch layer; a damaged one sends phantom taps
for arg in "$@"; do
  [ "$arg" = --no-screen ] && SCREEN=no
  [ "$arg" = --keep-touch ] && TOUCH=yes
done

BIRDNET_URL="https://zenodo.org/api/records/24362980/files/BirdNET+_V3.0_Global_10K_BNL.zip/content"
BIRDNET_SHA=240911847d73d9ed36697779077f4520f6c69e9a37869f3771b5f5cfa342c560
PERCH_BASE="https://huggingface.co/tphakala/Perch-v2/resolve/main"
PERCH_ONNX_SHA=4dcf71c18a147198545944bb5149697e89e3ad2e16637fa8f0edf6d13035a017
PERCH_LABELS_SHA=e4d5c0397d8fb08bf90c6b13a34810af53504faad927e472fcc567793c9de057

[ "$(id -u)" = 0 ] || { echo "run with sudo"; exit 1; }
[ "$(uname -m)" = aarch64 ] || [ "$(uname -m)" = x86_64 ] || echo "warning: needs a 64-bit OS (aarch64); this is $(uname -m)"

echo "== system packages"
apt-get update -q
apt-get install -y -q python3 python3-venv python3-pip ffmpeg alsa-utils unzip curl \
  bluez python3-dbus python3-gi fonts-dejavu-core python3-tk

echo "== python environment"
mkdir -p $PREFIX $MODELS/perch $DATA
# --system-site-packages: Bluetooth needs Debian's python3-dbus and python3-gi
if [ -f $PREFIX/venv/pyvenv.cfg ] && ! grep -q "include-system-site-packages = true" $PREFIX/venv/pyvenv.cfg; then
  rm -rf $PREFIX/venv
fi
[ -d $PREFIX/venv ] || python3 -m venv --system-site-packages $PREFIX/venv
$PREFIX/venv/bin/pip install -q --upgrade pip
$PREFIX/venv/bin/pip install -q numpy onnxruntime pyserial pillow
rm -rf $PREFIX/birdbox
cp -r "$HERE/birdbox" $PREFIX/
find $PREFIX/birdbox -name __pycache__ -prune -exec rm -rf {} +

fetch() {  # url, target, sha256
  if [ -f "$2" ] && echo "$3  $2" | sha256sum -c --quiet 2>/dev/null; then return; fi
  curl -fL --retry 5 -o "$2.part" "$1"
  echo "$3  $2.part" | sha256sum -c --quiet || { echo "checksum mismatch for $2"; exit 1; }
  mv "$2.part" "$2"
}

echo "== BirdNET+ V3.0 models (Apache-2.0, ~70 MB)"
fetch "$BIRDNET_URL" $MODELS/birdnet.zip $BIRDNET_SHA
TMP=$(mktemp -d)
unzip -q -o $MODELS/birdnet.zip -d "$TMP"
D="$TMP/BirdNET+_V3.0_Global_10K_BNL"
cp "$D/BirdNET+_V3.0_Global_10K_FP16_BNL.onnx" $MODELS/audio.onnx
cp "$D/BirdNET+_Geomodel_V3.0.5_Global_10K_FP16_BNL.onnx" $MODELS/geo.onnx
cp "$D/BirdNET+_V3.0_Global_10K_Labels.csv" $MODELS/labels.csv
cp "$D/MODEL_LICENSE.txt" "$D/ACCEPTABLE_USE.txt" $MODELS/
rm -rf "$TMP"

echo "== Google Perch 2.0 (Apache-2.0, ~410 MB) for second opinions and call types"
fetch "$PERCH_BASE/perch-v2-fp32-no-dft.onnx" $MODELS/perch/perch-v2-fp32-no-dft.onnx $PERCH_ONNX_SHA
fetch "$PERCH_BASE/labels.txt" $MODELS/perch/labels.txt $PERCH_LABELS_SHA
[ -f "$HERE/models/calltype.json" ] && cp "$HERE/models/calltype.json" $MODELS/

echo "== Bluetooth (the phone app connects over it)"
rfkill unblock bluetooth 2>/dev/null || true
systemctl enable --now bluetooth 2>/dev/null || echo "warning: could not start the bluetooth service"

REBOOT=no
CONFIG_TXT=/boot/firmware/config.txt
[ -f $CONFIG_TXT ] || CONFIG_TXT=/boot/config.txt
DESKTOP=no
[ "$(systemctl get-default 2>/dev/null)" = graphical.target ] && DESKTOP=yes
HAS_DRIVER=no
if [ -f $CONFIG_TXT ] && grep -Eq '^[[:space:]]*dtoverlay=(waveshare|tft35|piscreen|fbtft|mipi-dbi|ili9486)' $CONFIG_TXT; then
  HAS_DRIVER=yes
fi
if [ "$SCREEN" = yes ] && [ "$HAS_DRIVER" = yes ] && ! grep -q "birdbox screen" $CONFIG_TXT; then
  echo "== screen driver already set up in $CONFIG_TXT: leaving it as it is"
elif [ "$SCREEN" = yes ] && [ -f $CONFIG_TXT ] && ! grep -q "birdbox screen" $CONFIG_TXT; then
  echo "== Waveshare 3.5in (A) screen: adding its driver to $CONFIG_TXT"
  OVERLAYS="$(dirname $CONFIG_TXT)/overlays"
  if [ -f "$OVERLAYS/piscreen.dtbo" ]; then
    LINE="dtoverlay=piscreen,speed=16000000,rotate=90"
  else
    LINE="dtoverlay=fbtft,spi0-0,ili9486,width=320,height=480,reset_pin=25,dc_pin=24,speed=16000000,rotate=90"
  fi
  cp $CONFIG_TXT $CONFIG_TXT.before-birdbox
  {
    echo ""
    echo "# birdbox screen (Waveshare 3.5in RPi LCD (A), ILI9486 on SPI). Remove these lines to undo."
    echo "[all]"
    echo "dtparam=spi=on"
    echo "$LINE"
  } >> $CONFIG_TXT
  REBOOT=yes
fi

if [ "$TOUCH" = no ]; then
  # Waveshare 3.5in (A) touch controller (XPT2046, driven by the ads7846 module)
  if [ ! -f /etc/modprobe.d/birdbox-no-touch.conf ]; then
    echo "== turning the screen's touch input off (run with --keep-touch to keep it)"
    echo "blacklist ads7846" > /etc/modprobe.d/birdbox-no-touch.conf
    REBOOT=yes
  fi
  modprobe -r ads7846 2>/dev/null || true
else
  rm -f /etc/modprobe.d/birdbox-no-touch.conf
fi

echo "== config and service"
[ -f /etc/birdbox.ini ] || cp "$HERE/birdbox.ini.example" /etc/birdbox.ini
if [ "$SCREEN" = yes ] && [ "$DESKTOP" = yes ]; then
  # The desktop owns the screen: birdbox draws its dashboard into a picture and a full-screen
  # window in the desktop shows it.
  echo "== desktop found: the dashboard will open as a full-screen window at login"
  sed -i 's|^display = auto$|display = png:/run/birdbox/screen.png|' /etc/birdbox.ini
  cat > /usr/local/bin/birdbox-screen <<'SH'
#!/bin/sh
cd /opt/birdbox && exec /opt/birdbox/venv/bin/python -m birdbox.viewer "$@"
SH
  chmod 755 /usr/local/bin/birdbox-screen
  DESK_USER="${SUDO_USER:-}"
  if [ -n "$DESK_USER" ] && [ "$DESK_USER" != root ]; then
    DESK_HOME="$(getent passwd "$DESK_USER" | cut -d: -f6)"
    mkdir -p "$DESK_HOME/.config/autostart"
    cat > "$DESK_HOME/.config/autostart/birdbox-screen.desktop" <<'DE'
[Desktop Entry]
Type=Application
Name=birdbox screen
Comment=Full-screen birdbox dashboard (double-click or Escape to close)
Exec=sh -c 'sleep 5; cd /opt/birdbox && exec /usr/local/bin/birdbox-screen'
X-GNOME-Autostart-enabled=true
DE
    chown -R "$DESK_USER": "$DESK_HOME/.config/autostart"
  fi
fi
cp "$HERE/birdbox.service" /etc/systemd/system/birdbox.service
systemctl daemon-reload
systemctl enable birdbox
systemctl restart birdbox

echo
echo "Installed and started. Useful commands:"
echo "  Watch it work:        journalctl -u birdbox -f"
echo "  Pairing code:         journalctl -u birdbox | grep 'pairing code' | tail -1"
echo "  Microphones it sees:  arecord -l    (input = auto uses the first USB one, e.g. the DJI receiver)"
echo "  Settings:             sudo nano /etc/birdbox.ini   then   sudo systemctl restart birdbox"
echo "  Daily report:         sudo $PREFIX/venv/bin/python -m birdbox.report --data $DATA"
[ "$DESKTOP" = yes ] && echo "  Dashboard window:     birdbox-screen   (opens by itself after the next login or reboot)"
if [ "$REBOOT" = yes ]; then
  echo
  echo "Screen driver added. Reboot once to switch the screen on:   sudo reboot"
fi
