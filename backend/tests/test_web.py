"""Web v skutočnom prehliadači nad falošnými dátami. Bez Playwrightu sa preskočí.

Iný prehliadač než vstavaný Chromium: premenná FIRN_BROWSER s cestou k programu.
"""

import asyncio
import os
import socket
import threading
import time
from datetime import timedelta

import pytest

playwright = pytest.importorskip("playwright.sync_api")
import uvicorn  # noqa: E402

from firn.api import create_app  # noqa: E402
from firn.resorts import RESORTS  # noqa: E402
from firn.service import Service  # noqa: E402
from firn.store import Store  # noqa: E402
from firn.testing import NOW, Clock, FakeWeb, pages_from  # noqa: E402

XSS = "&lt;img src=x onerror=\"document.title='HACKED'\"&gt;&lt;script&gt;alert(1)&lt;/script&gt;"


class Server:
    def __init__(self, service):
        with socket.socket() as s:
            s.bind(("127.0.0.1", 0))
            self.port = s.getsockname()[1]
        self.url = f"http://127.0.0.1:{self.port}"
        app = create_app(service, auto_refresh=False)
        self.server = uvicorn.Server(uvicorn.Config(app, port=self.port, log_level="error"))
        self.thread = threading.Thread(target=self.server.run, daemon=True)
        self.thread.start()
        while not self.server.started:
            time.sleep(0.02)

    def stop(self):
        self.server.should_exit = True
        self.server.force_exit = True
        self.thread.join(timeout=10)


@pytest.fixture(scope="module")
def browser():
    with playwright.sync_playwright() as p:
        b = p.chromium.launch(executable_path=os.environ.get("FIRN_BROWSER") or None)
        yield b
        b.close()


@pytest.fixture
def server(tmp_path, html):
    html["velka-raca"]["main"] = html["velka-raca"]["main"].replace("Opäť otvoríme 25.12. o 8:30.", XSS)
    service = Service(Store(tmp_path / "web.sqlite3"), FakeWeb(pages_from(html)).fetcher(), Clock())
    # Playwright má v tomto vlákne vlastnú asyncio slučku.
    prepare = threading.Thread(target=lambda: asyncio.run(service.refresh_all()))
    prepare.start()
    prepare.join()
    s = Server(service)
    yield s
    s.stop()


@pytest.fixture
def page(browser, server):
    context = browser.new_context(viewport={"width": 375, "height": 800}, color_scheme="light")
    p = context.new_page()
    p.clock.set_fixed_time(NOW)
    p.problems = []
    p.on("pageerror", lambda e: p.problems.append(str(e)))
    p.on("console", lambda m: p.problems.append(m.text) if m.type == "error" else None)
    yield p
    context.close()


@pytest.mark.parametrize("width", [320, 375, 768, 1280])
def test_every_page_fits_and_has_no_errors(page, server, width):
    page.set_viewport_size({"width": width, "height": 800})
    page.goto(server.url)
    playwright.expect(page.locator(".board li")).to_have_count(4)
    for route in ["", *RESORTS]:
        page.goto(f"{server.url}/#/{route}")
        playwright.expect(page.locator("h1")).to_have_text(RESORTS[route].name if route else "Strediská")
        assert page.evaluate("document.documentElement.scrollWidth <= innerWidth"), route
    assert page.problems == []


def test_overview_and_detail_values(page, server):
    page.goto(server.url)
    jasna = page.locator(".board li").first
    playwright.expect(jasna).to_contain_text("Otvorené")
    playwright.expect(jasna).to_contain_text("1 z 2")
    playwright.expect(jasna).to_contain_text("údaje sú čerstvé")
    playwright.expect(page.locator(".board li").nth(2)).to_contain_text("zastaraná")
    jasna.locator("a").click()
    playwright.expect(page.locator("tbody tr").first).to_contain_text("Petra Vlhová")
    playwright.expect(page.locator("main")).to_contain_text("Chopok, 2004 m n. m.")
    page.goto(f"{server.url}/#/velka-raca")
    playwright.expect(page.locator("main")).to_contain_text("Sneh má vlastný dátum")
    page.goto(f"{server.url}/#/neexistuje")
    playwright.expect(page.locator("main")).to_contain_text("Také stredisko nepoznáme")


