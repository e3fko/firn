# Firn

Osobná lyžiarska aplikácia pre slovenské strediská. Komunikácia, UI aj dokumentácia po slovensky.

## Stav
- [x] Fáza A: backend, MCP, testy
- [x] Fáza B: web (PWA)
- [x] Fáza C: Android
- [x] Android bez servera, mapy stredísk, záznam s mapou a grafom rýchlosti
- [x] Import GPX (overené na skutočných súboroch zo Samsung Health a Bergfexu), TCX, Samsung JSON/ZIP (iba umelé súbory)
- [x] Farba trasy podľa zjazdovky, letecká mapa, vynechanie presunov po ceste. Posledná verzia: 0.5.2 (22. 12. 2026)
- [x] AI agent v príkazovom riadku nad MCP serverom (Gemini, voliteľne Ollama), vyhodnotenie na 15 otázkach

Neoverené: živý záznam na svahu, hromadný export Samsung Health, zdieľanie súboru do Firnu z inej aplikácie,
satelit počas živého záznamu, vynechanie presunu mimo Jasnej.

Otvorené: trať Obzor (Jasná) chýba v OSM; návod na export z Bergfexu v `ui/Import.kt` je iba všeobecný;
prenos jázd medzi zariadeniami a záloha nie sú, ide to iba cez GPX.

## Architektúra
- `backend/firn/resorts/*.py`: jedno stredisko = jeden modul s objektom `RESORT` (URL, stanice, parsery častí).
- `clean.py` čistí cudzí text, `fetcher.py` sťahuje (allowlist, robots, limity), `store.py` je SQLite,
  `service.py` spája všetko a určuje zastaranosť, `scoring.py` boduje, `api.py` je FastAPI.
- `mcp/firn_mcp/server.py` používa priamo `firn.service.Service` a tú istú databázu, nie HTTP API.
- `agent/firn_agent/`: `llm.py` = Gemini a Ollama, `loop.py` = pokyny a slučka nástrojov, `compact.py` = skrátenie výstupov.
  Volá iba nástroje MCP označené ako čítacie. `agent/evals/` = otázky nad vymyslenými strediskami a uložené odpovede.
- `web/`: PWA bez build kroku (ES moduly), servíruje ju backend. `logic.js` = čisté funkcie, `app.js` = DOM,
  `sw.js` = offline. Texty zo stredísk iba cez textové uzly (`h()`), nikdy `innerHTML`.
- `android/app/src/main/java/sk/firn/app/`: `track/` = čistý výpočet a export, `record/` = služba GPS, `data/` = Room
  a čítanie webov, `ui/` = Compose. Umelá jazda je iba v `src/debug`.
- **Android nepotrebuje server.** `data/Sources.kt` je Kotlin verzia `backend/firn/resorts`; pri zmene parsera uprav obe.
  Testy oboch čítajú `backend/tests/fixtures`.
- `web/maps/*.geojson` (OSM) používa web aj Android (assets). Obnova: `python tools/fetch_maps.py [id]`.
- `firn/testing.py`: falošná sieť pre testy oboch balíkov.

## Príkazy (Windows, z koreňa repozitára)
- Spustenie: `powershell -ExecutionPolicy Bypass -File start.ps1` alebo `docker compose up --build`
- Testy: `cd backend; ..\.venv\Scripts\python -m pytest -q`, rovnako v `mcp` (dajú sa pustiť súbežne)
- Agent: `.venv\Scripts\firn-agent "otázka"` (`--local` = Ollama), kľúč `GEMINI_API_KEY` je v `.env` (nikdy ho nevypisuj)
- Vyhodnotenie agenta: `cd agent; ..\.venv\Scripts\python -m evals.run [--local] [--case ID]`; volá skutočný model, v CI nebeží
- Testy webu: `pip install playwright`, `FIRN_BROWSER` = cesta k Brave/Chrome, `pytest tests/test_web.py`
- Android: `cd android; .\gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`
- Lint: `.venv\Scripts\ruff check backend mcp agent` a `ruff format backend mcp agent`

## Postup pri zmene Androidu
1. Zvýš `versionCode` aj `versionName` v `android/app/build.gradle.kts`.
2. Testy, lint, debug APK. Pred inštaláciou over, že nebeží záznam (`dumpsys activity services sk.firn.app`, `isForeground=true`).
3. `adb install -r` (nikdy neodinštaluj, zmazali by sa jazdy), pozri to na zariadení.
4. Skontroluj, či v commite nie sú osobné údaje, commit, push, počkaj na GitHub Actions. Potom `gradlew --stop`.

