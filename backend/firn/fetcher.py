"""Slušné a bezpečné sťahovanie.

URL sú pevné v kóde, používateľ ich nikdy nezadáva. Okrem toho platí: iba https, iba povolený
hostiteľ (aj po presmerovaní), limit veľkosti, timeout a robots.txt. Odmietnutie neobchádzame.
"""

from __future__ import annotations

import time
from collections.abc import Iterable
from dataclasses import dataclass, field
from urllib.parse import urljoin, urlsplit
from urllib.robotparser import RobotFileParser

import httpx

from .config import HTTP_TIMEOUT, MAX_REDIRECTS, MAX_RESPONSE_BYTES, USER_AGENT

ROBOTS_TTL = 24 * 3600


class FetchError(Exception):
    def __init__(self, reason: str, retry_after: float | None = None):
        super().__init__(reason)
        self.retry_after = retry_after


@dataclass
class Fetcher:
    transport: httpx.AsyncBaseTransport | None = None  # v testoch falošná sieť
    _robots: dict[str, tuple[float, RobotFileParser]] = field(default_factory=dict)

    async def get(self, url: str, hosts: Iterable[str], *, robots: bool = True) -> str:
        allowed = frozenset(hosts)
        self._check(url, allowed)
        async with httpx.AsyncClient(
            transport=self.transport,
            timeout=HTTP_TIMEOUT,
            headers={"User-Agent": USER_AGENT},
            follow_redirects=False,
            trust_env=False,
        ) as client:
            if robots and not await self._robots_allow(client, url):
                raise FetchError("robots.txt sťahovanie nepovoľuje alebo je nedostupný")
            status, body = await self._request(client, url, allowed, robots)
        if status != 200:
            raise FetchError(f"server odpovedal HTTP {status}")
        return body

    @staticmethod
    def _check(url: str, allowed: frozenset[str]) -> None:
        parts = urlsplit(url)
        if parts.scheme != "https" or parts.hostname not in allowed or parts.port not in (None, 443):
            raise FetchError("adresa nie je v zozname povolených")
        if parts.username or parts.password:
            raise FetchError("adresa nie je v zozname povolených")

    async def _request(
        self, client: httpx.AsyncClient, url: str, allowed: frozenset[str], robots: bool
    ) -> tuple[int, str]:
        try:
            for _ in range(MAX_REDIRECTS + 1):
                async with client.stream("GET", url) as response:
                    if response.is_redirect:
                        url = urljoin(url, response.headers.get("location", ""))
                        self._check(url, allowed)
                    else:
                        if response.status_code in (429, 503):
                            raise FetchError(
                                f"server odpovedal HTTP {response.status_code}",
                                _seconds(response.headers.get("retry-after")),
                            )
                        return response.status_code, await self._read(response)
                if robots and not await self._robots_allow(client, url):
                    raise FetchError("robots.txt sťahovanie nepovoľuje alebo je nedostupný")
        except httpx.TimeoutException:
            raise FetchError("vypršal časový limit") from None
        except httpx.HTTPError as exc:
            raise FetchError(f"chyba spojenia ({type(exc).__name__})") from None
        raise FetchError("priveľa presmerovaní")

    @staticmethod
    async def _read(response: httpx.Response) -> str:
        data = bytearray()
        async for chunk in response.aiter_bytes():
            data += chunk
            if len(data) > MAX_RESPONSE_BYTES:
                raise FetchError("odpoveď je príliš veľká")
        return data.decode(response.charset_encoding or "utf-8", errors="replace")

    async def _robots_allow(self, client: httpx.AsyncClient, url: str) -> bool:
        """RFC 9309: 4xx = bez obmedzení, chyba siete alebo 5xx = nesťahovať."""
        host = urlsplit(url).hostname or ""
        cached = self._robots.get(host)
        if cached is None or time.monotonic() - cached[0] > ROBOTS_TTL:
            parser = RobotFileParser()
            try:
                status, body = await self._request(
                    client, f"https://{host}/robots.txt", frozenset({host}), robots=False
                )
            except FetchError:
                return False  # neukladáme, nabudúce skúsime znova
            if 200 <= status < 300:
                parser.parse(body.splitlines())
            elif 400 <= status < 500:
                parser.parse([])
            else:
                return False
            cached = (time.monotonic(), parser)
            self._robots[host] = cached
        return cached[1].can_fetch(USER_AGENT, url)


def _seconds(value: str | None) -> float | None:
    return min(float(value), 86400.0) if value and value.isdigit() else None
