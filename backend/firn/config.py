"""Nastavenia. Všetko má bezpečnú predvolenú hodnotu a dá sa zmeniť premennou prostredia."""

from __future__ import annotations

import os
from datetime import datetime, timedelta
from pathlib import Path
from zoneinfo import ZoneInfo

TZ = ZoneInfo("Europe/Bratislava")
# Zámerne bez osobných údajov.
USER_AGENT = "ski-status-reader/0.1 (nekomercny osobny projekt)"

MIN_INTERVAL = timedelta(minutes=30)
NIGHT_INTERVAL = timedelta(hours=2)
NIGHT_FROM, NIGHT_TO = 21, 6
MAX_BACKOFF = timedelta(hours=6)
FORECAST_INTERVAL = timedelta(hours=1)

HTTP_TIMEOUT = 15.0
MAX_RESPONSE_BYTES = 2_000_000
MAX_REDIRECTS = 3


def db_path() -> Path:
    default = Path(__file__).resolve().parents[1] / "data" / "firn.sqlite3"
    return Path(os.environ.get("FIRN_DB", default))


def web_dir() -> Path:
    return Path(os.environ.get("FIRN_WEB", Path(__file__).resolve().parents[2] / "web"))


def fetch_interval(now: datetime) -> timedelta:
    """Cez deň 30 minút, v noci (21:00–6:00) 2 hodiny."""
    hour = now.astimezone(TZ).hour
    return NIGHT_INTERVAL if hour >= NIGHT_FROM or hour < NIGHT_TO else MIN_INTERVAL


def backoff(now: datetime, failures: int) -> timedelta:
    """Po každom ďalšom zlyhaní sa čakanie zdvojnásobí, najviac na 6 hodín."""
    return max(fetch_interval(now), min(MIN_INTERVAL * 2 ** min(failures, 10), MAX_BACKOFF))
