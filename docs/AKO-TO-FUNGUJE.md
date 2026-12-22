# Ako to funguje

## Fáza A: backend a MCP

### Cesta jedného údaja

1. **Úloha na pozadí** (`api.py`) sa každú minútu opýta, či treba niečo stiahnuť.
2. **`Store.claim`** v databáze rozhodne, či už prešlo 30 minút. Ak áno, sťahovanie si vyhradí.
3. **`Fetcher`** overí adresu a robots.txt a stiahne stránku.
4. **Modul strediska** (`resorts/jasna.py` a ďalšie) z HTML prečíta päť častí: stav, lanovky, trate, sneh, počasie.
5. **`Store`** uloží každú časť zvlášť, aj keď je neznáma. Tak vzniká história.
6. **`Service`** pri čítaní pridá čas stiahnutia a rozhodne, či je údaj zastaraný.
7. **API** alebo **MCP** výsledok vráti.

### Prečo je to takto a aké boli alternatívy

**Jedno stredisko = jeden modul.** Každý web vyzerá inak, ale výsledok má rovnaký tvar. Nové stredisko je jeden
súbor a jeden riadok v zozname. Alternatíva bola všeobecný parser s nastaveniami, ten by však pri štyroch úplne
odlišných weboch bol zložitejší než štyri malé moduly.

**Časti sa čítajú samostatne.** Keď sa pokazí tabuľka tratí, lanovky ostanú použiteľné. Alternatíva „všetko alebo
nič“ by zbytočne zahodila dobré údaje.

**Tri hodnoty zastarania.** `true`, `false` a `null`. Kálnica čas aktualizácie neuvádza, takže tvrdiť „čerstvé“ by
bola lož. Pravidlá: stav, lanovky a trate do 24 hodín, sneh do 36, počasie do 3 a stiahnuté najviac pred 3 hodinami.

**Limit sťahovania je v databáze, nie v pamäti.** API a MCP sú dva procesy. Jeden príkaz `UPDATE ... WHERE next_at <= ?`
zmení riadok iba prvému z nich, druhý vidí, že netreba nič robiť. Alternatíva, zámok v pamäti, by medzi procesmi
nefungovala, a Redis by bol pre osobnú aplikáciu zbytočný.

**MCP používa priamo Python službu, nie HTTP API.** Funguje aj bez bežiaceho backendu a logika je na jednom mieste.
Nevýhoda: musí bežať na rovnakom počítači ako databáza.

**SQLite.** Jeden používateľ, málo zápisov, nič netreba inštalovať. PostgreSQL by mal zmysel pri viacerých serveroch.

**BeautifulSoup.** Čitateľný a toleruje pokazené HTML. Rýchlejší `selectolax` tu nič neprinesie, stránok je šesť.
Prehliadač (Playwright) netreba: Jasná síce tabuľky dopĺňa skriptom, ale z verejnej adresy, ktorú vieme čítať priamo.

**Bodovanie bez AI.** Obyčajné sčítanie s dôvodmi (prevádzka 40, sneh 25, počasie 20, čerstvosť 15). Dá sa
skontrolovať a otestovať. AI z neho iba skladá odpoveď.

### Čo prekvapilo

- Jasná má v hlavnej stránke tabuľky prázdne. Plní ich skript z `laravel.jasna.sk`.
- Ikona „mimo prevádzky“ má pri lanovkách číslo 3 a pri zjazdovkách 2. Preto čítame popis `alt`, nie číslo.
- Slovenská stránka Kubínskej bola aktuálnejšia než anglická.
- Veľká Rača počíta 8 zariadení, ale riadkov je 9. Deviaty je bobová dráha.

### 5 otázok na pohovor

**1. Čo sa stane, keď stredisko zmení svoj web?**
Parser nenájde očakávaný prvok a časť uloží ako neznámu s dôvodom. Používateľ vidí „neznáme“ a posledný známy údaj
zvlášť, označený ako zastaraný. Prázdna tabuľka je tiež chyba, nie „nula lanoviek“.

**2. Ako zabrániš tomu, aby dva procesy stiahli tú istú stránku naraz?**
Atomickým `UPDATE` s podmienkou na čas. SQLite zápisy radí za sebou, takže riadok zmení iba prvý proces a druhý
dostane `rowcount` 0. Je na to test s dvoma službami nad jednou databázou.

**3. Čo je prompt injection a ako sa brániš?**
Útočník vloží pokyny do dát, ktoré AI číta, napríklad do oznamu strediska. Text čistím, skracujem a označujem ako
nedôveryhodný. Hlavná ochrana je však to, že nástroje sú iba na čítanie, takže aj oklamaný model cez ne nič nepokazí.

**4. Čo je SSRF a prečo sa ťa týka, keď URL nezadáva používateľ?**
Je to prinútenie servera, aby volal adresu podľa útočníka, napríklad vnútornú sieť. Cudzí web by ma tam mohol poslať
presmerovaním. Preto presmerovania spracúvam ručne a každú adresu overujem voči zoznamu povolených.

