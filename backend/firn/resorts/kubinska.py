"""Kubínska hoľa. Čítame slovenskú verziu: býva aktualizovaná skôr než anglická."""

from __future__ import annotations

import re

from bs4 import BeautifulSoup, Tag

from ..clean import clean, integer, local_time, number, status
from .base import (
    ParseError,
    Resort,
    Section,
    Station,
    is_ski_lift,
    lifts_data,
    need,
    slopes_data,
    snow_data,
    text,
)

DIFFICULTY = {"lahka": "easy", "stredna": "medium", "tazka": "hard"}


def _table(soup: BeautifulSoup, first_header: str) -> tuple[Tag, list[list[Tag]]]:
    for block in soup.select(".kubinska--table"):
        header = block.select_one(".kubinska--table__header")
        if header and text(header.find("div")) == first_header:
            found = [r.find_all("div", recursive=False) for r in block.select(".kubinska--table__row")]
            return block, found
    raise ParseError(f"nenašla sa tabuľka '{first_header}'")


def _tick(cell: Tag) -> str:
    """Ikona fajka/krížik. Musí sedieť názov súboru aj alt, inak je stav neznámy."""
    img = cell.find("img")
    if img is None:
        return "unknown"
    pair = (clean(img.get("alt")), next((w for w in ("tick", "cross") if f"icon-{w}" in _name(img)), None))
    return {("Tick", "tick"): "open", ("Cross", "cross"): "closed"}.get(pair, "unknown")


def _name(img: Tag) -> str:
    return (img.get("src") or "").rsplit("/", 1)[-1].replace("icon-green-tick", "icon-tick")


def _split(label: str | None) -> tuple[str | None, str | None]:
    match = re.match(r"(\d+[a-z]?|[A-Z])\.\s*(.+)", label or "")
    return (match[1], match[2]) if match else (None, label)


def _value(cell: Tag) -> str | None:
    value = text(cell)
    return None if value in (None, "-") else value


def lifts(soup: BeautifulSoup, url: str) -> Section:
    _, table = _table(soup, "Názov")
    items = []
    for td in table:
        code, name = _split(text(td[0]))
        items.append(
            {
                "code": code,
                "name": name,
                "type": text(td[2]),
                "status": _tick(td[1]),
                "length_m": integer(text(td[4])),
                "ski": is_ski_lift(name),
            }
        )
    return Section(url, lifts_data(items))


def _updated(block: Tag):
    return local_time(next((text(p, 200) for p in block.find_all("p") if "aktualiz" in p.get_text()), None))


def slopes(soup: BeautifulSoup, url: str) -> Section:
    block, table = _table(soup, "Zjazdovka")
    items = []
    for td in table:
        code, name = _split(text(td[0]))
        classes = [c for span in td[2].find_all("span") for c in span.get("class", [])]
        items.append(
            {
                "code": code,
                "name": name,
                "difficulty": [d for c in classes if (d := DIFFICULTY.get(c.rsplit("-", 1)[-1]))],
                "status": _tick(td[1]),
                "length_m": integer(text(td[3])),
                "drop_m": None,
            }
        )
    return Section(url, slopes_data(items), source_time=_updated(block))


def snow(soup: BeautifulSoup, url: str) -> Section:
    block, table = _table(soup, "Zjazdovka")
    items = []
    for td in table:
        code, name = _split(text(td[0]))
        parts = [v for v in (_value(td[5]), _value(td[6])) if v]
        items.append(
            {
                "code": code,
                "name": name,
                "depth_cm": integer(text(td[4])),
                "condition": ", ".join(parts) or None,
            }
        )
    return Section(url, snow_data(items), source_time=_updated(block))


def overall(soup: BeautifulSoup, url: str) -> Section:
    label = text(need(soup.select_one(".season--info p"), "stav strediska"))
    hours = text(soup.select_one(".header--resort__day-skiing .header--resort__data"))
    data = {"state": status(label), "basis": f"text na stránke: {label}", "notice": None, "hours": hours}
    return Section(url, data)


def weather(soup: BeautifulSoup, url: str) -> Section:
    label = text(need(soup.select_one(".header--resort__weather .header--resort__data"), "počasie"))
    match = re.search(r"(-?\d+)\s*°C", label or "")
    if not match:
        raise ParseError("pri počasí chýba teplota")
    description = clean((label or "").replace(match[0], ""))
    return Section(url, {"temperature_c": number(match[1]), "description": description})


SRC = "OpenStreetMap way {} (ODbL); výška: Open-Meteo Elevation API (Copernicus DEM GLO-90)"

RESORT = Resort(
    id="kubinska",
    name="Kubínska hoľa",
    region="Orava",
    website="https://www.kubinska.sk/stredisko/trate-a-zjazdovky/",
    bottom=Station(49.25094, 19.26643, 763, "dolná stanica lanovky A", SRC.format(136308521)),
    top=Station(49.27012, 19.25484, 1356, "horná stanica lanovky B", SRC.format(138249336)),
    pages={
        "slopes": "https://www.kubinska.sk/stredisko/trate-a-zjazdovky/",
        "lifts": "https://www.kubinska.sk/stredisko/lanovky/",
    },
    parsers={
        "status": ("slopes", overall),
        "lifts": ("lifts", lifts),
        "slopes": ("slopes", slopes),
        "snow": ("slopes", snow),
        "weather": ("slopes", weather),
    },
)