def test_text_from_resort_is_never_executed(page, server):
    page.goto(f"{server.url}/#/velka-raca")
    playwright.expect(page.locator(".note")).to_contain_text("<img src=x onerror=")
    assert page.locator(".note img, .note script").count() == 0
    assert "HACKED" not in page.title()


def test_dark_mode_is_remembered(page, server):
    def background():
        return page.evaluate("getComputedStyle(document.body).backgroundColor")

    page.goto(server.url)
    light = background()
    page.get_by_role("button", name="Tmavý režim").click()
    dark = background()
    assert dark != light
    page.reload()
    playwright.expect(page.get_by_role("button", name="Svetlý režim")).to_be_visible()
    assert background() == dark


def test_offline_shows_saved_data_with_warning(page, server):
    page.goto(server.url)
    page.evaluate("navigator.serviceWorker.ready.then(() => 1)")
    page.wait_for_function("navigator.serviceWorker.controller !== null")
    page.reload()
    playwright.expect(page.locator(".board li")).to_have_count(4)
    server.stop()
    page.clock.set_fixed_time(NOW + timedelta(hours=5))
    page.reload()
    playwright.expect(page.locator(".board li")).to_have_count(4)
    playwright.expect(page.locator("#banner")).to_contain_text("Server nie je dostupný")
    # Údaj, ktorý bol pri uložení čerstvý, medzitým zostarol.
    playwright.expect(page.locator(".board li").first).to_contain_text("zastaraná")


def test_is_installable(page, server):
    page.goto(server.url)
    page.evaluate("navigator.serviceWorker.ready.then(() => 1)")
    cdp = page.context.new_cdp_session(page)
    errors = [e["errorId"] for e in cdp.send("Page.getInstallabilityErrors")["installabilityErrors"]]
    # Playwright vždy používa inkognito, kde sa inštalovať nedá. Iná prekážka tam byť nesmie.
    assert set(errors) <= {"in-incognito"}
    assert cdp.send("Page.getAppManifest")["errors"] == []


def test_unknown_section_shows_reason_and_last_known(page, server):
    result = page.goto(server.url) and page.evaluate(
        """async () => {
          const { freshness, ageText, value, degrees } = await import('/logic.js');
          const now = Date.parse('2026-12-22T19:00:00+01:00');
          const base = { known: true, stale: false, source_time: null,
                         fetched_at: '2026-12-22T18:50:00+01:00' };
          const s = (o) => ({ ...base, ...o });
          return [
            freshness('snow', s({ stale: null }), now),
            freshness('snow', s({ source_time: '2026-12-22T07:00:00+01:00' }), now),
            freshness('snow', s({ source_time: '2026-12-16T08:32:00+01:00' }), now),
            freshness('snow', s({ fetched_at: '2026-12-22T10:00:00+01:00' }), now),
            ageText('snow', { known: false, reason: 'HTTP 500' }, now),
            value(null, 'cm'), value(0, 'cm'), degrees(-0.3),
          ];
        }"""
    )
    assert result == ["unverified", "fresh", "stale", "stale", "neznáme: HTTP 500", "–", "0 cm", "0"]


def test_resort_map_is_drawn_and_optional(page, server):
    page.goto(f"{server.url}/#/jasna")
    playwright.expect(page.locator(".map svg path.lift").first).to_be_attached()
    assert page.locator(".map svg path.slope").count() > 10
    box = page.locator(".map svg").bounding_box()
    assert box["width"] > 250 and box["height"] > 100
    # Bez mapy musí zvyšok stránky fungovať.
    # Na úrovni kontextu: požiadavku môže poslať service worker, nie stránka.
    page.context.route("**/maps/*.geojson", lambda route: route.fulfill(status=404))
    page.goto(f"{server.url}/#/kalnica")
    playwright.expect(page.locator("h1")).to_have_text(RESORTS["kalnica"].name)
    playwright.expect(page.locator("main")).to_contain_text("Lanovky a vleky")
    assert page.locator(".map").count() == 0