## Pravidlá
- Nikdy nevymýšľaj hodnotu. Neznámy údaj = `known: false` + `reason`; starý údaj iba v `last_known`.
- Stav čítaj z textu (`alt`, nápis), nie z čísla ikony. Nerozpoznaný text = `unknown`.
- Najviac jedno sťahovanie strediska za 30 min (v noci 2 h). Stráži to tabuľka `schedule`; neobchádzaj ju.
- Rešpektuj robots.txt, neobchádzaj blokovanie. Bergfex nepoužívaj.
- User-Agent, commity ani súbory nesmú obsahovať osobné údaje. Commity majú GitHub noreply e-mail.
- Testy nesmú ísť na živé weby. Ukážky HTML sú ručne skrátené.
- API požiadavka nesmie spustiť sťahovanie (robí to úloha na pozadí); MCP nástroj smie, ak uplynul interval.

## Rozhodnutia
- Pri zmene súborov vo `web/` netreba meniť verziu cache (sieť má prednosť); pri novom súbore ho pridaj do `SHELL`.
- Jasná: tabuľky v hlavnej stránke sú prázdne, plní ich skript z `laravel.jasna.sk/api/jasna/...` (HTML).
  `www.jasna.sk/robots.txt` je 404, `laravel.jasna.sk/robots.txt` nič nezakazuje.
- Kubínska: čítame slovenské stránky, anglické mali 22. 12. 2026 starší čas aktualizácie.
- Veľká Rača: bobová dráha je v zozname lanoviek, ale do počtu nepatrí (hlavička 8, riadkov 9).
- Kálnica: stránka nemá čas aktualizácie, preto `stale: null` (vek neznámy), nie `false`.
- `stale`: `true` zastarané, `false` čerstvé, `null` nedá sa overiť.
- Android: `compileSdk` 37.2 vyžadujú knižnice, `targetSdk` je 36 (skúšobný tablet, Android 16).
- Android: bez polohy na pozadí; službu spúšťa tlačidlo. Po páde sa záznam neobnoví, jazda sa uzavrie ako prerušená.
- Android: ukladajú sa surové body, súhrny sa počítajú. Vzdialenosť až po posune 10 m, inak šum pridával 545 m za 30 min státia.
- Android: import (`track/Import.kt`, `data/Importer.kt`) má hranicu výpadku 120 s, vlastný záznam 30 s. Samsung pri státí
  body nezapisuje a 30 s by jazdy rozsekalo. Jazdu z importu spozná stĺpec `rides.imported` (databáza verzia 2).
- Android: farbu trasy určuje `track/Pistes.kt` (Viterbi nad `web/maps`). Neznáma trať je `OFF` (fialová), farbu nehádaj.
  Lanovka dole = 75 % cesty do 15 m od lana a stála rýchlosť; na skutočných dňoch mala 83 %, jazdy najviac 34 %.
- Android: presun po ceste (`Pistes.day`) = aspoň 300 m do 15 m od cesty a nad 25 m od tratí. Vynecháva sa iba pri zobrazení,
  surové body ostávajú. Cesty sú v `web/maps/*-roads.geojson`, web ich nesťahuje.
  `tools/fetch_maps.py` odmieta servery s údajmi staršími ako 3 dni, inak chýbala nová trať Rodinná.
- Android: na mape jazdy je farebná iba prejdená trasa, ostatné trate sú tenké sivé (`MapState.ride`). Rovnaké farby sa plietli.
- Android: letecká mapa je WMS ZBGIS, vrstva 1; dlaždice (WMTS) má úrad iba v S-JTSK.
- Zmena entity v Room = nová verzia a migrácia, uložené jazdy sa nesmú stratiť. Skutočné GPX používateľa nikdy necommituj.
- „Bergfex nepoužívaj“ platí pre zdroj údajov stredísk; import vlastných súborov z neho si používateľ vyžiadal.
- Android: MapLibre vo variante `android-sdk-opengl`, základný vyžaduje Vulkan. Mapa je svetlá aj v tmavom režime zámerne.
- Android: pri nulovej rýchlosti sa poloha ani výška nepočíta (ležiaci tablet inak „zjazdil“ 53 m po zapnutí GPS).
- Screenshoty z tabletu pred commitom vždy pozri: stavový riadok a vyskakovacie správy sú súkromné.
- Agent: pri zmene kontrol vo `evals/cases.py` prečítaj aj odpovede; prvá verzia uznala lokálnemu modelu aj nepravdy.
- MCP SDK 2.x: `MCPServer` (nie `FastMCP`), chyby pre model cez `ToolError`.
