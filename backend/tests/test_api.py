import asyncio

import pytest
from fastapi.testclient import TestClient

from firn.api import create_app


@pytest.fixture
def client(service):
    asyncio.run(service.refresh_all())
    with TestClient(create_app(service, auto_refresh=False)) as c:
        yield c


def test_endpoints(client):
    assert client.get("/health").json() == {"status": "ok"}
    resorts = client.get("/api/resorts").json()["resorts"]
    assert [r["id"] for r in resorts] == ["jasna", "kubinska", "velka-raca", "kalnica"]
    assert "items" not in resorts[0]["sections"]["lifts"]["data"]
    detail = client.get("/api/resorts/jasna").json()
    assert detail["sections"]["lifts"]["data"]["items"][0]["code"] == "A1"
    assert client.get("/api/resorts/jasna/history").json()["items"][0]["snow_max_cm"] == 60
    assert client.get("/api/resorts/jasna/forecast").json()["known"]


def test_requests_never_trigger_download(client, web):
    before = len(web.requests)
    for path in ("", "/jasna", "/jasna/history", "/jasna/forecast"):
        client.get(f"/api/resorts{path}")
    assert len(web.requests) == before


@pytest.mark.parametrize(
    "bad", ["neexistuje", "x" * 5000, "' OR 1=1--", "jasna;DROP TABLE sections", "JASNA", "%00"]
)
@pytest.mark.parametrize("suffix", ["", "/history", "/forecast"])
def test_bad_ids(client, bad, suffix):
    response = client.get(f"/api/resorts/{bad}{suffix}")
    assert response.status_code in (404, 422)
    assert client.get("/api/resorts/jasna").status_code == 200


@pytest.mark.parametrize("query", ["days=0", "days=9999", "days=1 OR 1=1", "limit=100000", "limit=-1"])
def test_bad_query(client, query):
    assert client.get(f"/api/resorts/jasna/history?{query}").status_code == 422


def test_before_first_download_everything_is_unknown(service):
    with TestClient(create_app(service, auto_refresh=False)) as c:
        sections = c.get("/api/resorts/jasna").json()["sections"]
        assert all(s["known"] is False and s["reason"] for s in sections.values())
        assert c.get("/api/resorts/jasna/forecast").json()["known"] is False


def test_store_treats_sql_as_text(service):
    evil = "x'; DROP TABLE sections; --"
    assert service.store.latest(evil, evil) is None
    service.store.add(evil, service.now(), {evil: {"known": True, "a": evil}})
    assert service.store.latest(evil, evil)[1]["a"] == evil


def test_web_is_served_with_safe_headers(client):
    page = client.get("/")
    assert page.status_code == 200 and "<title>Firn</title>" in page.text
    assert "default-src 'self'" in page.headers["content-security-policy"]
    assert client.get("/app.js").headers["content-type"].startswith("text/javascript")
    assert client.get("/manifest.webmanifest").headers["content-type"].startswith("application/manifest+json")
    assert client.get("/..%2f..%2fREADME.md").status_code == 404
    assert client.get("/api/neexistuje").status_code == 404
