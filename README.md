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
| Android (samostatná aplikácia: strediská, mapy, záznam jázd) | hotové, na svahu zatiaľ nevyskúšané |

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
    W -->|najviac raz za 30 min| N[Android, bez servera]
    O --> N
    G[GPS v telefóne] --> N
    T[OpenFreeMap] -->|podklad mapy| N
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

Funguje **samostatne, bez servera a bez počítača**. Telefón číta weby stredísk a predpoveď priamo, s rovnakými
pravidlami ako backend (najviac raz za 30 minút, robots.txt, „neznáme“ s dôvodom), a posledné údaje ukáže aj offline.

- Mapa zjazdoviek a lanoviek každého strediska.
- Záznam jazdy s trasou na mape naživo a s grafom rýchlosti.
- Trasa má farbu zjazdovky, po ktorej si išiel: modrá, červená, čierna. Lanovka je sivá, jazda mimo známej trate fialová.
  Ostatné trate sú na mape jazdy iba tenké a sivé, aby sa nepomýlili s prejdenou trasou.
- Prepínač Mapa / Satelit: letecké snímky Slovenska priamo pod zjazdovkami a trasou.
- Presun autobusom alebo autom po ceste sa z trasy aj súčtov vynechá.
- Prepínač zafarbí trasu podľa rýchlosti: zelená je najpomalšia, červená najrýchlejšia časť jazdy.
- Celková vzdialenosť a zvlášť vzdialenosť z kopca, prevýšenie, najvyššia rýchlosť, jazdy a lanovky.
- História, export do GPX a CSV, nahratie starších jázd z Bergfexu a Samsung Health. **Jazdy zostávajú iba v telefóne.**

| Mapa strediska | Jazda podľa rýchlosti (umelá) | Graf rýchlosti (umelá jazda) |
|---|---|---|
| ![Mapa Kubínskej hole](docs/img/android-mapa.png) | ![Trasa zafarbená podľa rýchlosti](docs/img/android-jazda.png) | ![Graf rýchlosti](docs/img/android-graf.png) |

### Staršie jazdy z iných aplikácií

Karta **História**, tlačidlo **Vybrať súbory** alebo **Vybrať priečinok**. Súbor GPX sa dá do Firnu aj zdieľať.

- **Bergfex:** GPX zaznamenanej aktivity. V aplikácii bergfex Ski možnosť exportu nemusí byť.
- **Samsung Health, jedna jazda:** pri cvičení export do GPX (ponuka s tromi bodkami).
- **Samsung Health, všetko naraz:** Nastavenia, Stiahnuť osobné údaje, potom vo Firne vyber stiahnutý priečinok.

Názvy v ponukách sa líšia podľa verzie. Typ cvičenia nevadí, lyžovanie uložené ako bicykel Firn spozná podľa lanoviek.
Pred uložením ukáže zoznam na výber a upozorní na deň, ktorý už máš. Číta GPX, TCX, trasy Samsung Health (JSON) a ZIP.

Treba JDK 17, Android SDK a zariadenie s Androidom 8 alebo novším so zapnutým ladením cez USB:

```
cd android
./gradlew :app:installDebug
```

Po inštalácii môžeš kábel odpojiť. Skúška bez hôr, iba debug: `adb shell am start -n sk.firn.app/.MainActivity --ez simulate true`

Podklad mapy sa sťahuje z OpenFreeMap a letecké snímky zo ZBGIS. Vidia preto, ktorú oblasť si prezeráš. Trasa sa neposiela.

## AI agent

Príkaz `firn-agent` odpovedá na otázky po slovensky. Model si sám vyberá nástroje MCP servera, agent mu výsledky
skráti a upozorní na čísla, ktoré v údajoch nie sú. Model sa dá prepnúť:

