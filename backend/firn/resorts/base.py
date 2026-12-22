"""Spoločné rozhranie stredísk. Nové stredisko = nový modul s jedným objektom Resort."""

from __future__ import annotations

from collections.abc import Callable, Mapping
from dataclasses import dataclass
from datetime import datetime
from typing import Any
from urllib.parse import urlsplit

from bs4 import BeautifulSoup, Tag

from ..clean import clean

SECTIONS = ("status", "lifts", "slopes", "snow", "weather")
NO_TIME = "stránka pri tomto údaji neuvádza čas aktualizácie"


class ParseError(ValueError):
    """Stránka nemá očakávanú štruktúru. Text chyby sa ukladá ako dôvod."""


@dataclass(frozen=True)
class Station:
    lat: float
    lon: float
    elevation_m: int
    name: str
    source: str


@dataclass(frozen=True)
class Section:
    """Výsledok čítania jednej časti: buď `data`, alebo `reason`, prečo je neznáma."""

    source_url: str
    data: dict[str, Any] | None = None
    reason: str | None = None
    source_time: datetime | None = None
    source_time_note: str | None = None

    def to_dict(self) -> dict[str, Any]:
        return {
            "known": self.data is not None,
            "reason": self.reason,
            "source_url": self.source_url,
            "source_time": self.source_time.isoformat() if self.source_time else None,
            "source_time_note": self.source_time_note or (None if self.source_time else NO_TIME),
            "data": self.data,
        }


@dataclass(frozen=True)
class Failure:
    """Stránku sa nepodarilo stiahnuť."""

    reason: str


SectionParser = Callable[[BeautifulSoup, str], Section]


@dataclass(frozen=True)
class Resort:
    id: str
    name: str
    region: str
    website: str
    bottom: Station
    top: Station
    pages: Mapping[str, str]  # kľúč stránky -> pevná URL
    parsers: Mapping[str, tuple[str, SectionParser]]  # časť -> (kľúč stránky, funkcia)

    @property
    def hosts(self) -> frozenset[str]:
        return frozenset(urlsplit(url).hostname or "" for url in self.pages.values())

    def parse(self, pages: Mapping[str, str | Failure]) -> dict[str, Section]:
        """Každá časť sa číta samostatne: chyba v jednej tabuľke nezahodí ostatné."""
        soups = {
            k: v if isinstance(v, Failure) else BeautifulSoup(v, "html.parser") for k, v in pages.items()
        }
        result = {}
        for name in SECTIONS:
            if name not in self.parsers:
                result[name] = Section(
                    self.website, reason="stredisko tento údaj na čítaných stránkach neuvádza"
                )
                continue
            key, parser = self.parsers[name]
            url, soup = self.pages[key], soups[key]
            if isinstance(soup, Failure):
                result[name] = Section(url, reason=f"stiahnutie zlyhalo: {soup.reason}")
                continue
            try:
                result[name] = parser(soup, url)
            except ParseError as exc:
                result[name] = Section(url, reason=f"čítanie zlyhalo: {exc}")
            except (AttributeError, IndexError, KeyError, TypeError, ValueError) as exc:
                result[name] = Section(
                    url, reason=f"čítanie zlyhalo: nečakaná štruktúra ({type(exc).__name__})"
                )
        return result


def text(node: Tag | None, limit: int = 80) -> str | None:
    return None if node is None else clean(node.get_text(" "), limit)


def need(node: Tag | None, what: str) -> Tag:
    if node is None:
        raise ParseError(f"nenašlo sa: {what}")
    return node


def rows(items: list[dict[str, Any]], what: str) -> list[dict[str, Any]]:
    """Prázdna tabuľka je chyba čítania, nie 'nula lanoviek'."""
    if not items:
        raise ParseError(f"tabuľka je prázdna: {what}")
    return items


def lifts_data(items: list[dict[str, Any]], **extra: Any) -> dict[str, Any]:
    """Počty rátame z riadkov. Bobová dráha a zipline nie sú lyžiarske zariadenia, nepočítajú sa."""
    ski = [i for i in rows(items, "lanovky") if i["ski"]]
    return {**counts(ski), **extra, "items": items}


def slopes_data(items: list[dict[str, Any]], **extra: Any) -> dict[str, Any]:
    rows(items, "zjazdovky")
    lengths = [i["length_m"] for i in items if i["status"] == "open"]
    known = [x for x in lengths if x is not None]
    return {
        **counts(items),
        "open_length_m": sum(known) if len(known) == len(lengths) else None,
        **extra,
        "items": items,
    }


def counts(items: list[dict[str, Any]]) -> dict[str, int]:
    return {
        "open": sum(i["status"] == "open" for i in items),
        "unknown": sum(i["status"] == "unknown" for i in items),
        "total": len(items),
    }


def snow_data(items: list[dict[str, Any]], **extra: Any) -> dict[str, Any]:
    depths = [i["depth_cm"] for i in rows(items, "sneh") if i["depth_cm"] is not None]
    return {
        "min_cm": min(depths, default=None),
        "max_cm": max(depths, default=None),
        **extra,
        "items": items,
    }


def is_ski_lift(name: str | None) -> bool:
    lowered = (name or "").casefold()
    return not any(word in lowered for word in ("zipline", "bobová", "coaster"))
