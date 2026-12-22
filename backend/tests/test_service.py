import json
from datetime import timedelta

import httpx
import pytest

from firn.config import backoff, fetch_interval
from firn.forecast import HOST
from firn.resorts import RESORTS
from firn.service import Service
from firn.testing import NOW

pytestmark = pytest.mark.anyio


async def test_fresh_data_has_source_and_times(service):
    assert await service.refresh("jasna")
    lifts = service.status("jasna")["sections"]["lifts"]
    assert lifts["stale"] is False
    assert lifts["source_url"].startswith("https://laravel.jasna.sk/")
    assert lifts["source_time"] == "2026-12-22T18:30:00+01:00"
    assert lifts["fetched_at"] == "2026-12-22T19:00:00+01:00"


async def test_at_most_once_per_30_minutes(service, web, clock):
    await service.refresh("kalnica")
    clock.forward(minutes=29)
    assert not await service.refresh("kalnica")
    assert len(web.page_requests) == 1
    clock.forward(minutes=1)
    assert await service.refresh("kalnica")
    assert len(web.page_requests) == 2


async def test_limit_is_shared_between_processes(service, web, clock):
    other = Service(type(service.store)(service.store.path), web.fetcher(), clock)
    assert await service.refresh("kalnica")
    assert not await other.refresh("kalnica")
    assert other.status("kalnica")["sections"]["snow"]["known"]


async def test_failure_is_unknown_and_old_value_only_as_last_known(service, web, clock):
    await service.refresh("kalnica")
    web.pages = {}
    clock.forward(minutes=30)
    await service.refresh("kalnica")
    snow = service.status("kalnica")["sections"]["snow"]
    assert snow["known"] is False and snow["data"] is None
    assert "HTTP 404" in snow["reason"]
    assert snow["last_known"]["data"]["max_cm"] == 30
    assert snow["last_known"]["stale"] is True


async def test_backoff_grows_and_resets(service, web, clock):
    good, web.pages = web.pages, {}
    await service.refresh("kalnica")
    clock.forward(minutes=59)
    assert not await service.refresh("kalnica")
    clock.forward(minutes=1)
    assert await service.refresh("kalnica")
    clock.forward(minutes=60)
    assert not await service.refresh("kalnica")
    web.pages = good
    clock.forward(minutes=60)
    assert await service.refresh("kalnica")
    assert service.store.failures("kalnica") == 0


async def test_retry_after_is_respected(service, web, clock):
    url = RESORTS["kalnica"].pages["main"]
    web.pages[url] = httpx.Response(429, headers={"retry-after": "36000"})
    await service.refresh("kalnica")
    clock.forward(hours=9)
    assert not await service.refresh("kalnica")
    clock.forward(hours=1)
    assert await service.refresh("kalnica")


def test_night_interval_and_backoff_cap():
    assert fetch_interval(NOW) == timedelta(minutes=30)
    assert fetch_interval(NOW.replace(hour=23)) == timedelta(hours=2)
    assert backoff(NOW, 50) == timedelta(hours=6)


async def test_old_source_time_is_stale(service):
    await service.refresh("velka-raca")
    sections = service.status("velka-raca")["sections"]
    assert sections["status"]["stale"] is True  # 21. 12. 05:15 je viac než 24 h
    assert sections["snow"]["stale"] is True
    assert sections["weather"]["stale"] is None  # bez času na stránke vek netvrdíme


async def test_everything_goes_stale_when_fetching_stops(service, clock):
    await service.refresh("kalnica")
    clock.forward(hours=4)
    assert service.status("kalnica")["sections"]["snow"]["stale"] is True


async def test_history_records_errors(service, web, clock):
    await service.refresh("kalnica")
    web.pages = {}
    clock.forward(hours=1)
    await service.refresh("kalnica")
    newest, oldest = service.history("kalnica")
    assert newest["snow_max_cm"] is None and "snow" in newest["errors"]
    assert oldest["snow_max_cm"] == 30 and oldest["state"] == "closed"


async def test_forecast_for_both_stations(service, web, clock):
    assert await service.refresh_forecast("jasna")
    result = service.forecast("jasna")
    assert result["attribution"]["license"] == "CC BY 4.0"
    assert result["data"]["bottom"]["elevation_m"] == 1117
    assert result["data"]["top"]["elevation_m"] == 2004
    assert len(result["data"]["top"]["days"]) == 7
    request = web.requests[-1]
    assert request.url.params["elevation"] == "1117,2004"
    assert not await service.refresh_forecast("jasna")


@pytest.mark.parametrize("body", ["", "[]", '{"error": true}', json.dumps([{"daily": {"time": ["x"]}}] * 2)])
async def test_bad_forecast_is_unknown(service, web, body):
    web.pages[HOST] = lambda _: httpx.Response(200, text=body)
    await service.refresh_forecast("jasna")
    result = service.forecast("jasna")
    assert result["known"] is False and result["reason"]


async def test_old_forecast_is_marked_after_failure(service, web, clock):
    await service.refresh_forecast("jasna")
    web.pages[HOST] = httpx.Response(500)
    clock.forward(hours=1)
    await service.refresh_forecast("jasna")
    result = service.forecast("jasna")
    assert result["known"] and result["stale"] and "500" in result["reason"]