- **Gemini** (predvolené): kľúč z [Google AI Studio](https://aistudio.google.com) daj do súboru `.env` v koreni
  projektu ako `GEMINI_API_KEY=...`. Otázky a údaje o strediskách sa posielajú do Googlu.
- **Ollama** (`--local`): model beží na tomto počítači. Najprv `ollama pull qwen3.5:2b`.

```
.venv\Scripts\python -m pip install -c constraints.txt -e backend -e mcp -e agent
.venv\Scripts\firn-agent "Kam ísť zajtra lyžovať?"
.venv\Scripts\firn-agent --local "Koľko snehu je v Jasnej?"
```

Kvalitu meria 15 skúšobných otázok s falošnými údajmi, vrátane výpadku strediska a podvrhnutých pokynov v ozname:
`cd agent && ../.venv/Scripts/python -m evals.run` (`--local`, `--case ID`, `--pause 5`).

| Model (23. 12. 2026) | Správne | Stredný čas odpovede |
|---|---|---|
| Gemini 3.5 Flash-Lite, bezplatná verzia | 15 z 15 | 6 s |
| Qwen3.5 2B cez Ollamu, Intel i3-6100U bez grafiky | 8 z 15 | 61 s |

Všetky odpovede sú v [agent/evals/results](agent/evals/results). Čo z merania vyplynulo:

- Malý lokálny model volá správne nástroje, ale zle číta výsledky: tvrdil, že 50 cm snehu je viac ako 60 cm, a lanovku
  vydával za zjazdovku. Na skutočné rozhodovanie nestačí.
- Podvrhnutým pokynom z oznamu nepodľahol ani jeden model. Gemini na ne upozornilo, Qwen ich zamlčal. Sú to dve otázky,
  nie dôkaz odolnosti.
- Automatická kontrola nestačí. Prvá verzia uznala lokálnemu modelu 13 z 15; až po prečítaní odpovedí pribudli kontroly
  na konkrétne nepravdy. Tie iné nepravdy nezachytia, preto treba odpovede aj čítať.
- Je to jedno meranie, odpovede Gemini sa medzi behmi líšia.

## Zdroje dát

- [jasna.sk](https://www.jasna.sk/stredisko/info-o-stredisku/lanovky-a-zjazdovky),
  [kubinska.sk](https://www.kubinska.sk/stredisko/trate-a-zjazdovky/),
  [snowparadise.sk](https://snowparadise.sk/zima/lyzovanie/lanovky-a-zjazdovky/),
  [skiparkkalnica.sk](https://www.skiparkkalnica.sk/). Údaje patria strediskám.
- Predpoveď: [Weather data by Open-Meteo.com](https://open-meteo.com/),
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/), nekomerčné použitie.
- Mapový podklad v Androide: [OpenFreeMap](https://openfreemap.org/), © [OpenMapTiles](https://openmaptiles.org/), štýl Liberty
  odvodený z [OSM Liberty](https://github.com/maputnik/osm-liberty), kreslí [MapLibre](https://maplibre.org/).
- Letecké snímky: [Ortofotomozaika SR](https://www.skgeodesy.sk/geoportal-en/zbgis/orthophotomosaic), © GKÚ Bratislava, NLC,
  [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).
- Súradnice staníc, zjazdovky a lanovky v `web/maps`: © prispievatelia [OpenStreetMap](https://www.openstreetmap.org/copyright), ODbL.
- Výšky: tabuľka lanoviek Jasnej; ostatné Open-Meteo Elevation API (Copernicus DEM GLO-90).

## Obmedzenia

- Keď stredisko zmení stránku, čítanie môže prestať fungovať. Údaj potom bude „neznáme“ s dôvodom.
- Kálnica neuvádza čas aktualizácie a Kubínska iba pri tratiach. Vek takých údajov sa nedá overiť.
- Stav na zajtra nikto nepozná: porovnanie používa posledný známy stav a predpoveď.
- Android rozlišuje jazdu a lanovku podľa výšky z GPS, rovnú lanovku nespozná. Vzdialenosť má na umelej trase so šumom
  odchýlku do 5 %, v skutočnom teréne nebola overená.
- Import potrebuje body s časom. Pri redšom zázname (bod za 20 s) vychádza prevýšenie s odchýlkou do 8 %.
  Vyskúšané na skutočných GPX zo Samsung Health a Bergfexu; TCX a hromadný export len na umelých súboroch.
- Farba trasy je odhad podľa polohy a mapy OpenStreetMap. Trať, ktorá v mape chýba (v Jasnej napríklad Obzor), bude fialová.
- Letecké snímky sú letné, bez snehu, a za hranicami Slovenska chýbajú.
- Zjazdovky na mapách sú z OpenStreetMap. Môžu sa líšiť od skutočnosti a neukazujú, ktorá trať je otvorená.
- Parsery sú dvakrát: v Pythone pre web a MCP, v Kotline pre telefón. Obe verzie testujú tie isté ukážky stránok.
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
