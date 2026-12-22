"""Slušné sťahovanie a ochrana pred SSRF."""

import httpx
import pytest

from firn.config import MAX_RESPONSE_BYTES, USER_AGENT
from firn.fetcher import FetchError
from firn.testing import FakeWeb

pytestmark = pytest.mark.anyio
URL, HOSTS = "https://example.sk/sneh", {"example.sk"}


@pytest.mark.parametrize(
    "url",
    [
        "http://example.sk/",
        "https://127.0.0.1/",
        "https://169.254.169.254/latest/meta-data",
        "https://localhost/",
        "https://[::1]/",
        "https://example.sk:8443/",
        "https://example.sk@evil.test/",
        "https://user:pw@example.sk/",
        "https://example.sk.evil.test/",
        "file:///etc/passwd",
        "ftp://example.sk/",
    ],
)
async def test_ssrf_urls_are_refused_without_any_request(url):
    web = FakeWeb({})
    with pytest.raises(FetchError, match="povolených"):
        await web.fetcher().get(url, HOSTS)
    assert web.requests == []


@pytest.mark.parametrize(
    "target", ["http://127.0.0.1/", "https://169.254.169.254/", "//evil.test/x", "http://example.sk/"]
)
async def test_ssrf_redirect_is_not_followed(target):
    web = FakeWeb({URL: httpx.Response(302, headers={"location": target})})
    with pytest.raises(FetchError, match="povolených"):
        await web.fetcher().get(URL, HOSTS)
    assert [r.url.host for r in web.requests] == ["example.sk", "example.sk"]


async def test_redirect_on_same_host_and_loop():
    web = FakeWeb({URL: httpx.Response(301, headers={"location": "/novy"}), "https://example.sk/novy": "ok"})
    assert await web.fetcher().get(URL, HOSTS) == "ok"
    web = FakeWeb({URL: httpx.Response(302, headers={"location": URL})})
    with pytest.raises(FetchError, match="presmerovaní"):
        await web.fetcher().get(URL, HOSTS)


async def test_robots_disallow_missing_and_broken():
    pages = {URL: "ok"}
    with pytest.raises(FetchError, match="robots"):
        await FakeWeb(pages, robots="User-agent: *\nDisallow: /sneh").fetcher().get(URL, HOSTS)
    assert await FakeWeb(pages, robots=httpx.Response(404)).fetcher().get(URL, HOSTS) == "ok"
    with pytest.raises(FetchError, match="robots"):
        await FakeWeb(pages, robots=httpx.Response(500)).fetcher().get(URL, HOSTS)


async def test_robots_is_cached_and_user_agent_sent():
    web = FakeWeb({URL: "ok"})
    fetcher = web.fetcher()
    await fetcher.get(URL, HOSTS)
    await fetcher.get(URL, HOSTS)
    assert [r.url.path for r in web.requests] == ["/robots.txt", "/sneh", "/sneh"]
    assert {r.headers["user-agent"] for r in web.requests} == {USER_AGENT}


async def test_too_large_response():
    with pytest.raises(FetchError, match="veľká"):
        await FakeWeb({URL: "x" * (MAX_RESPONSE_BYTES + 1)}).fetcher().get(URL, HOSTS)


async def test_timeout_and_blocking_have_reason():
    def slow(request):
        raise httpx.ReadTimeout("t", request=request)

    with pytest.raises(FetchError, match="časový limit"):
        await FakeWeb({URL: slow}).fetcher().get(URL, HOSTS)
    with pytest.raises(FetchError, match="HTTP 403"):
        await FakeWeb({URL: httpx.Response(403)}).fetcher().get(URL, HOSTS)
