"""Modely za spoločným rozhraním: Gemini (cloud, predvolené) a Ollama (tento počítač).

Slučka agenta pozná iba `Reply` a jednoduché správy; formát konkrétneho API ostáva tu.
"""

from __future__ import annotations

import asyncio
import json
import os
from collections.abc import Awaitable, Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol

import httpx

GEMINI_MODEL = "gemini-3.5-flash-lite"
GEMINI_URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
OLLAMA_MODEL = "qwen3.5:2b"
OLLAMA_URL = "http://127.0.0.1:11434"
ENV_FILE = Path(__file__).resolve().parents[2] / ".env"
RETRY_WAITS = (15, 50)  # sekundy po HTTP 429 a 503

Message = dict[str, Any]


class LLMError(RuntimeError):
    """Chyba modelu s textom, ktorý sa dá ukázať používateľovi."""


@dataclass
class ToolCall:
    name: str
    args: dict[str, Any]
    id: str | None = None


@dataclass
class Reply:
    text: str = ""
    tool_calls: list[ToolCall] = field(default_factory=list)
    raw: Any = None  # pôvodná odpoveď; Gemini ju chce v ďalšom kole späť bez zmeny


class LLM(Protocol):
    async def chat(self, messages: list[Message], tools: list[dict[str, Any]]) -> Reply: ...


def _arguments(raw: Any) -> dict[str, Any]:
    if isinstance(raw, str):
        try:
            raw = json.loads(raw)
        except ValueError:
            return {}
    return raw if isinstance(raw, dict) else {}


class Gemini:
    """Interactions API bez ukladania na strane Googlu (store=false), históriu posielame celú."""

    def __init__(
        self,
        key: str | None = None,
        model: str | None = None,
        transport: httpx.AsyncBaseTransport | None = None,
        sleep: Callable[[float], Awaitable[None]] = asyncio.sleep,
    ):
        self._key = key or os.environ.get("GEMINI_API_KEY", "")
        self.model = model or os.environ.get("FIRN_GEMINI_MODEL", GEMINI_MODEL)
        self._transport, self._sleep = transport, sleep
        if not self._key:
            raise LLMError("Chýba kľúč. Do súboru .env napíš GEMINI_API_KEY=... alebo použi --local")

    @staticmethod
    def _steps(messages: list[Message]) -> list[dict[str, Any]]:
        steps: list[dict[str, Any]] = []
        for m in messages:
            if m["role"] == "user":
                steps.append({"type": "user_input", "content": [{"type": "text", "text": m["content"]}]})
            elif m["role"] == "assistant":
                steps.extend(m["reply"].raw)
            elif m["role"] == "tool":
                steps.append(
                    {
                        "type": "function_result",
                        "name": m["name"],
                        "call_id": m["id"],
                        "result": [{"type": "text", "text": m["content"]}],
                    }
                )
        return steps

    async def chat(self, messages: list[Message], tools: list[dict[str, Any]]) -> Reply:
        body: dict[str, Any] = {
            "model": self.model,
            "store": False,
            "system_instruction": "\n".join(m["content"] for m in messages if m["role"] == "system"),
            "input": self._steps(messages),
        }
        if tools:
            body["tools"] = [{"type": "function", **t} for t in tools]
        data = await self._post(body)
        steps = data.get("steps") or []
        calls = [
            ToolCall(str(s.get("name", "")), _arguments(s.get("arguments")), s.get("id"))
            for s in steps
            if s.get("type") == "function_call"
        ]
        texts = [
            c.get("text", "")
            for s in steps
            if s.get("type") == "model_output"
            for c in s.get("content") or []
            if c.get("type") == "text"
        ]
        return Reply("".join(texts).strip(), calls, steps)

    async def _post(self, body: dict[str, Any]) -> dict[str, Any]:
        async with httpx.AsyncClient(timeout=120, transport=self._transport) as client:
            for wait in (*RETRY_WAITS, None):
                try:
                    # Kľúč je v hlavičke, nie v URL, aby sa nedostal do záznamov.
                    r = await client.post(GEMINI_URL, json=body, headers={"x-goog-api-key": self._key})
                except httpx.HTTPError as error:
                    raise LLMError(f"Spojenie s Gemini zlyhalo: {type(error).__name__}") from None
                if r.status_code not in (429, 503) or wait is None:
                    break
                await self._sleep(wait)
        if r.status_code == 200:
            return r.json()
        try:
            detail = str(r.json()["error"]["message"])[:300]
        except (ValueError, KeyError, TypeError):
            detail = "bez podrobností"
        detail = detail.replace(self._key, "***")
        if r.status_code == 429:
            raise LLMError(f"Limit Gemini je vyčerpaný. Skús to neskôr alebo použi --local. ({detail})")
        raise LLMError(f"Gemini vrátilo HTTP {r.status_code}: {detail}")


