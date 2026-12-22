"""HTTP API. Požiadavka klienta nikdy nespustí sťahovanie; o to sa stará úloha na pozadí."""

from __future__ import annotations

import asyncio
import logging
import mimetypes
import os
from collections.abc import AsyncIterator
from contextlib import asynccontextmanager
from typing import Annotated, Any

from fastapi import Depends, FastAPI, Path, Query, Request
from fastapi.responses import JSONResponse
from fastapi.staticfiles import StaticFiles

from . import __doc__ as about
from .config import web_dir
from .service import Service, UnknownResort

log = logging.getLogger("firn")
CHECK_EVERY = 60  # sekúnd; skutočný interval stráži databáza

CSP = "default-src 'self'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'"
# Windows berie typy z registrov, kde býva .js zapísané zle.
mimetypes.add_type("text/javascript", ".js")
mimetypes.add_type("application/manifest+json", ".webmanifest")

ResortId = Annotated[str, Path(pattern=r"^[a-z0-9-]{1,40}$", description="ID strediska, napr. jasna")]


async def refresh_loop(service: Service) -> None:
    while True:
        try:
            await service.refresh_all()
        except Exception:
            log.exception("Obnova dát zlyhala, skúsim znova")
        await asyncio.sleep(CHECK_EVERY)


def service_of(request: Request) -> Service:
    return request.app.state.service


Svc = Annotated[Service, Depends(service_of)]


def create_app(service: Service | None = None, *, auto_refresh: bool | None = None) -> FastAPI:
    if auto_refresh is None:
        auto_refresh = os.environ.get("FIRN_AUTO_REFRESH", "1") != "0"

    @asynccontextmanager
    async def lifespan(app: FastAPI) -> AsyncIterator[None]:
        app.state.service = service or Service()
        task = asyncio.create_task(refresh_loop(app.state.service)) if auto_refresh else None
        yield
        if task:
            task.cancel()
            await asyncio.gather(task, return_exceptions=True)

    app = FastAPI(title="Firn API", version="0.1.0", description=about, lifespan=lifespan)

    @app.exception_handler(UnknownResort)
    async def unknown(_: Request, __: UnknownResort):
        return JSONResponse({"detail": "Stredisko neexistuje"}, status_code=404)

    @app.middleware("http")
    async def headers(request: Request, call_next):
        response = await call_next(request)
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers.setdefault("Cache-Control", "no-cache")
        if request.url.path not in ("/docs", "/redoc"):  # tie si načítavajú knižnicu z CDN
            response.headers["Content-Security-Policy"] = CSP
        return response

    @app.get("/health")
    def health() -> dict[str, str]:
        return {"status": "ok"}

    @app.get("/api/resorts")
    def resorts(svc: Svc) -> dict[str, Any]:
        return {"resorts": svc.overview()}

    @app.get("/api/resorts/{resort_id}")
    def resort(resort_id: ResortId, svc: Svc) -> dict[str, Any]:
        return svc.status(resort_id)

    @app.get("/api/resorts/{resort_id}/history")
    def history(
        resort_id: ResortId,
        svc: Svc,
        days: Annotated[int, Query(ge=1, le=90)] = 7,
        limit: Annotated[int, Query(ge=1, le=1000)] = 200,
    ) -> dict[str, Any]:
        return {"resort_id": resort_id, "days": days, "items": svc.history(resort_id, days, limit)}

    @app.get("/api/resorts/{resort_id}/forecast")
    def forecast(resort_id: ResortId, svc: Svc) -> dict[str, Any]:
        return svc.forecast(resort_id)

    if web_dir().is_dir():
        app.mount("/", StaticFiles(directory=web_dir(), html=True), name="web")
    return app
