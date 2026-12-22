from pathlib import Path

import pytest

from firn.service import Service
from firn.store import Store
from firn.testing import Clock, FakeWeb, pages_from

HERE = Path(__file__).parent / "fixtures"


def fixture_html(name: str) -> str:
    return (HERE / f"{name}.html").read_text(encoding="utf-8")


@pytest.fixture
def html():
    return {
        "jasna": {"lifts": fixture_html("jasna_lifts"), "slopes": fixture_html("jasna_slopes")},
        "kubinska": {"slopes": fixture_html("kubinska_slopes"), "lifts": fixture_html("kubinska_lifts")},
        "velka-raca": {"main": fixture_html("raca")},
        "kalnica": {"main": fixture_html("kalnica")},
    }


@pytest.fixture
def web(html):
    return FakeWeb(pages_from(html))


@pytest.fixture
def clock():
    return Clock()


@pytest.fixture
def service(tmp_path, web, clock):
    return Service(Store(tmp_path / "test.sqlite3"), web.fetcher(), clock)


@pytest.fixture
def anyio_backend():
    return "asyncio"