class Ollama:
    def __init__(
        self,
        model: str | None = None,
        url: str | None = None,
        transport: httpx.AsyncBaseTransport | None = None,
    ):
        self.model = model or os.environ.get("FIRN_OLLAMA_MODEL", OLLAMA_MODEL)
        self.url = (url or os.environ.get("FIRN_OLLAMA_URL", OLLAMA_URL)).rstrip("/")
        self._transport = transport

    @staticmethod
    def _messages(messages: list[Message]) -> list[dict[str, Any]]:
        out = []
        for m in messages:
            if m["role"] == "assistant":
                calls = [{"function": {"name": c.name, "arguments": c.args}} for c in m["reply"].tool_calls]
                out.append({"role": "assistant", "content": m["reply"].text, "tool_calls": calls})
            elif m["role"] == "tool":
                out.append({"role": "tool", "tool_name": m["name"], "content": m["content"]})
            else:
                out.append({"role": m["role"], "content": m["content"]})
        return out

    async def chat(self, messages: list[Message], tools: list[dict[str, Any]]) -> Reply:
        body = {
            "model": self.model,
            "messages": self._messages(messages),
            "tools": [{"type": "function", "function": t} for t in tools],
            "stream": False,
            "think": False,
            "keep_alive": "15m",
            # Teplota 0 a pevný seed: rovnaká otázka má dať čo najpodobnejšiu odpoveď.
            "options": {"temperature": 0, "seed": 1, "num_ctx": 8192, "num_predict": 600},
        }
        try:
            # Bez proxy z prostredia; na slabom procesore môže odpoveď trvať minúty.
            async with httpx.AsyncClient(timeout=900, trust_env=False, transport=self._transport) as client:
                response = await client.post(f"{self.url}/api/chat", json=body)
        except httpx.ConnectError:
            raise LLMError("Ollama nebeží. Spusti aplikáciu Ollama alebo príkaz: ollama serve") from None
        except httpx.HTTPError as error:
            raise LLMError(f"Spojenie s Ollamou zlyhalo: {type(error).__name__}") from None
        if response.status_code == 404:
            raise LLMError(f"Model {self.model} nie je stiahnutý. Spusti: ollama pull {self.model}")
        if response.status_code != 200:
            raise LLMError(f"Ollama vrátila HTTP {response.status_code}: {response.text[:200]}")
        message = response.json()["message"]
        functions = [c.get("function") or {} for c in message.get("tool_calls") or []]
        calls = [ToolCall(str(f.get("name", "")), _arguments(f.get("arguments"))) for f in functions]
        return Reply((message.get("content") or "").strip(), calls, message)


def load_env(path: Path = ENV_FILE) -> None:
    """Načíta .env z koreňa projektu. Premenná, ktorá už je nastavená, má prednosť."""
    if not path.is_file():
        return
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        name, separator, value = line.strip().partition("=")
        if separator and not name.startswith("#"):
            os.environ.setdefault(name.strip(), value.strip().strip("\"'"))


def create(local: bool, model: str | None = None) -> Gemini | Ollama:
    load_env()
    return Ollama(model) if local else Gemini(model=model)
