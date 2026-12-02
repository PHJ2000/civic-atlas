"""Refresh the bundled Seoul Bike network subset. Python 3, standard library."""
import json
from pathlib import Path
from urllib.request import urlopen

URL = "https://api.citybik.es/v2/networks/seoul-bike"
target = Path(__file__).resolve().parents[1] / "src/main/resources/stations.json"
with urlopen(URL, timeout=30) as response:
    network = json.load(response)["network"]
if network["id"] != "seoul-bike":
    raise ValueError("Unexpected network")
stations = {}
for row in network["stations"]:
    lat, lon = row["latitude"], row["longitude"]
    if 37.561 <= lat <= 37.576 and 126.969 <= lon <= 126.990:
        uid = row["extra"]["uid"]
        if not uid or uid in stations:
            raise ValueError(f"Missing or duplicate station ID: {uid}")
        stations[uid] = dict(id=uid, name=row["name"], lat=lat, lon=lon)
if not stations:
    raise ValueError("No downtown stations")
temporary = target.with_suffix(".tmp")
temporary.write_text(json.dumps([stations[k] for k in sorted(stations)], ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
temporary.replace(target)
print(f"{len(stations)} stations")
