"""SQLite. Všetky hodnoty idú cez parametre (?), nikdy skladaním textu SQL."""

from __future__ import annotations

import json
import sqlite3
from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime, timedelta
from pathlib import Path
from typing import Any

SCHEMA = """
CREATE TABLE IF NOT EXISTS sections (
    id INTEGER PRIMARY KEY,
    resort_id TEXT NOT NULL,
    section TEXT NOT NULL,
    fetched_at REAL NOT NULL,
    known INTEGER NOT NULL,
    payload TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS sections_lookup ON sections (resort_id, section, fetched_at);
CREATE TABLE IF NOT EXISTS schedule (
    key TEXT PRIMARY KEY,
    next_at REAL NOT NULL DEFAULT 0,
    failures INTEGER NOT NULL DEFAULT 0
);
CREATE TABLE IF NOT EXISTS forecasts (
    resort_id TEXT PRIMARY KEY,
    fetched_at REAL NOT NULL,
    payload TEXT NOT NULL,
    error TEXT
);
"""

Row = tuple[float, dict[str, Any]]


class Store:
    def __init__(self, path: Path | str):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        with self._db() as db:
            db.execute("PRAGMA journal_mode=WAL")
            db.executescript(SCHEMA)

    @contextmanager
    def _db(self) -> Iterator[sqlite3.Connection]:
        db = sqlite3.connect(self.path, timeout=10)
        try:
            with db:
                yield db
        finally:
            db.close()

    # --- plán sťahovania (spoločný pre API aj MCP proces) ---

    def claim(self, key: str, now: datetime, hold: timedelta) -> bool:
        """Atomicky si vyhradí sťahovanie. Aj pri dvoch procesoch uspeje iba jeden."""
        with self._db() as db:
            db.execute("INSERT OR IGNORE INTO schedule (key) VALUES (?)", (key,))
            done = db.execute(
                "UPDATE schedule SET next_at = ? WHERE key = ? AND next_at <= ?",
                ((now + hold).timestamp(), key, now.timestamp()),
            )
            return done.rowcount == 1

    def failures(self, key: str) -> int:
        with self._db() as db:
            row = db.execute("SELECT failures FROM schedule WHERE key = ?", (key,)).fetchone()
        return row[0] if row else 0

    def finish(self, key: str, failures: int, next_at: datetime) -> None:
        with self._db() as db:
            db.execute(
                "UPDATE schedule SET failures = ?, next_at = ? WHERE key = ?",
                (failures, next_at.timestamp(), key),
            )

    # --- časti strediska ---

    def add(self, resort_id: str, fetched_at: datetime, sections: dict[str, dict[str, Any]]) -> None:
        with self._db() as db:
            db.executemany(
                "INSERT INTO sections (resort_id, section, fetched_at, known, payload)"
                " VALUES (?, ?, ?, ?, ?)",
                [
                    (
                        resort_id,
                        name,
                        fetched_at.timestamp(),
                        int(s["known"]),
                        json.dumps(s, ensure_ascii=False),
                    )
                    for name, s in sections.items()
                ],
            )

    def latest(self, resort_id: str, section: str, *, known_only: bool = False) -> Row | None:
        with self._db() as db:
            row = db.execute(
                "SELECT fetched_at, payload FROM sections WHERE resort_id = ? AND section = ? AND known >= ?"
                " ORDER BY fetched_at DESC, id DESC LIMIT 1",
                (resort_id, section, int(known_only)),
            ).fetchone()
        return (row[0], json.loads(row[1])) if row else None

    def history(self, resort_id: str, since: datetime, limit: int) -> list[tuple[float, dict[str, dict]]]:
        """Najnovšie sťahovania, každé so všetkými časťami."""
        with self._db() as db:
            found = db.execute(
                "SELECT fetched_at, section, payload FROM sections WHERE resort_id = ? AND fetched_at IN ("
                " SELECT DISTINCT fetched_at FROM sections WHERE resort_id = ? AND fetched_at >= ?"
                " ORDER BY fetched_at DESC LIMIT ?) ORDER BY fetched_at DESC, id",
                (resort_id, resort_id, since.timestamp(), limit),
            ).fetchall()
        grouped: dict[float, dict[str, dict]] = {}
        for fetched_at, section, payload in found:
            grouped.setdefault(fetched_at, {})[section] = json.loads(payload)
        return list(grouped.items())

    # --- predpoveď ---

    def save_forecast(self, resort_id: str, fetched_at: datetime, payload: dict[str, Any]) -> None:
        with self._db() as db:
            db.execute(
                "INSERT INTO forecasts (resort_id, fetched_at, payload, error) VALUES (?, ?, ?, NULL)"
                " ON CONFLICT (resort_id) DO UPDATE SET fetched_at = excluded.fetched_at,"
                " payload = excluded.payload, error = NULL",
                (resort_id, fetched_at.timestamp(), json.dumps(payload, ensure_ascii=False)),
            )

    def fail_forecast(self, resort_id: str, reason: str) -> None:
        with self._db() as db:
            db.execute(
                "INSERT INTO forecasts (resort_id, fetched_at, payload, error) VALUES (?, 0, 'null', ?)"
                " ON CONFLICT (resort_id) DO UPDATE SET error = excluded.error",
                (resort_id, reason),
            )

    def forecast(self, resort_id: str) -> tuple[float, dict[str, Any] | None, str | None] | None:
        with self._db() as db:
            row = db.execute(
                "SELECT fetched_at, payload, error FROM forecasts WHERE resort_id = ?", (resort_id,)
            ).fetchone()
        return (row[0], json.loads(row[1]), row[2]) if row else None
