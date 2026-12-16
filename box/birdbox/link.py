"""Short text messages for the ESP32 + LoRa radio, sent over a serial port (UART).

Every message is one line, NMEA-style, small enough for one LoRa packet (< 60 bytes):

    $BB,D,<unix time>,<code>,<confidence %>,<IUCN>,<flags>,<call type>*HH   species alert
    $BB,T,<unix time>,<sound>,<confidence %>*HH                            threat sound (gun, chainsaw...)
    $BB,H,<unix time>,<uptime min>,<species today>,<threatened today>,<encounters today>*HH   heartbeat

<code> is the eBird code (e.g. "waldra1" = Northern Bald Ibis), or "#<index>" for animals without one.
<flags>: P possible (below the normal threshold), U unusual here, C confirmed by Perch,
         L likely (Perch agrees weakly), X disputed (Perch disagrees), W on the watch list.
HH is the XOR of all characters between '$' and '*', in hex, so the ESP32 can reject damaged lines.
The ESP32 forwards the line as-is over LoRa; the receiving side can decode it with this table.
"""
import time
from pathlib import Path


def checksum(body: str) -> str:
    x = 0
    for ch in body:
        x ^= ord(ch)
    return f"{x:02X}"


def frame(*fields) -> str:
    body = "BB," + ",".join(str(f) for f in fields)
    return f"${body}*{checksum(body)}"


def parse(line: str):
    """Inverse of frame(): returns the list of fields, or None if the line is damaged."""
    line = line.strip()
    if not line.startswith("$") or "*" not in line:
        return None
    body, _, cs = line[1:].rpartition("*")
    if checksum(body).upper() != cs.upper():
        return None
    parts = body.split(",")
    return parts[1:] if parts[0] == "BB" else None


class Link:
    def __init__(self, port: str, baud: int, data_dir: Path):
        self.outbox = open(Path(data_dir) / "outbox.log", "a", encoding="utf-8")
        self.serial = None
        if port:
            import serial  # pyserial; only needed when a radio is attached
            self.serial = serial.Serial(port, baud, timeout=1)

    def send(self, line: str):
        self.outbox.write(time.strftime("%Y-%m-%d %H:%M:%S ") + line + "\n")
        self.outbox.flush()
        if self.serial:
            try:
                self.serial.write((line + "\n").encode("ascii", "replace"))
            except Exception as e:  # radio unplugged: keep monitoring, the log still has it
                print("serial write failed:", e, flush=True)

    def species_alert(self, t, species, confidence, flags, call_type=""):
        self.send(frame("D", int(t), species.code, round(confidence * 100), species.iucn, flags or "-", call_type or "-"))

    def threat_sound(self, t, species, confidence):
        self.send(frame("T", int(t), species.common.replace(",", " "), round(confidence * 100)))

    def heartbeat(self, t, uptime_min, n_species, n_threatened, n_encounters):
        self.send(frame("H", int(t), int(uptime_min), n_species, n_threatened, n_encounters))
