"""Pomôcky pre testy backendu aj MCP: falošná sieť, žiadne živé weby."""

from __future__ import annotations

from collections.abc import Callable, Mapping
from datetime import datetime, timedelta

import httpx

from .config import TZ
from .fetcher import Fetcher
from .forecast import FIELDS, HOST
from .resorts import RESORTS

NOW = datetime(2026, 12, 22, 19, 0, tzinfo=TZ)

Reply = str | httpx.Response | Callable[[httpx.Request], httpx.Response]


class FakeWeb:
    """Odpovedá podľa URL a pamätá si, čo sa žiadalo."""

    def __init__(self, pages: Mapping[str, Reply], robots: Reply | None = None):
        self.pages = dict(pages)
        self.robots = robots or httpx.Response(404)
        self.requests: list[httpx.Request] = []

    def __call__(self, request: httpx.Request) -> httpx.Response:
        self.requests.append(request)
        if request.url.path == "/robots.txt":
            reply = self.robots
        elif request.url.host == HOST:
            reply = self.pages.get(HOST) or httpx.Response(200, json=[forecast_json(), forecast_json()])
        else:
            reply = self.pages.get(str(request.url), httpx.Response(404))
        if callable(reply):
            return reply(request)
        if isinstance(reply, str):
            return httpx.Response(200, text=reply)
        return httpx.Response(reply.status_code, headers=reply.headers, content=reply.content)

    @property
    def page_requests(self) -> list[str]:
        return [str(r.url) for r in self.requests if r.url.path != "/robots.txt" and r.url.host != HOST]

    def fetcher(self) -> Fetcher:
        return Fetcher(transport=httpx.MockTransport(self))


def forecast_json(**override: float) -> dict:
    values = {"temperature_2m_max": -2.0, "temperature_2m_min": -8.0, "weather_code": 3, **override}
    days = [(NOW + timedelta(days=i)).date().isoformat() for i in range(7)]
    return {"daily": {"time": days, **{field: [values.get(field, 0)] * 7 for field in FIELDS}}}


def pages_from(fixtures: Mapping[str, Mapping[str, str]]) -> dict[str, Reply]:
    return {RESORTS[r].pages[key]: html for r, pages in fixtures.items() for key, html in pages.items()}


class Clock:
    def __init__(self, now: datetime = NOW):
        self.value = now

    def __call__(self) -> datetime:
        return self.value

    def forward(self, **delta: float) -> None:
        self.value += timedelta(**delta)
