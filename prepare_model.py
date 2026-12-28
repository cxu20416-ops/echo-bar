"""Fetch and verify the unmodified Apache-2.0 Vosk Spanish model before building."""
from pathlib import Path
from urllib.request import urlopen
import hashlib

dest = Path(__file__).parent / "app/src/main/assets/es.zip"
dest.parent.mkdir(parents=True, exist_ok=True)
data = dest.read_bytes() if dest.exists() else urlopen(
    "https://alphacephei.com/vosk/models/vosk-model-small-es-0.42.zip", timeout=120
).read()
if hashlib.sha256(data).hexdigest() != "09b239888f633ef2f0b4e09736e3d9936acfd810bc65d53fad45261762c6511f":
    raise ValueError("Spanish model checksum mismatch")
if not dest.exists():
    dest.write_bytes(data)
