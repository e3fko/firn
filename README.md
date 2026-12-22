# Firn

[![Backend, MCP a web](https://github.com/e3fko/firn/actions/workflows/python.yml/badge.svg)](https://github.com/e3fko/firn/actions/workflows/python.yml)
[![Android](https://github.com/e3fko/firn/actions/workflows/android.yml/badge.svg)](https://github.com/e3fko/firn/actions/workflows/android.yml)

Osobná aplikácia, ktorá na jednom mieste ukazuje stav slovenských lyžiarskych stredísk: lanovky, zjazdovky,
sneh a predpoveď. Cez MCP server sa na to isté vie opýtať aj AI asistent: **„Kam ísť zajtra lyžovať?“**

Strediská: Jasná, Kubínska hoľa, Veľká Rača, Skipark Kálnica.

> Projekt nie je spojený so žiadnym zo stredísk. Pred cestou si stav vždy over na webe strediska.
> Vznikol s pomocou [Claude Code](https://claude.com/claude-code).

## Čo je hotové

| Časť | Stav |
|---|---|
| Backend (FastAPI, SQLite) | hotové |
| MCP server | hotové |
| Web (PWA) | hotové |
| Android (strediská, záznam jázd) | hotové, na svahu zatiaľ nevyskúšané |

Hlavná zásada: **radšej „neznáme“ než nesprávne.** Každá časť údajov má zdroj, čas zo stránky, čas stiahnutia
a príznak zastarania. Keď čítanie zlyhá, uloží sa dôvod; starý údaj sa vráti iba oddelene ako `last_known`.

## Ako to vyzerá

![Prehľad stredísk na počítači](docs/img/web-prehlad.png)

| Mobil | Tmavý režim |
|---|---|
| ![Prehľad na mobile](docs/img/web-mobil.png) | ![Detail Veľkej Rače v tmavom režime](docs/img/web-detail-tmavy.png) |

## Ako to funguje

```mermaid
flowchart LR
    W[Weby stredísk] -->|najviac raz za 30 min| F[Sťahovanie<br/>robots.txt, limity]
    O[Open-Meteo] --> F
    F --> P[Parser strediska] --> D[(SQLite)]
    D --> S[Service<br/>zastaranosť]
    S --> A[HTTP API]
    S --> M[MCP server]
    A --> B[Web, PWA]
    A --> N[Android]
    G[GPS v telefóne] --> N
    M --> C[Claude Code]
```

Podrobnejšie: [docs/AKO-TO-FUNGUJE.md](docs/AKO-TO-FUNGUJE.md), bezpečnosť: [docs/BEZPECNOST.md](docs/BEZPECNOST.md).

## Spustenie

S Dockerom:

```
docker compose up --build
```

Bez Dockera (Python 3.12+), Windows a Linux/macOS:

```
powershell -ExecutionPolicy Bypass -File start.ps1
./start.sh
```

Web beží na <http://127.0.0.1:8000>, dokumentácia API na <http://127.0.0.1:8000/docs>. Počúva iba na tomto počítači.

| Endpoint | Čo vracia |
|---|---|
| `/health` | či server beží |
| `/api/resorts` | strediská so súhrnom |
| `/api/resorts/{id}` | detail s lanovkami, traťami a snehom |
| `/api/resorts/{id}/history?days=7` | uložené merania |
| `/api/resorts/{id}/forecast` | predpoveď pre dolnú a hornú stanicu |

Nastavenia cez premenné prostredia: `FIRN_DB`, `FIRN_HOST`, `FIRN_PORT`, `FIRN_AUTO_REFRESH=0` (bez sťahovania).

### Inštalácia webu ako aplikácie

V Chrome, Edge alebo Brave otvor <http://127.0.0.1:8000> a v paneli s adresou zvoľ „Inštalovať“. Bez spojenia so
serverom sa ukážu posledné uložené údaje s upozornením. Na inom zariadení než tomto počítači vyžaduje prehliadač
pre inštaláciu a offline režim HTTPS, ktoré projekt nerieši.

## Pripojenie MCP do Claude Code

Najprv raz spusti `start.ps1` alebo `start.sh` (nainštaluje závislosti). Potom v priečinku repozitára:

```powershell
# Windows (PowerShell)
claude mcp add firn -- "$PWD\.venv\Scripts\firn-mcp.exe"
```

```sh
# Linux, macOS
claude mcp add firn -- "$PWD/.venv/bin/firn-mcp"
```

`claude mcp get firn` má ukázať `Connected`. HTTP API pritom bežať nemusí. Nástroje sú iba na čítanie:
`list_resorts`, `get_resort_status`, `get_forecast`, `compare_resorts`.

Skutočná odpoveď z 22. 12. 2026 (skrátená):

> **Zajtra (streda 23. 12.) choď do Jasnej**, má 97 zo 100 bodov. Otvorené, 24 z 40 tratí, spolu asi 34 km. Sneh na
> otvorených tratiach stredne 60 cm. Údaje sú z dnes 18:30. **Neodporúčam** Veľkú Raču: podľa oznamu je zatvorená
> 21. – 23. 12. Prevádzka na zajtra nie je potvrdená ani v Jasnej, ide o posledný známy stav.

## Android

Ukazuje strediská (aj offline) a zaznamenáva jazdy: trasu, čas, vzdialenosť, zjazdené prevýšenie, najvyššiu rýchlosť,
jazdy a lanovky. Uloží ich do GPX alebo CSV. **Jazdy zostávajú iba v telefóne**, aplikácia ich nikam neposiela.

| Strediská | Uložená jazda (umelá) |
|---|---|
| ![Strediská v Androide](docs/img/android-strediska.png) | ![Detail jazdy](docs/img/android-jazda.png) |

Treba JDK 17, Android SDK a zariadenie s Androidom 8 alebo novším so zapnutým ladením cez USB:

```
cd android
./gradlew :app:installDebug
adb reverse tcp:8000 tcp:8000
```

`adb reverse` sprístupní server z počítača na adrese `http://127.0.0.1:8000`, ktorá je v aplikácii predvolená. Inú
adresu nastavíš v Nastaveniach. HTTP bez šifrovania povoľuje iba debug verzia, vydaná verzia vyžaduje HTTPS.

Skúška bez hôr, iba debug: `adb shell am start -n sk.firn.app/.MainActivity --ez simulate true`

## Zdroje dát

- [jasna.sk](https://www.jasna.sk/stredisko/info-o-stredisku/lanovky-a-zjazdovky),
  [kubinska.sk](https://www.kubinska.sk/stredisko/trate-a-zjazdovky/),
  [snowparadise.sk](https://snowparadise.sk/zima/lyzovanie/lanovky-a-zjazdovky/),
  [skiparkkalnica.sk](https://www.skiparkkalnica.sk/). Údaje patria strediskám.
- Predpoveď: [Weather data by Open-Meteo.com](https://open-meteo.com/),
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), nekomerčné použitie.
- Súradnice staníc: © prispievatelia [OpenStreetMap](https://www.openstreetmap.org/copyright), ODbL.
- Výšky: tabuľka lanoviek Jasnej; ostatné Open-Meteo Elevation API (Copernicus DEM GLO-90).

## Obmedzenia

- Keď stredisko zmení stránku, čítanie môže prestať fungovať. Údaj potom bude „neznáme“ s dôvodom.
- Kálnica neuvádza čas aktualizácie a Kubínska iba pri tratiach. Vek takých údajov sa nedá overiť.
- Stav na zajtra nikto nepozná: porovnanie používa posledný známy stav a predpoveď.
- Android rozlišuje jazdu a lanovku podľa výšky z GPS, rovnú lanovku nespozná. Vzdialenosť má na umelej trase so šumom
  odchýlku do 5 %, v skutočnom teréne nebola overená.
- Bodovanie je osobný odhad, nie objektívne hodnotenie.
- Oznamy stredísk sa zobrazujú doslovne, ich obsah sa automaticky nevyhodnocuje.

## Testy

```
cd backend && ../.venv/Scripts/python -m pytest -q
cd mcp && ../.venv/Scripts/python -m pytest -q
cd android && ./gradlew :app:testDebugUnitTest
```

Testy webu potrebujú `pip install playwright` a prehliadač (`playwright install chromium` alebo cesta v `FIRN_BROWSER`),
inak sa preskočia.

Bežia na skrátených ukážkach HTML s falošnou sieťou, nikdy na živých weboch.

## Licencia

Kód: [MIT](LICENSE). Licencia sa nevzťahuje na údaje stredísk, Open-Meteo a OpenStreetMap.
