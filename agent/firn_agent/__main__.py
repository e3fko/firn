"""Príkaz firn-agent: jedna otázka z riadka alebo rozhovor po otázkach."""

from __future__ import annotations

import argparse
import asyncio
import os
import sys

from mcp import Client, StdioServerParameters

from .llm import LLM, LLMError, create
from .loop import Call, ask


def show(call: Call) -> None:
    args = ", ".join(f"{k}={v}" for k, v in call.args.items())
    print(f"  → {call.tool}({args}){' CHYBA' if call.error else ''}", file=sys.stderr, flush=True)


async def run(question: str | None, llm: LLM) -> int:
    # MCP server dostane iba nastavenia FIRN_*, kľúč ku Gemini nie.
    env = {k: v for k, v in os.environ.items() if k.startswith("FIRN_")}
    server = StdioServerParameters(command=sys.executable, args=["-m", "firn_mcp.server"], env=env)
    async with Client(server) as client:
        while True:
            text = question or (await asyncio.to_thread(input, "\nOtázka (prázdna = koniec): ")).strip()
            if not text:
                return 0
            try:
                answer = await ask(text, llm, client, on_call=show)
            except LLMError as error:
                print(error, file=sys.stderr)
                return 1
            print(answer.text)
            if answer.unsupported_numbers:
                print(f"\nPozor, tieto čísla nie sú v údajoch: {', '.join(answer.unsupported_numbers)}")
            if question:
                return 0


def main() -> None:
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(prog="firn-agent", description="Opýtaj sa na slovenské strediská")
    parser.add_argument("question", nargs="*", help="otázka; bez nej sa spustí rozhovor")
    parser.add_argument("--local", action="store_true", help="model v Ollame na tomto počítači, nie Gemini")
    parser.add_argument("--model", help="iný model než predvolený")
    options = parser.parse_args()
    try:
        llm = create(options.local, options.model)
        raise SystemExit(asyncio.run(run(" ".join(options.question) or None, llm)))
    except LLMError as error:
        raise SystemExit(str(error)) from None
    except (KeyboardInterrupt, EOFError):
        raise SystemExit(0) from None


if __name__ == "__main__":
    main()
