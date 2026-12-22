import pytest

from firn.clean import clean, integer, local_time, status
from firn.resorts import RESORTS
from firn.resorts.base import SECTIONS, Failure


def test_jasna(html):
    s = RESORTS["jasna"].parse(html["jasna"])
    assert s["status"].data["state"] == "open"
    assert (s["lifts"].data["open"], s["lifts"].data["total"]) == (1, 2)
    assert s["lifts"].source_time.isoformat() == "2026-12-22T18:30:00+01:00"
    assert s["slopes"].source_time.isoformat() == "2026-12-22T18:24:00+01:00"
    assert [i["status"] for i in s["slopes"].data["items"]] == ["open", "closed"]
    assert s["slopes"].data["items"][1]["difficulty"] == ["hard"]
    assert [i["depth_cm"] for i in s["snow"].data["items"]] == [60, None]  # prázdne nie je 0
    assert s["weather"].data is None and s["weather"].reason


def test_jasna_status_comes_from_text_not_icon_number(html):
    page = html["jasna"]["lifts"].replace('alt="V prevádzke" title="V prevádzke"', 'alt="Údržba"')
    data = RESORTS["jasna"].parse({**html["jasna"], "lifts": page})["lifts"].data
    assert data["items"][0]["status"] == "unknown"
    assert (data["open"], data["unknown"]) == (0, 1)


def test_kubinska(html):
    s = RESORTS["kubinska"].parse(html["kubinska"])
    assert s["status"].data["state"] == "open"
    assert s["status"].data["hours"] == "8:30 - 15:30"
    assert (s["lifts"].data["open"], s["lifts"].data["total"]) == (1, 2)  # zipline sa nepočíta
    assert s["lifts"].source_time is None
    slope = s["slopes"].data["items"][0]
    assert (slope["code"], slope["name"], slope["length_m"]) == ("1a", "Pretekárska Super G I.", 1650)
    assert slope["difficulty"] == ["hard", "medium"]
    assert [i["depth_cm"] for i in s["snow"].data["items"]] == [50, None]
    assert s["weather"].data == {"temperature_c": 3.0, "description": "Oblačno"}


def test_kubinska_conflicting_icon_is_unknown(html):
    page = html["kubinska"]["lifts"].replace('alt="Tick"', 'alt="Cross"')
    items = RESORTS["kubinska"].parse({**html["kubinska"], "lifts": page})["lifts"].data["items"]
    assert [i["status"] for i in items] == ["unknown", "closed", "unknown"]


def test_velka_raca_keeps_both_dates_and_declared_counts(html):
    s = RESORTS["velka-raca"].parse(html["velka-raca"])
    assert s["status"].data["state"] == "closed"
    assert s["status"].data["notice"] == "Opäť otvoríme 25.12. o 8:30."
    assert s["status"].source_time.isoformat() == "2026-12-21T05:15:00+01:00"
    assert s["snow"].source_time.isoformat() == "2026-12-16T08:32:00+01:00"
    assert (s["lifts"].data["total"], s["lifts"].data["declared_total"]) == (1, 8)
    lift = s["lifts"].data["items"][0]
    assert (lift["name"], lift["type"], lift["length_m"]) == ("ALPHA Dedovka", "4-sedačka", 1200)
    slope = s["slopes"].data["items"][0]
    assert (slope["length_m"], slope["drop_m"], slope["difficulty"]) == (1300, 314, ["easy"])


def test_kalnica_ignores_old_news(html):
    s = RESORTS["kalnica"].parse(html["kalnica"])
    assert s["snow"].data["max_cm"] == 30  # nie 70 cm z novinky
    assert s["status"].data["state"] == "closed"
    assert s["status"].data["hours"] == "09:00 - 12:00, 13:00 - 16:00"
    assert s["snow"].source_time is None and s["snow"].source_time_note is None
    assert s["weather"].data["temperature_c"] == 6.5


def test_kalnica_without_conditions_does_not_fall_back_to_news(html):
    page = html["kalnica"]["main"].replace("Výška snehu", "Iné")
    s = RESORTS["kalnica"].parse({"main": page})
    assert s["snow"].data is None and "Výška snehu" in s["snow"].reason


@pytest.mark.parametrize("resort_id", RESORTS)
@pytest.mark.parametrize(
    "page", ["", "<html><body>Údržba</body></html>", "\x00<table>", "<table></table>" * 50]
)
def test_broken_page_is_unknown_with_reason(resort_id, page):
    resort = RESORTS[resort_id]
    sections = resort.parse(dict.fromkeys(resort.pages, page))
    assert set(sections) == set(SECTIONS)
    assert all(s.data is None and s.reason for s in sections.values())


def test_empty_table_is_not_zero_lifts(html):
    page = '<table id="lanovky_table"><tbody></tbody></table>'
    s = RESORTS["jasna"].parse({**html["jasna"], "lifts": page})
    assert s["lifts"].data is None and "prázdna" in s["lifts"].reason
    assert s["slopes"].data  # druhá tabuľka ostáva použiteľná


def test_failed_page_affects_only_its_sections(html):
    s = RESORTS["jasna"].parse({**html["jasna"], "slopes": Failure("vypršal časový limit")})
    assert s["lifts"].data and "časový limit" in s["snow"].reason


@pytest.mark.parametrize(
    ("raw", "expected"), [("1 650 m", 1650), ("60", 60), ("0", 0), ("-", None), ("", None), (None, None)]
)
def test_integer(raw, expected):
    assert integer(raw) == expected


def test_local_time_handles_formats_and_nonsense():
    assert local_time("21. 12. 2026 05:15").hour == 5
    assert local_time("16. 12. 2026 o 8:32").minute == 32
    assert local_time("32.13.2026 25:61") is None
    assert local_time("včera") is None


def test_status_needs_exact_text():
    assert status(" Otvorené ") == "open"
    assert status("nie je v prevádzke") == "unknown"


def test_clean_removes_invisible_characters_and_limits_length():
    assert clean("a\u200bb\u202ec\x1b[31m\U000e0041 d\n\te") == "abc[31m d e"
    assert len(clean("x" * 1_000_000, 80)) == 80
    assert clean(" \u200b ") is None
