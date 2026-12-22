"""Skipark Kálnica. Jedna zjazdovka a jeden vlek; stránka neuvádza čas aktualizácie.

Čítame iba blok "Snehové podmienky" (#conditions). Novinky obsahujú staré výšky snehu, tie ignorujeme.
"""

from __future__ import annotations

from bs4 import BeautifulSoup

from ..clean import MAX_NOTICE, clean, integer, number, status
from .base import ParseError, Resort, Section, Station, lifts_data, need, slopes_data, snow_data, text

DERIVED = "stredisko má jednu zjazdovku a jeden vlek, ich stav je odvodený z celkového stavu"


def _state(soup: BeautifulSoup) -> tuple[str, str | None]:
    label = text(need(soup.select_one('[data-hero-target="badgeText"]'), "stav strediska"))
    return status(label), label


def _conditions(soup: BeautifulSoup) -> dict[str, str | None]:
    section = need(soup.select_one("section#conditions"), "blok Snehové podmienky")
    pairs = {text(dt): text(dt.find_next_sibling("dd")) for dt in section.find_all("dt")}
    if "Výška snehu" not in pairs:
        raise ParseError("v bloku podmienok chýba 'Výška snehu'")
    return pairs


def _hours(soup: BeautifulSoup) -> str | None:
    heading = next((h for h in soup.find_all("h2") if text(h) == "Prevádzkové hodiny"), None)
    section = heading.find_parent("section") if heading else None
    times = [text(p) for p in section.select("p.tabular-nums")] if section else []
    return clean(", ".join(t for t in times if t), 120)


def overall(soup: BeautifulSoup, url: str) -> Section:
    state, label = _state(soup)
    marquee = soup.select_one(".animate-marquee")
    data = {
        "state": state,
        "basis": f"text na stránke: {label}",
        "notice": text(marquee, MAX_NOTICE),
        "hours": _hours(soup),
    }
    return Section(url, data)


def lifts(soup: BeautifulSoup, url: str) -> Section:
    item = {"code": None, "name": "Kotvový vlek", "type": "vlek", "status": _state(soup)[0]}
    return Section(url, lifts_data([{**item, "length_m": None, "ski": True}], basis=DERIVED))


def slopes(soup: BeautifulSoup, url: str) -> Section:
    item = {
        "code": None,
        "name": "Zjazdovka Kálnica",
        "difficulty": ["easy", "medium"],
        "status": _state(soup)[0],
        "length_m": integer(_conditions(soup).get("Aktuálna dĺžka svahu")),
        "drop_m": None,
    }
    return Section(url, slopes_data([item], basis=DERIVED))


def snow(soup: BeautifulSoup, url: str) -> Section:
    pairs = _conditions(soup)
    parts = [v for v in (pairs.get("Podmienky"), pairs.get("Typ snehu")) if v]
    item = {
        "code": None,
        "name": "Zjazdovka Kálnica",
        "depth_cm": integer(pairs["Výška snehu"]),
        "condition": ", ".join(parts) or None,
    }
    return Section(url, snow_data([item]))


def weather(soup: BeautifulSoup, url: str) -> Section:
    box = need(soup.select_one("#weather_forecast"), "počasie")
    value = next((t for p in box.find_all("p") if (t := text(p)) and t.endswith("°C")), None)
    if value is None or number(value) is None:
        raise ParseError("pri počasí chýba teplota")
    icon = box.select_one("span[title]")
    data = {"temperature_c": number(value), "description": clean(icon.get("title")) if icon else None}
    return Section(url, data, source_time_note="podľa stránky ide o predpoveď Open-Meteo, nie o meranie")


SRC = "OpenStreetMap way 38608382 (ODbL); výška: Open-Meteo Elevation API (Copernicus DEM GLO-90)"

RESORT = Resort(
    id="kalnica",
    name="Skipark Kálnica",
    region="Považský Inovec",
    website="https://www.skiparkkalnica.sk/",
    bottom=Station(48.75522, 17.93724, 252, "dolná stanica vleku", SRC),
    top=Station(48.75179, 17.93222, 345, "horná stanica vleku", SRC),
    pages={"main": "https://www.skiparkkalnica.sk/"},
    parsers={
        "status": ("main", overall),
        "lifts": ("main", lifts),
        "slopes": ("main", slopes),
        "snow": ("main", snow),
        "weather": ("main", weather),
    },
)
