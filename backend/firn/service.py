"""Spája sťahovanie, úložisko a pravidlá zastarania. Používa ho API aj MCP server."""

from __future__ import annotations

import asyncio
from collections.abc import Callable
from datetime import UTC, datetime, timedelta
from typing import Any

from . import forecast as weather
from .config import FORECAST_INTERVAL, TZ, backoff, db_path, fetch_interval
from .fetcher import Fetcher, FetchError
from .resorts import RESORTS
from .resorts.base import SECTIONS, Failure, Resort, Station
from .store import Store

MAX_FETCH_AGE = timedelta(hours=3)
# Ako starý smie byť čas uvedený na stránke, kým údaj označíme za zastaraný.
MAX_SOURCE_AGE = {
    "status": timedelta(hours=24),
    "lifts": timedelta(hours=24),
    "slopes": timedelta(hours=24),
    "snow": timedelta(hours=36),
    "weather": timedelta(hours=3),
}


class UnknownResort(KeyError):
    pass


def _now() -> datetime:
    return datetime.now(UTC)


def _iso(ts: float) -> str:
    return datetime.fromtimestamp(ts, TZ).isoformat(timespec="seconds")


class Service:
    def __init__(
        self,
        store: Store | None = None,
        fetcher: Fetcher | None = None,
        now: Callable[[], datetime] = _now,
    ):
        self.store = store or Store(db_path())
        self.fetcher = fetcher or Fetcher()
        self.now = now

    @staticmethod
    def resort(resort_id: str) -> Resort:
        """Iba presné ID zo zoznamu v kóde. Nič iné sa ďalej nedostane."""
        try:
            return RESORTS[resort_id]
        except KeyError:
            raise UnknownResort(resort_id) from None

    # --- sťahovanie ---

    async def refresh(self, resort_id: str) -> bool:
        """Stiahne stredisko, ak už prešiel povolený interval. Vráti, či sa sťahovalo."""
        resort, now = self.resort(resort_id), self.now()
        if not self.store.claim(resort.id, now, fetch_interval(now)):
            return False
        pages: dict[str, str | Failure] = {}
        retry_after = 0.0
        for key, url in resort.pages.items():
            try:
                pages[key] = await self.fetcher.get(url, resort.hosts)
            except FetchError as exc:
                pages[key] = Failure(str(exc))
                retry_after = max(retry_after, exc.retry_after or 0)
        parsed = {name: section.to_dict() for name, section in resort.parse(pages).items()}
        self.store.add(resort.id, now, parsed)
        failed = any(isinstance(p, Failure) for p in pages.values())
        self._reschedule(resort.id, now, failed, retry_after, fetch_interval(now))
        return True

    async def refresh_forecast(self, resort_id: str) -> bool:
        resort, now = self.resort(resort_id), self.now()
        key = f"forecast:{resort.id}"
        if not self.store.claim(key, now, FORECAST_INTERVAL):
            return False
        try:
            self.store.save_forecast(resort.id, now, await weather.download(self.fetcher, resort))
        except FetchError as exc:
            self.store.fail_forecast(resort.id, str(exc))
            self._reschedule(key, now, True, exc.retry_after or 0, FORECAST_INTERVAL)
        else:
            self._reschedule(key, now, False, 0, FORECAST_INTERVAL)
        return True

    def _reschedule(
        self, key: str, now: datetime, failed: bool, retry_after: float, normal: timedelta
    ) -> None:
        failures = self.store.failures(key) + 1 if failed else 0
        wait = max(backoff(now, failures), timedelta(seconds=retry_after)) if failed else normal
        self.store.finish(key, failures, now + wait)

    async def refresh_all(self) -> None:
        """Rôzne strediská naraz, stránky jedného strediska po sebe."""
        await asyncio.gather(*(job(r) for r in RESORTS for job in (self.refresh, self.refresh_forecast)))

    # --- čítanie ---

    def _present(self, name: str, fetched_ts: float, section: dict[str, Any]) -> dict[str, Any]:
        now = self.now()
        reasons = []
        fetched = datetime.fromtimestamp(fetched_ts, UTC)
        if now - fetched > MAX_FETCH_AGE:
            reasons.append("dlho sa nepodarilo stiahnuť novšie údaje")
        if section["source_time"]:
            source = datetime.fromisoformat(section["source_time"])
            if now - source > MAX_SOURCE_AGE[name]:
                reasons.append("stredisko údaj dlho neaktualizovalo")
            elif source - now > timedelta(hours=1):
                reasons.append("čas na stránke je v budúcnosti")
        stale: bool | None = True if reasons else False if section["source_time"] else None
        if not section["known"]:
            stale = None
        elif stale is None:
            reasons.append("vek údaja sa nedá overiť: stránka neuvádza čas")
        return {**section, "fetched_at": _iso(fetched_ts), "stale": stale, "stale_reasons": reasons}

    def _section(self, resort_id: str, name: str, website: str) -> dict[str, Any]:
        row = self.store.latest(resort_id, name)
        if row is None:
            return {
                "known": False,
                "reason": "údaje sa ešte nestiahli",
                "source_url": website,
                "source_time": None,
                "source_time_note": None,
                "data": None,
                "fetched_at": None,
                "stale": None,
                "stale_reasons": [],
                "last_known": None,
            }
        view = {**self._present(name, *row), "last_known": None}
        if not view["known"] and (old := self.store.latest(resort_id, name, known_only=True)):
            # Starý údaj nikdy nevraciame ako aktuálny, iba oddelene a označený.
            view["last_known"] = {**self._present(name, *old), "stale": True}
        return view

    def status(self, resort_id: str) -> dict[str, Any]:
        r = self.resort(resort_id)
        return {**describe(r), "sections": {n: self._section(r.id, n, r.website) for n in SECTIONS}}

    def overview(self) -> list[dict[str, Any]]:
        """Zoznam bez jednotlivých riadkov tratí a lanoviek."""
        result = []
        for resort_id in RESORTS:
            view = self.status(resort_id)
            for section in view["sections"].values():
                for part in (section, section["last_known"]):
                    if part and part["data"]:
                        part["data"].pop("items", None)
            result.append(view)
        return result

    def history(self, resort_id: str, days: int = 7, limit: int = 200) -> list[dict[str, Any]]:
        r = self.resort(resort_id)
        found = self.store.history(r.id, self.now() - timedelta(days=days), limit)
        return [_history_row(ts, sections) for ts, sections in found]

    def forecast(self, resort_id: str) -> dict[str, Any]:
        r = self.resort(resort_id)
        base = {"resort_id": r.id, "source_url": weather.url(r), "attribution": weather.ATTRIBUTION}
        row = self.store.forecast(r.id)
        ts, payload, error = row or (0, None, "predpoveď sa ešte nestiahla")
        too_old = payload is not None and self.now() - datetime.fromtimestamp(ts, UTC) > MAX_FETCH_AGE
        return {
            **base,
            "known": payload is not None,
            "reason": error,
            "fetched_at": _iso(ts) if payload else None,
            "stale": (too_old or error is not None) if payload else None,
            "data": payload,
        }


def describe(r: Resort) -> dict[str, Any]:
    return {
        "id": r.id,
        "name": r.name,
        "region": r.region,
        "website": r.website,
        "bottom": _station(r.bottom),
        "top": _station(r.top),
    }


def _station(s: Station) -> dict[str, Any]:
    return {"name": s.name, "lat": s.lat, "lon": s.lon, "elevation_m": s.elevation_m, "source": s.source}


def _history_row(ts: float, sections: dict[str, dict]) -> dict[str, Any]:
    def value(section: str, key: str) -> Any:
        return (sections.get(section, {}).get("data") or {}).get(key)

    return {
        "fetched_at": _iso(ts),
        "state": value("status", "state") or "unknown",
        "lifts_open": value("lifts", "open"),
        "lifts_total": value("lifts", "total"),
        "slopes_open": value("slopes", "open"),
        "slopes_total": value("slopes", "total"),
        "snow_min_cm": value("snow", "min_cm"),
        "snow_max_cm": value("snow", "max_cm"),
        "source_times": {n: s["source_time"] for n, s in sections.items() if s["known"]},
        "errors": {n: s["reason"] for n, s in sections.items() if not s["known"]},
    }