**5. Prečo testuješ na uložených ukážkach a čo tým nezistíš?**
Testy sú rýchle, opakovateľné a nezaťažujú cudzie weby. Nezistia však, že sa živá stránka zmenila. To ukáže až
prevádzka: v histórii pribudnú chyby s dôvodom.

## Fáza B: web

### Hlavné časti

- **`app.js`** podľa adresy (`#/jasna`) stiahne údaje z API a poskladá stránku.
- **`logic.js`** sú čisté funkcie: vek údajov, formátovanie, popis počasia. Nesiahajú na stránku, ľahko sa testujú.
- **`sw.js`** (service worker) stojí medzi stránkou a sieťou. Vždy skúsi server; keď neodpovie, vráti uloženú odpoveď
  a označí ju hlavičkou, podľa ktorej stránka ukáže upozornenie.
- **`theme.js`** nastaví tmavý režim ešte pred vykreslením, aby stránka neblikla.

### Prečo je to takto a aké boli alternatívy

**Bez frameworku.** Dve obrazovky a žiadny zložitý stav. React by pridal Node, build a stovky závislostí. Pri väčšej
aplikácii by sa oplatil.

**Web servíruje backend.** Jedna adresa, žiadne CORS, jeden príkaz na spustenie.

**Najprv sieť, potom cache.** Pri snehu je čerstvosť dôležitejšia než rýchlosť. Opačné poradie by ukazovalo staré údaje,
aj keď je server dostupný.

**Zastaranosť sa počíta znova v prehliadači.** Odpoveď uložená ako „čerstvá“ môže byť o päť hodín stará. Je na to test.

**Texty iba cez textové uzly.** Oznam strediska je cudzí text. Cez `innerHTML` by mohol spustiť skript.

### 5 otázok na pohovor

**1. Čo je PWA a čo k nej treba?**
Web, ktorý sa dá nainštalovať a funguje aj offline. Treba manifest s ikonami, service worker a bezpečné pripojenie:
HTTPS alebo `localhost`.

**2. Aké stratégie cache poznáš a prečo táto?**
Najprv cache (rýchle, vhodné pre nemenné súbory), najprv sieť (čerstvé) a kombinácia, ktorá ukáže cache a na pozadí ju
obnoví. Pri stave lanoviek nesmiem ukázať starý údaj, keď viem získať nový, preto najprv sieť.

**3. Ako sa brániš XSS?**
Dve vrstvy. Text vkladám ako text, nie ako HTML. Keby som to niekde pokazil, Content-Security-Policy vložený skript
nespustí.

**4. Čo sa stane, keď používateľ rýchlo prekliká dve strediská?**
Každé vykreslenie dostane poradové číslo. Pomalšia staršia odpoveď zistí, že už nie je posledná, a zahodí sa.

**5. Ako testuješ web?**
Playwright otvorí skutočný prehliadač pri štyroch šírkach, sleduje chyby v konzole a vodorovné pretečenie, vypne
server a overí offline režim. Netestujem Safari ani čítačku obrazovky.

## Fáza C: Android

### Hlavné časti

- **`track/Track.kt`** je srdce záznamu: čistý Kotlin bez Androidu. Dostáva body GPS a počíta vzdialenosť, prevýšenie,
  rýchlosť a úseky.
- **`record/RecordingService.kt`** je služba na popredí s notifikáciou a tlačidlom Stop. Prijíma polohu a hneď ju zapisuje.
- **`data/Db.kt`** je databáza Room: jazdy, body a posledné údaje stredísk pre offline režim.
- **`data/Sources.kt`** číta weby štyroch stredísk, **`data/Fetcher.kt`** sťahuje (povolené adresy, robots.txt, limity)
  a **`data/Repository.kt`** stráži, kedy sa smie sťahovať, a ukladá výsledok.
- **`track/Line.kt`** robí z bodov farebnú čiaru a graf, **`ui/Map.kt`** ju kreslí na mapu.
- **`ui/`** sú obrazovky v Jetpack Compose.

### Ako sa z bodov stane jazda

1. **Zahodenie zlých bodov:** presnosť horšia než 25 m alebo skok, ktorý by znamenal viac než 162 km/h.
2. **Vzdialenosť:** pripočíta sa až po posune aspoň o 10 m (pri horšej presnosti viac). Inak by šum pridával metre aj počas státia.
3. **Výška:** GPS výška skáče o metre, preto sa vyhladí filtrom, ktorý odhaduje aj rýchlosť klesania. Obyčajný priemer
   za zjazdom meškal a na 180 metroch stratil 43. Smer sa zmení až po 15 metroch.
4. **Úseky:** klesanie je jazda, stúpanie rýchlejšie než 1,2 m/s lanovka, pomalšie výstup.
5. **Státie:** keď GPS hlási nulovú rýchlosť, zmena polohy ani výšky sa nepočíta. Skutočný tablet ležiaci pri okne bez
   tohto pravidla „zjazdil“ 53 metrov, lebo sa GPS po zapnutí usadzovalo.
6. **Výpadok nad 30 sekúnd** záznam rozdelí. Čo sa dialo medzitým, nevieme, preto to nepočítame.

