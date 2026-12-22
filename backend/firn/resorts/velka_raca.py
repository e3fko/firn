"""Snowparadise Veľká Rača. Stav strediska a snehová správa majú na stránke rôzne dátumy."""

from __future__ import annotations

import re
from datetime import datetime

from bs4 import BeautifulSoup, Tag

from ..clean import MAX_NOTICE, integer, local_time, number, status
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

DIFFICULTY = {"nar-modra": "easy", "nar-cervena": "medium", "nar-cierna": "hard"}


def _status_time(soup: BeautifulSoup) -> datetime | None:
    return local_time(text(soup.select_one(".sp-stav .sp-akt"), 200))


def _card(soup: BeautifulSoup, title: str) -> Tag:
    for card in soup.select(".sp-stav .sp-karta"):
        if text(card.select_one(".sp-k-nadpis")) == title:
            return card
    raise ParseError(f"nenašla sa karta '{title}'")


def _declared(soup: BeautifulSoup, title: str) -> dict[str, int | None]:
    """Počty z hlavičky ukladáme popri vlastných, aby bolo vidno prípadný rozdiel."""
    try:
        card = _card(soup, title)
    except ParseError:
        return {"declared_open": None, "declared_total": None}
    match = re.match(r"(\d+)\s*z\s*(\d+)", text(card.select_one(".sp-k-hodnota")) or "")
    return {
        "declared_open": int(match[1]) if match else None,
        "declared_total": int(match[2]) if match else None,
    }


def _rows(soup: BeautifulSoup, heading: str) -> list[Tag]:
    for block in soup.select(".sp-prevadzka .sp-blok"):
        if text(block.find("h3")) == heading:
            return block.select("li.sp-r")
    raise ParseError(f"nenašiel sa zoznam '{heading}'")


def _row(li: Tag) -> tuple[str | None, str | None, str, str]:
    title = need(li.select_one(".sp-r-nazov"), "názov")
    small = title.find("small")
    detail = text(small) or ""
    name = text(BeautifulSoup("".join(str(c) for c in title.contents if c is not small), "html.parser"))
    return text(li.select_one(".sp-zn")), name, detail, status(text(li.select_one(".sp-r-stav")))


def lifts(soup: BeautifulSoup, url: str) -> Section:
    items = []
    for li in _rows(soup, "Lanovky a vleky"):
        code, name, detail, state = _row(li)
        kind, _, length = detail.rpartition("·")
        items.append(
            {
                "code": code,
                "name": name,
                "type": kind.strip() or None,
                "status": state,
                "length_m": integer(length),
                "ski": is_ski_lift(name),
            }
        )
    return Section(
        url, lifts_data(items, **_declared(soup, "Lanovky a vleky")), source_time=_status_time(soup)
    )


def slopes(soup: BeautifulSoup, url: str) -> Section:
    items = []
    for li in _rows(soup, "Zjazdovky"):
        code, name, detail, state = _row(li)
        length, _, drop = detail.partition("·")
        badge = li.select_one(".sp-zn")
        items.append(
            {
                "code": code,
                "name": name,
                "difficulty": [DIFFICULTY[c] for c in badge.get("class", []) if c in DIFFICULTY],
                "status": state,
                "length_m": integer(length),
                "drop_m": integer(drop),
            }
        )
    return Section(url, slopes_data(items, **_declared(soup, "Zjazdovky")), source_time=_status_time(soup))


def snow(soup: BeautifulSoup, url: str) -> Section:
    report = need(soup.select_one("#snehove-spravy"), "snehová správa")
    items = []
    for tr in report.select("table tbody tr"):
        td = tr.find_all("td")
        items.append(
            {
                "code": text(td[0]),
                "name": text(td[1]),
                "depth_cm": integer(text(td[3])),
                "condition": text(td[2]),
            }
        )
    stamp = report.select_one(".sp-sn-akt time")
    return Section(url, snow_data(items), source_time=local_time(text(stamp)))


def overall(soup: BeautifulSoup, url: str) -> Section:
    label = text(_card(soup, "Stredisko").select_one(".sp-k-hodnota"))
    data = {
        "state": status(label),
        "basis": f"text na stránke: {label}",
        "notice": text(soup.select_one(".sp-stav .sp-oznam"), MAX_NOTICE),
        "hours": None,
    }
    return Section(url, data, source_time=_status_time(soup))


def weather(soup: BeautifulSoup, url: str) -> Section:
    card = _card(soup, "Počasie teraz")
    value = text(card.select_one(".sp-k-hodnota")) or ""
    if "°C" not in value:
        raise ParseError("pri počasí chýba teplota")
    return Section(url, {"temperature_c": number(value), "description": text(card.select_one(".sp-k-pozn"))})


SRC = "OpenStreetMap way {} (ODbL); výška: Open-Meteo Elevation API (Copernicus DEM GLO-90)"

RESORT = Resort(
    id="velka-raca",
    name="Veľká Rača",
    region="Kysuce",
    website="https://snowparadise.sk/zima/lyzovanie/lanovky-a-zjazdovky/",
    bottom=Station(49.41513, 18.92052, 637, "Dedovka", SRC.format(48718963)),
    top=Station(49.41192, 18.94763, 1026, "horná stanica Lalíky", SRC.format(48718961)),
    pages={"main": "https://snowparadise.sk/zima/lyzovanie/lanovky-a-zjazdovky/"},
    parsers={
        "status": ("main", overall),
        "lifts": ("main", lifts),
        "slopes": ("main", slopes),
        "snow": ("main", snow),
        "weather": ("main", weather),
    },
)
