"""Extract a small ODbL vector layer and its local preview from a Seoul PBF."""

import argparse
import json
import math
from collections import defaultdict
from hashlib import sha256
from html import escape
from pathlib import Path

import osmium
from shapely import LineString, Polygon, box

WEST, SOUTH, EAST, NORTH = 126.961, 37.554, 126.998, 37.583
LIMIT = box(WEST, SOUTH, EAST, NORTH)
WIDTH = 3710
TARGET = Path(__file__).resolve().parents[1] / "src/main/resources/static/streets"
FILL = {
    "park": "#cce6cf",
    "grounds": "#e0e9d6",
    "water": "#abd7eb",
    "block": "#e4e5e7",
    "square": "#f1eade",
}
STROKES = {
    "foot": ("#fafafa", 1.7),
    "minor": ("#ffffff", 4.5),
    "local": ("#ffffff", 8.0),
    "tertiary": ("#ffffff", 11),
    "main": ("#fffefb", 14),
    "primary": ("#fffcf2", 16),
    "stream": ("#97c8e8", 8),
    "rail": ("#b7c4d4", 2.1),
}
ROAD = {
    "motorway": "primary",
    "trunk": "primary",
    "primary": "primary",
    "secondary": "main",
    "secondary_link": "tertiary",
    "tertiary": "tertiary",
    "primary_link": "tertiary",
    "residential": "local",
    "unclassified": "local",
    "living_street": "local",
    "service": "minor",
    "pedestrian": "minor",
    "path": "foot",
    "footway": "foot",
    "cycleway": "foot",
}


def merc(y):
    return math.asinh(math.tan(math.radians(y)))


def project(lon, lat):
    k = WIDTH / (EAST - WEST)
    return [
        round((lon - WEST) * k, 1),
        round(math.degrees(merc(NORTH) - merc(lat)) * k, 1),
    ]


HEIGHT = project(EAST, SOUTH)[1]


def kind(t, closed):
    if closed:
        if t.get("leisure") in ("park", "garden", "playground"):
            return "park"
        if (
            t.get("landuse") in ("forest", "grass", "recreation_ground")
            or t.get("natural") == "wood"
        ):
            return "grounds"
        if t.get("natural") == "water" or t.get("waterway") == "riverbank":
            return "water"
        if t.get("building") not in (None, "no") and t.get("building") != "roof":
            return "block"
        if t.get("place") == "square" or (
            t.get("area") == "yes" and t.get("highway") == "pedestrian"
        ):
            return "square"
    if t.get("tunnel") == "yes":
        return None
    if t.get("highway") in ROAD:
        return ROAD[t.get("highway")]
    if t.get("waterway") in ("river", "stream", "canal"):
        return "stream"
    if t.get("railway") == "rail":
        return "rail"


def read(source):
    layers = defaultdict(list)
    ways = (
        osmium.FileProcessor(source)
        .with_locations()
        .with_filter(osmium.filter.EntityFilter(osmium.osm.WAY))
        .with_filter(
            osmium.filter.KeyFilter(
                "railway",
                "building",
                "place",
                "highway",
                "leisure",
                "landuse",
                "natural",
                "waterway",
            )
        )
    )
    for way in ways:
        style = kind(way.tags, way.is_closed())
        if style is None or len(way.nodes) < 2:
            continue
        points = [(n.lon, n.lat) for n in way.nodes if n.location.valid()]
        if len(points) != len(way.nodes) or not any(
            WEST - 0.005 < x < EAST + 0.005 and SOUTH - 0.005 < y < NORTH + 0.005
            for x, y in points
        ):
            continue
        if style in FILL and len(points) < 4:
            continue
        obj = Polygon(points) if style in FILL else LineString(points)
        if not obj.is_valid or (style == "block" and obj.area < 0.000000012):
            continue
        clipped = obj.intersection(LIMIT).simplify(0.000003)
        for piece in getattr(clipped, "geoms", [clipped]):
            if piece.is_empty or piece.geom_type not in ("LineString", "Polygon"):
                continue
            data = list(
                piece.exterior.coords if piece.geom_type == "Polygon" else piece.coords
            )
            coords = [project(*p) for p in data]
            layers[style].append([way.id, coords])
    return layers


def render(data):
    parts = [
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {WIDTH} {HEIGHT}" width="{WIDTH}" height="{math.ceil(HEIGHT)}">',
        "<title>서울 도심 도로와 공원 · © OpenStreetMap contributors · ODbL 1.0</title>",
        '<rect width="100%" height="100%" fill="#eef1f5"/>',
    ]

    def paths(style):
        return " ".join(
            "M"
            + " ".join(f"{x:g},{y:g}" for x, y in path)
            + ("Z" if style in FILL else "")
            for _, path in data.get(style, [])
        )

    for style, color in FILL.items():
        if data.get(style):
            parts.append(f'<path fill="{escape(color)}" d="{paths(style)}"/>')
    parts.append('<g fill="none" stroke-linecap="round" stroke-linejoin="round">')
    for style, (color, size) in STROKES.items():
        if style in ("main", "primary", "tertiary") and data.get(style):
            parts.append(
                f'<path stroke="#d2dae4" stroke-width="{size + 2}" d="{paths(style)}"/>'
            )
    for style, (color, size) in STROKES.items():
        if data.get(style):
            parts.append(
                f'<path stroke="{color}" stroke-width="{size}" d="{paths(style)}"/>'
            )
    parts.append("</g></svg>")
    return "\n".join(parts)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path)
    args = parser.parse_args()
    reader = osmium.io.Reader(str(args.source))
    stamp = reader.header().get("osmosis_replication_timestamp", "")
    reader.close()
    layers = read(args.source)
    if not all(layers[k] for k in ("main", "primary", "park")):
        raise ValueError("Missing Seoul streets")
    TARGET.mkdir(parents=True, exist_ok=True)
    vector = {
        "by": "© OpenStreetMap contributors",
        "license": "https://opendatacommons.org/licenses/odbl/1-0/",
        "source": "https://download.bbbike.org/osm/bbbike/Seoul/",
        "timestamp": stamp,
        "sha256": sha256(args.source.read_bytes()).hexdigest(),
        "bounds": [WEST, SOUTH, EAST, NORTH],
        "projection": "Web Mercator, xy from top left",
        "viewport": [WIDTH, HEIGHT],
        "features": "By layer, pairs of OSM way id and clipped sequence of [x,y] points. Closed layers are polygons.",
        "closed": list(FILL),
        "layers": layers,
    }
    (TARGET / "seoul.json").write_text(
        json.dumps(vector, ensure_ascii=False, separators=(",", ":")) + "\n"
    )
    (TARGET / "seoul.svg").write_text(render(layers) + "\n")
    print(stamp, {k: len(v) for k, v in layers.items()})
