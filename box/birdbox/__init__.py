"""birdbox: an unattended acoustic monitor ("sound camera trap") for a small Linux board.

Listens to a microphone, recognises species with BirdNET+ V3.0, double-checks important
detections and labels the call type with Google Perch 2.0, keeps a log with sound clips,
and sends short alerts to an ESP32 LoRa radio over a serial port.
"""

__version__ = "0.1.0"
