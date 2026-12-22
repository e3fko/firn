"""Stiahne zjazdovky a lanovky z OpenStreetMap do web/maps. Spúšťa sa ručne, aplikácia ho nepoužíva.

python tools/fetch_maps.py [id strediska ...]

Dáta © prispievatelia OpenStreetMap, licencia ODbL.
"""

import json
import sys
import time
from datetime import UTC, datetime, timedelta
from pathlib import Path

import httpx

SERVERS = ("overpass-api.de", "overpass.kumi.systems", "overpass.private.coffee")
OUT = Path(__file__).parents[1] / "web" / "maps"
BOXES = {  # juh, západ, sever, východ
    "jasna": (48.925, 19.53, 48.99, 19.66),
    "kubinska": (49.235, 19.21, 49.285, 19.30),
    "velka-raca": (49.39, 18.88, 49.44, 18.98),
    "kalnica": (48.735, 17.91, 48.77, 17.96),
}
LIFTS = "cable_car|gondola|mixed_lift|chair_lift|drag_lift|t-bar|j-bar|platter|rope_tow|magic_carpet"

ROADS = "primary|secondary|tertiary|unclassified|residential|service"


def query(box):
    b = ",".join(map(str, box))
    return (
        f'[out:json][timeout:50];(way["piste:type"="downhill"]({b});relation["piste:type"="downhill"]({b});'
        f'way["aerialway"~"^({LIFTS})$"]({b});'
        f'way["highway"~"^({ROADS})$"]({b}););out geom;'
    )


def download(client, box):
    """Verejný server býva preťažený a chybu vie vrátiť aj so stavom 200, preto pár pokusov s odstupom."""
    for attempt in range(6):
        server = SERVERS[attempt % len(SERVERS)]
        time.sleep(4 * attempt)
        try:
            answer = client.post(
                f"https://{server}/api/interpreter", data={"data": query(box)}
            )
        except httpx.HTTPError as error:
            print(" ", server, type(error).__name__)
            continue
        if answer.status_code == 200 and "json" in answer.headers.get(
            "content-type", ""
        ):
            data = answer.json()
            # Niektoré servery majú kópiu starú mesiace a nová zjazdovka by v nej chýbala.
            base = datetime.fromisoformat(data["osm3s"]["timestamp_osm_base"])
            if datetime.now(UTC) - base < timedelta(days=3):
                return data["elements"]
            print(" ", server, "má staré údaje:", base.date())
            continue
        print(
            " ", server, answer.status_code, " ".join(answer.text[:900].split())[-160:]
        )
    raise SystemExit("Server neodpovedá, súbory ostali bez zmeny.")


def feature(tags, geometry, closed):
    line = [[round(p["lon"], 5), round(p["lat"], 5)] for p in geometry if p]
    if "highway" in tags and "piste:type" not in tags and "aerialway" not in tags:
        shape = {"type": "LineString", "coordinates": line}
        return {"type": "Feature", "properties": {"kind": "road"}, "geometry": shape}
    lift = "aerialway" in tags
    area = (
        not lift
        and closed
        and (tags.get("area") == "yes" or tags.get("type") == "multipolygon")
    )
    properties = {
        "kind": "lift" if lift else "area" if area else "slope",
        "name": tags.get("piste:name") or tags.get("name"),
        "ref": tags.get("piste:ref") or tags.get("ref"),
        "difficulty": None if lift else tags.get("piste:difficulty"),
    }
    shape = (
        {"type": "Polygon", "coordinates": [line]}
        if area
        else {"type": "LineString", "coordinates": line}
    )
    return {
        "type": "Feature",
        "properties": {k: v for k, v in properties.items() if v},
        "geometry": shape,
    }


def convert(elements):
    seen, out = set(), []
    for e in sorted(
        elements, key=lambda e: e["type"] != "relation"
    ):  # názov trate býva na relácii
        ways = (
            [e]
            if e["type"] == "way"
            else [
                m for m in e["members"] if m["type"] == "way" and m["role"] != "inner"
            ]
        )
        for w in ways:
            geometry = w.get("geometry") or []
            key = w.get("ref") if e["type"] == "relation" else e["id"]
            if key in seen or len(geometry) < 2:
                continue
            seen.add(key)
            out.append(feature(e["tags"], geometry, geometry[0] == geometry[-1]))
    return out


def save(name, features):
    data = {
        "type": "FeatureCollection",
        "attribution": "© OpenStreetMap contributors, ODbL",
        "features": features,
    }
    text = json.dumps(data, ensure_ascii=False, separators=(",", ":"))
    (OUT / f"{name}.geojson").write_text(text + "\n", encoding="utf-8", newline="\n")
    kinds = [f["properties"]["kind"] for f in features]
    counts = {k: kinds.count(k) for k in sorted(set(kinds))}
    print(name, counts, len(text) // 1024, "kB")


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    with httpx.Client(
        timeout=60, headers={"User-Agent": "ski-status-reader/0.1"}
    ) as client:
        for name in sys.argv[1:] or BOXES:
            features = convert(download(client, BOXES[name]))
            if not features:
                raise SystemExit(f"{name}: žiadne dáta, súbor nemením")
            # Cesty potrebuje iba Android na rozpoznanie autobusu, web ich nesťahuje.
            roads = [f for f in features if f["properties"]["kind"] == "road"]
            save(name, [f for f in features if f["properties"]["kind"] != "road"])
            save(f"{name}-roads", roads)
            time.sleep(2)


if __name__ == "__main__":
    main()
