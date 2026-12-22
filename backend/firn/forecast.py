"""Predpoveď Open-Meteo pre dolnú a hornú stanicu (jeden dopyt pre obe)."""

from __future__ import annotations

import json
from typing import Any
from urllib.parse import urlencode

from .fetcher import Fetcher, FetchError
from .resorts import Resort
from .resorts.base import Station

HOST = "api.open-meteo.com"
DAYS = 7
ATTRIBUTION = {
    "text": "Weather data by Open-Meteo.com",
    "url": "https://open-meteo.com/",
    "license": "CC BY 4.0",
    "license_url": "https://creativecommons.org/licenses/by/4.0/",
}
FIELDS = {
    "temperature_2m_min": "temp_min_c",
    "temperature_2m_max": "temp_max_c",
    "snowfall_sum": "snowfall_cm",
    "precipitation_sum": "precipitation_mm",
    "wind_speed_10m_max": "wind_kmh",
    "wind_gusts_10m_max": "gusts_kmh",
    "weather_code": "weather_code",
}


def url(resort: Resort) -> str:
    stations = (resort.bottom, resort.top)
    query = {
        "latitude": ",".join(str(s.lat) for s in stations),
        "longitude": ",".join(str(s.lon) for s in stations),
        "elevation": ",".join(str(s.elevation_m) for s in stations),
        "daily": ",".join(FIELDS),
        "timezone": "Europe/Bratislava",
        "forecast_days": DAYS,
    }
    return f"https://{HOST}/v1/forecast?{urlencode(query, safe=',/')}"


def parse(resort: Resort, body: str) -> dict[str, Any]:
    try:
        bottom, top = json.loads(body)
        return {"bottom": _station(resort.bottom, bottom), "top": _station(resort.top, top)}
    except (ValueError, KeyError, TypeError, IndexError) as exc:
        raise FetchError(f"nečakaná odpoveď predpovede ({type(exc).__name__})") from None


def _station(station: Station, raw: dict[str, Any]) -> dict[str, Any]:
    daily = raw["daily"]
    days = [
        {"date": str(day)[:10], **{ours: _num(daily[theirs][i]) for theirs, ours in FIELDS.items()}}
        for i, day in enumerate(daily["time"])
    ]
    return {"name": station.name, "elevation_m": station.elevation_m, "days": days}


def _num(value: Any) -> float | int | None:
    return value if isinstance(value, (int, float)) and not isinstance(value, bool) else None


async def download(fetcher: Fetcher, resort: Resort) -> dict[str, Any]:
    # Verejné API určené pre programy; robots.txt sa týka prehliadania webu.
    return parse(resort, await fetcher.get(url(resort), {HOST}, robots=False))