### Prečo je to takto a aké boli alternatívy

**Do databázy idú surové body, výsledky sa počítajú.** Keď vylepším výpočet, zlepšia sa aj staré jazdy. Uložené súčty
by boli rýchlejšie, ale navždy s pôvodnými chybami.

**Každý bod sa zapíše hneď.** Pád stratí najviac posledný. Po reštarte sa otvorená jazda uzavrie časom posledného bodu
a označí ako prerušená.

**Bez povolenia polohy na pozadí.** Službu typu `location` spúšťa tlačidlo vo viditeľnej aplikácii, a to Androidu stačí.
Cena: po páde sa záznam sám neobnoví.

**`LocationManager` namiesto služieb Google.** Na lyžiach chceme priamo GPS a aplikácia funguje aj bez Google. Zlúčená
poloha od Google by bola lepšia v meste, kde pomáha Wi-Fi.

**Aplikácia nepotrebuje server.** Prvá verzia čítala údaje z backendu na počítači. Na svahu by to znamenalo mať doma
stále zapnutý a z internetu dostupný počítač. Teraz číta weby sama. Cena: parsery sú v Pythone aj v Kotline a pri zmene
webu treba opraviť oba. Aby sa nerozišli, testujú sa na tých istých ukážkach. Alternatívou by bol verejný server, ten
však treba platiť, zabezpečiť a udržiavať.

**Mapa je z OpenStreetMap cez MapLibre.** Nepotrebuje kľúč ani účet. Trate, lanovky a štýl sú priamo v aplikácii, takže
sa spolu s trasou kreslia aj bez internetu; sťahuje sa iba podklad. Google Maps by chceli kľúč a služby Google.

**Farby sú relatívne k jednej jazde.** Červená je najrýchlejšie miesto tejto jazdy, nie pevná rýchlosť. Rozdiely
vidno aj u začiatočníka, dve jazdy sa však podľa farby porovnávať nedajú. Preto je pod mapou legenda s km/h.

**Farba trasy podľa zjazdovky.** Zobrať pre každý bod najbližšiu trať nestačí: na križovatkách a pri súbehu by farba
blikala. Preto sa hľadá priebeh celej jazdy s najmenšou odchýlkou, v ktorom každá zmena farby niečo stojí (Viterbiho
algoritmus). Ďalej než 45 m od všetkých tratí sa farba neháda a úsek je „mimo známej trate“. Lanovku dole prezradí cesta
priamo pod lanom stálou rýchlosťou, takže sa nepočíta ako jazda.

**Autobus nie je jazda.** Úsek, ktorý vedie aspoň 300 m po ceste a ďaleko od každej zjazdovky, sa z trasy aj súčtov vynechá.
Keď vedie zjazdovka pri ceste, nie je to jednoznačné a nevynechá sa nič. Body v databáze ostanú, takže pravidlo sa dá
kedykoľvek zmeniť bez straty údajov.

**Import číta súbory, nie cudzie účty.** Prihlasovanie do Bergfexu alebo Samsungu by znamenalo heslá a závislosť od cudzej
služby. Zo súboru sa uložia iba body a všetko ostatné sa vypočíta rovnako ako pri vlastnom zázname. Lyžovanie sa spozná
podľa lanovky: stúpanie aspoň 50 m rýchlosťou 0,6 m/s bicyklom bežne nejde. Pomalú lanovku spozná podľa mapy. Deň nahratý z dvoch aplikácií sa odhalí
podľa prekrytia časov. Samsung pri státí body nezapisuje, preto sa za výpadok berú až dve minúty, nie 30 sekúnd.

### 5 otázok na pohovor

**1. Prečo služba na popredí a nie WorkManager?**
WorkManager je na prácu, ktorú možno odložiť. Záznam polohy musí bežať stále a používateľ o ňom musí vedieť, preto
služba s trvalou notifikáciou.

**2. Ako rozlíšiš jazdu od lanovky?**
Podľa vyhladenej výšky. Smer zmením až po 15 metroch opačným smerom, takže šum ani malé vlny nevytvoria falošnú jazdu.
Rovnú lanovku takto nespoznám, to je známe obmedzenie.

**3. Prečo je maximálna rýchlosť medián troch hodnôt?**
Jeden chybný bod by inak spravil nezmyselný rekord. Medián ho zahodí, skutočnú rýchlosť trvajúcu tri sekundy zachová.

**4. Ako si overil výpočty, keď nevieš, čo je pravda?**
Umelou trasou, pri ktorej výsledok poznám. Pridávam do nej náhodný šum s dvadsiatimi rôznymi začiatkami, skoky
a výpadky a kontrolujem odchýlku do 5 %.

**5. Kam idú údaje o polohe?**
Trasa nikam. Je iba v databáze v telefóne, záloha do cloudu je vypnutá a súbor vznikne, iba keď si jazdu sám uložíš.
Podklad mapy sa však sťahuje z OpenFreeMap, ktorý tak vidí IP adresu a zobrazenú oblasť.
