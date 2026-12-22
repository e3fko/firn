"""Čistenie textu z cudzích webov. Text je nedôveryhodný: iba dáta, nikdy pokyny."""

from __future__ import annotations

import re
import unicodedata
from datetime import datetime

from .config import TZ

MAX_NAME = 80
MAX_NOTICE = 400


def clean(text: str | None, limit: int = MAX_NAME) -> str | None:
    """Odstráni riadiace a neviditeľné znaky (vrátane zmeny smeru textu), zlúči medzery a skráti."""
    if text is None:
        return None
    # C* = riadiace, formátovacie (zero-width, bidi, "tag" znaky), súkromné a nepriradené znaky.
    chars = (" " if ch.isspace() else ch for ch in text[: limit * 50])
    text = "".join(ch for ch in chars if not unicodedata.category(ch).startswith("C"))
    text = re.sub(r"\s+", " ", text).strip()
    if not text:
        return None
    return text if len(text) <= limit else text[: limit - 1].rstrip() + "…"


def number(text: str | None) -> float | None:
    """'1 650 m' -> 1650.0; prázdne, '-' alebo text bez čísla -> None (nikdy nie 0)."""
    match = re.search(r"-?\d+(?:\s\d{3})*(?:[.,]\d+)?", clean(text) or "")
    return float(re.sub(r"\s", "", match.group()).replace(",", ".")) if match else None


def integer(text: str | None) -> int | None:
    value = number(text)
    return None if value is None else round(value)


def local_time(text: str | None) -> datetime | None:
    """Nájde 'DD.MM.RRRR HH:MM' (aj s medzerami) a vráti čas v pásme Europe/Bratislava."""
    match = re.search(r"(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4})\D{1,5}(\d{1,2}):(\d{2})", clean(text, 400) or "")
    if not match:
        return None
    day, month, year, hour, minute = map(int, match.groups())
    try:
        return datetime(year, month, day, hour, minute, tzinfo=TZ)
    except ValueError:
        return None


OPEN = {"v prevádzke", "otvorené", "stredisko otvorené", "otvorený"}
CLOSED = {"mimo prevádzky", "zatvorené", "stredisko zatvorené", "zatvorený"}


def status(text: str | None) -> str:
    """Presná zhoda s textom, ktorý stránka naozaj používa. Všetko ostatné je 'unknown'."""
    key = (clean(text) or "").casefold()
    return "open" if key in OPEN else "closed" if key in CLOSED else "unknown"
