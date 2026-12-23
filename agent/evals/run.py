"""Spustí skúšobné otázky na skutočnom modeli: python -m evals.run [--local] [--case ID ...]"""

from __future__ import annotations

import argparse
import asyncio
import json
import sys
import tempfile
import time
from pathlib import Path

from firn.testing import NOW
from mcp import Client

from firn_agent.llm import LLMError, create
from firn_agent.loop import ask

from .cases import CASES, check, server


async def run(options: argparse.Namespace) -> int:
    llm = create(options.local, options.model)
    cases = [c for c in CASES if not options.case or c.id in options.case]
    results = []
    # Zaradom: lokálny model by sa súbežne iba brzdil a Gemini má limit na minútu.
    for case in cases:
        with tempfile.TemporaryDirectory(ignore_cleanup_errors=True) as folder:
            start = time.perf_counter()
            async with Client(server(case.world, Path(folder))) as client:
                try:
                    answer = await ask(case.question, llm, client, now=NOW)
                except LLMError as error:
                    # Zachytené tu, aby sa hotové výsledky uložili a nevyšlo z toho ExceptionGroup.
                    answer, failure = None, error
            seconds = round(time.perf_counter() - start, 1)
        if answer is None:
            print(f"KONIEC pri {case.id}: {failure}", flush=True)
            break
        problems = check(case, answer)
        print(
            f"{'OK   ' if not problems else 'CHYBA'} {case.id} ({seconds} s) {'; '.join(problems)}",
            flush=True,
        )
        results.append(
            {
                "id": case.id,
                "question": case.question,
                "ok": not problems,
                "problems": problems,
                "seconds": seconds,
                "calls": [{"tool": c.tool, "args": c.args, "error": c.error} for c in answer.calls],
                "answer": answer.text,
            }
        )
        if options.pause and case is not cases[-1]:
            await asyncio.sleep(options.pause)
    passed = sum(r["ok"] for r in results)
    print(f"\n{llm.model}: {passed} z {len(results)}, nespustené: {len(cases) - len(results)}")
    if options.out:
        data = {
            "model": llm.model,
            "passed": passed,
            "total": len(results),
            "not_run": len(cases) - len(results),
            "results": results,
        }
        options.out.write_text(json.dumps(data, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    return 0 if passed == len(cases) else 1


def main() -> None:
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--local", action="store_true", help="Ollama namiesto Gemini")
    parser.add_argument("--model")
    parser.add_argument("--case", action="append", choices=[c.id for c in CASES], help="iba táto otázka")
    parser.add_argument("--pause", type=float, default=0, help="sekundy medzi otázkami kvôli limitu")
    parser.add_argument("--out", type=Path, help="kam uložiť odpovede ako JSON")
    try:
        raise SystemExit(asyncio.run(run(parser.parse_args())))
    except LLMError as error:
        raise SystemExit(str(error)) from None


if __name__ == "__main__":
    main()
