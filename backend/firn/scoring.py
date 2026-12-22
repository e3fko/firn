"""Priehľadné porovnanie stredísk. Váhy sú osobný odhad autora, nie objektívna pravda.

Neznámy údaj = 0 bodov a napísaný dôvod. Nikdy sa nedopĺňa odhadom.
"""

from __future__ import annotations

from datetime import date
from statistics import median
from typing import Any

MAX_POINTS = {"prevadzka": 40, "sneh": 25, "pocasie": 20, "cerstvost": 15}
FULL_SLOPES_M = 8000  # toľko otvorených metrov dá plný počet bodov
FULL_SNOW_CM = 60


def _part(name: str, points: float, reasons: list[str], known: bool = True) -> dict[str, Any]:
    return {"points": round(points, 1), "max": MAX_POINTS[name], "known": known, "reasons": reasons}


def _operation(sections: dict[str, Any]) -> dict[str, Any]:
    status, slopes = sections["status"], sections["slopes"]
    state = status["data"]["state"] if status["known"] else "unknown"
    if state == "unknown":
        return _part("prevadzka", 0, [f"stav nie je známy: {status['reason'] or 'nerozpoznaný text'}"], False)
    if state == "closed":
        return _part("prevadzka", 0, ["podľa posledného údaja je stredisko zatvorené"])
    length = slopes["data"]["open_length_m"] if slopes["known"] else None
    if length is None:
        return _part("prevadzka", 25, ["otvorené", "dĺžka otvorených tratí nie je známa"])
    return _part(
        "prevadzka",
        25 + 15 * min(1, length / FULL_SLOPES_M),
        [f"otvorené, {slopes['data']['open']} z {slopes['data']['total']} tratí, spolu {length} m"],
    )


def _snow(sections: dict[str, Any]) -> dict[str, Any]:
    snow, slopes = sections["snow"], sections["slopes"]
    if not snow["known"]:
        return _part("sneh", 0, [f"sneh nie je známy: {snow['reason']}"], False)
    opened = (
        {(i["code"], i["name"]) for i in slopes["data"]["items"] if i["status"] == "open"}
        if slopes["known"]
        else set()
    )
    items = [i for i in snow["data"]["items"] if i["depth_cm"] is not None]
    chosen = [i["depth_cm"] for i in items if (i["code"], i["name"]) in opened]
    label = "na otvorených tratiach"
    if not chosen:
        chosen, label = [i["depth_cm"] for i in items], "na všetkých tratiach"
    if not chosen:
        return _part("sneh", 0, ["výška snehu nie je uvedená"], False)
    depth = median(chosen)
    return _part("sneh", 25 * min(1, depth / FULL_SNOW_CM), [f"stredná výška snehu {label}: {depth:g} cm"])


def _weather(forecast: dict[str, Any], day: date) -> dict[str, Any]:
    if not forecast["known"]:
        return _part("pocasie", 0, [f"predpoveď nie je známa: {forecast['reason']}"], False)
    found = {
        k: next((d for d in forecast["data"][k]["days"] if d["date"] == day.isoformat()), None)
        for k in ("bottom", "top")
    }
    bottom, top = found["bottom"], found["top"]
    needed = ("temp_max_c", "gusts_kmh", "snowfall_cm", "precipitation_mm")
    if not bottom or not top or any(d[k] is None for d in (bottom, top) for k in needed):
        return _part("pocasie", 0, ["predpoveď na tento deň chýba"], False)
    points, reasons = 17.0, []
    gusts = top["gusts_kmh"]
    penalty = 15 if gusts >= 80 else 10 if gusts >= 60 else 5 if gusts >= 45 else 0
    points -= penalty
    reasons.append(f"nárazy vetra hore {gusts:g} km/h" + (" (riziko zastavenia lanoviek)" if penalty else ""))
    if bottom["precipitation_mm"] > 1 and bottom["temp_max_c"] > 2:
        points -= 6
        reasons.append(f"dole hrozí dážď ({bottom['precipitation_mm']:g} mm pri {bottom['temp_max_c']:g} °C)")
    if top["temp_max_c"] > 5:
        points -= 3
        reasons.append(f"teplo aj hore ({top['temp_max_c']:g} °C)")
    if top["snowfall_cm"] >= 5:
        points += 3
        reasons.append(f"čerstvý sneh hore {top['snowfall_cm']:g} cm")
    return _part("pocasie", max(0, points), reasons)


def _freshness(sections: dict[str, Any]) -> dict[str, Any]:
    names = {"status": "stav", "lifts": "lanovky", "slopes": "trate", "snow": "sneh"}
    points, reasons = 0.0, []
    share = MAX_POINTS["cerstvost"] / len(names)
    for key, label in names.items():
        section = sections[key]
        if not section["known"]:
            reasons.append(f"{label}: neznáme")
        elif section["stale"]:
            reasons.append(f"{label}: zastarané (zo stránky {section['source_time'] or 'bez času'})")
        elif section["stale"] is None:
            points += share / 2
            reasons.append(f"{label}: vek sa nedá overiť")
        else:
            points += share
    return _part("cerstvost", points, reasons or ["všetky údaje sú čerstvé"])


def score(status: dict[str, Any], forecast: dict[str, Any], day: date, today: date) -> dict[str, Any]:
    sections = status["sections"]
    parts = {
        "prevadzka": _operation(sections),
        "sneh": _snow(sections),
        "pocasie": _weather(forecast, day),
        "cerstvost": _freshness(sections),
    }
    state = sections["status"]["data"]["state"] if sections["status"]["known"] else "unknown"
    warnings = []
    if day > today:
        warnings.append("stav strediska je posledný známy, na zvolený deň nie je potvrdený")
    if sections["status"]["known"] and sections["status"]["data"]["notice"]:
        warnings.append("stredisko má na stránke oznam, prečítaj si ho")
    return {
        "resort_id": status["id"],
        "name": status["name"],
        "state": state,
        "score": round(sum(p["points"] for p in parts.values()), 1),
        "max_score": sum(MAX_POINTS.values()),
        "complete": all(p["known"] for p in parts.values()),
        "parts": parts,
        "warnings": warnings,
    }


def rank(scores: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """Otvorené pred neznámymi, zatvorené na koniec; v skupine podľa bodov."""
    order = {"open": 0, "unknown": 1, "closed": 2}
    return sorted(scores, key=lambda s: (order[s["state"]], -s["score"]))
