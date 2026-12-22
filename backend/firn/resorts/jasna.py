"""Jasná. Hlavná stránka má tabuľky prázdne; dopĺňa ich skript z laravel.jasna.sk (HTML fragmenty).

Stav čítame z textu `alt` ikony ("V prevádzke" / "Mimo prevádzky"), nie z čísla v názve súboru.
"""

from __future__ import annotations

from bs4 import BeautifulSoup, Tag

from ..clean import clean, integer, local_time, status
from .base import Resort, Section, Station, is_ski_lift, lifts_data, need, rows, slopes_data, snow_data, text

BASIS = "odvodené zo stavu lanoviek (stránka celkový stav neuvádza)"
DIFFICULTY = {"ľahká": "easy", "stredná": "medium", "ťažká": "hard"}


def _table(soup: BeautifulSoup, table_id: str) -> tuple[list[Tag], object]:
    table = need(soup.find("table", id=table_id), f"tabuľka {table_id}")
    footer = table.find("tfoot")
    body = need(table.find("tbody"), "telo tabuľky")
    return body.find_all("tr", recursive=False), local_time(text(footer, 200))


def _icon(cell: Tag | None) -> str | None:
    img = cell.find("img") if cell else None
    return clean(img.get("alt") or img.get("title")) if img else None


def _columns(row: Tag, count: int) -> list[Tag]:
    cells = row.find_all("td", recursive=False)
    if len(cells) < count:
        raise ValueError("málo stĺpcov")
    return cells


def _lift_items(soup: BeautifulSoup):
    trs, updated = _table(soup, "lanovky_table")
    items = []
    for tr in trs:
        td = _columns(tr, 9)
        name = text(td[3])
        items.append(
            {
                "code": text(td[2]),
                "name": name,
                "type": _icon(td[1]),
                "status": status(_icon(td[0])),
                "length_m": integer(text(td[4])),
                "ski": is_ski_lift(name),
            }
        )
    return items, updated


def lifts(soup: BeautifulSoup, url: str) -> Section:
    items, updated = _lift_items(soup)
    return Section(url, lifts_data(items), source_time=updated)


def overall(soup: BeautifulSoup, url: str) -> Section:
    items, updated = _lift_items(soup)
    states = {i["status"] for i in rows(items, "lanovky")}
    state = "open" if "open" in states else "closed" if states == {"closed"} else "unknown"
    data = {"state": state, "basis": BASIS, "notice": None, "hours": None}
    return Section(url, data, source_time=updated)


def _slope_cells(soup: BeautifulSoup):
    trs, updated = _table(soup, "zjazdovky_table")
    return [_columns(tr, 11) for tr in trs], updated


def slopes(soup: BeautifulSoup, url: str) -> Section:
    table, updated = _slope_cells(soup)
    items = [
        {
            "code": text(td[2]),
            "name": text(td[3]),
            "difficulty": [d for d in [DIFFICULTY.get((_icon(td[1]) or "").casefold())] if d],
            "status": status(_icon(td[0])),
            "length_m": integer(text(td[7])),
            "drop_m": integer(text(td[8])),
        }
        for td in table
    ]
    return Section(url, slopes_data(items), source_time=updated)


def snow(soup: BeautifulSoup, url: str) -> Section:
    table, updated = _slope_cells(soup)
    items = [
        {
            "code": text(td[2]),
            "name": text(td[3]),
            "depth_cm": integer(text(td[6])),
            "condition": _icon(td[5]),
        }
        for td in table
    ]
    return Section(url, snow_data(items), source_time=updated)


OSM = "OpenStreetMap way {} (ODbL); výška: tabuľka lanoviek jasna.sk"

RESORT = Resort(
    id="jasna",
    name="Jasná",
    region="Nízke Tatry",
    website="https://www.jasna.sk/stredisko/info-o-stredisku/lanovky-a-zjazdovky",
    bottom=Station(48.97058, 19.58365, 1117, "Biela Púť", OSM.format(202740570)),
    top=Station(48.94390, 19.59007, 2004, "Chopok", OSM.format(183775630)),
    pages={
        "lifts": "https://laravel.jasna.sk/api/jasna/lanovky?lang=sk",
        "slopes": "https://laravel.jasna.sk/api/jasna/snehove-zjazdovky?lang=sk",
    },
    parsers={
        "status": ("lifts", overall),
        "lifts": ("lifts", lifts),
        "slopes": ("slopes", slopes),
        "snow": ("slopes", snow),
    },
)
