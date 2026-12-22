from datetime import timedelta

import pytest

from firn import scoring
from firn.resorts import RESORTS
from firn.testing import NOW, forecast_json

pytestmark = pytest.mark.anyio
TODAY = NOW.date()
TOMORROW = TODAY + timedelta(days=1)


async def scores(service, day=TOMORROW):
    await service.refresh_all()
    return {r: scoring.score(service.status(r), service.forecast(r), day, TODAY) for r in RESORTS}


async def test_open_resort_beats_closed(service):
    result = await scores(service)
    order = [s["resort_id"] for s in scoring.rank(list(result.values()))]
    assert set(order[:2]) == {"jasna", "kubinska"}
    assert result["velka-raca"]["parts"]["prevadzka"]["points"] == 0
    assert any("nie je potvrdený" in w for w in result["jasna"]["warnings"])


async def test_points_are_explained_and_add_up(service):
    for s in (await scores(service)).values():
        assert s["score"] == pytest.approx(sum(p["points"] for p in s["parts"].values()), abs=0.1)
        assert all(p["reasons"] and 0 <= p["points"] <= p["max"] for p in s["parts"].values())
        assert s["max_score"] == 100


async def test_unknown_gives_zero_and_incomplete(service, web):
    web.pages = {}
    s = (await scores(service))["jasna"]
    assert s["state"] == "unknown" and s["complete"] is False
    assert s["parts"]["sneh"]["points"] == 0 and "HTTP 404" in s["parts"]["sneh"]["reasons"][0]


def test_wind_and_rain_lower_the_score():
    def points(**kw):
        days = [
            {
                "date": TOMORROW.isoformat(),
                "temp_max_c": -2,
                "gusts_kmh": 10,
                "snowfall_cm": 0,
                "precipitation_mm": 0,
                **kw,
            }
        ]
        data = {"bottom": {"days": days}, "top": {"days": days}}
        return scoring._weather({"known": True, "data": data}, TOMORROW)["points"]

    assert points(gusts_kmh=90) < points(gusts_kmh=50) < points() < points(snowfall_cm=10)
    assert points(precipitation_mm=8, temp_max_c=4) < points()


def test_day_outside_forecast_is_unknown():
    data = {"bottom": {"days": []}, "top": {"days": []}}
    assert scoring._weather({"known": True, "data": data}, TOMORROW)["known"] is False
    assert forecast_json()["daily"]["time"][1] == TOMORROW.isoformat()
