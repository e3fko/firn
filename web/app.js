import { ageText, ago, degrees, mapPaths, ratio, snowRange, value, weatherText, when, worst } from "./logic.js";

const main = document.getElementById("main");
const banner = document.getElementById("banner");
const STATE = { open: "Otvorené", closed: "Zatvorené", unknown: "Neznáme" };
const ROW_STATE = { open: "v prevádzke", closed: "mimo prevádzky", unknown: "neznáme" };
const PISTE = { easy: "ľahká", medium: "stredná", hard: "ťažká" };

/** Vytvorí prvok. Text ide vždy cez textové uzly, takže HTML z cudzích webov sa nikdy nevykoná. */
function h(tag, attrs = {}, ...children) {
  const node = document.createElement(tag);
  for (const [key, val] of Object.entries(attrs)) if (val !== null) node.setAttribute(key, val);
  node.append(...children.flat().filter((c) => c !== null && c !== undefined));
  return node;
}

async function api(path) {
  const response = await fetch(`/api/resorts${path}`, { signal: AbortSignal.timeout(10000) });
  if (response.status === 404) throw new Error("Také stredisko nepoznáme.");
  if (!response.ok) throw new Error(`Server odpovedal chybou ${response.status}.`);
  const cached = response.headers.get("X-Firn-Cached");
  if (cached) offlineSince = cached;
  return response.json();
}

let offlineSince = null;

function state(section) {
  const key = section.known ? section.data.state : "unknown";
  return h("b", { class: `state ${key}` }, STATE[key]);
}

function cell(label, content) {
  return h("div", { class: "cell" }, h("span", {}, label), content instanceof Node ? content : h("b", {}, content));
}

const AGE = {
  fresh: ["", "údaje sú čerstvé"],
  unverified: ["muted", "vek časti údajov stredisko neuvádza"],
  stale: ["stale", "časť údajov je zastaraná"],
  unknown: ["stale", "časť údajov je neznáma"],
};

function tomorrow(forecast) {
  if (!forecast?.known) return "neznáma";
  const date = new Date(Date.now() + 864e5).toLocaleDateString("sv-SE", { timeZone: "Europe/Bratislava" });
  const day = forecast.data.top.days.find((d) => d.date === date);
  return day ? `${degrees(day.temp_max_c)} °C, ${weatherText(day.weather_code)}` : "neznáma";
}

async function overview() {
  const { resorts } = await api("");
  const forecasts = await Promise.all(resorts.map((r) => api(`/${r.id}/forecast`).catch(() => null)));
  const items = resorts.map((r, i) => {
    const s = r.sections;
    const [cls, text] = AGE[worst(s, ["status", "lifts", "slopes", "snow"])];
    return h("li", {}, h("a", { href: `#/${r.id}` },
      h("div", { class: "who" }, h("div", { class: "name" }, r.name),
        h("div", { class: "small muted" }, `${r.region}, ${r.bottom.elevation_m}–${r.top.elevation_m} m n. m.`), state(s.status)),
      cell("Lanovky", ratio(s.lifts)), cell("Trate", ratio(s.slopes)), cell("Sneh", snowRange(s.snow)),
      cell("Zajtra hore", tomorrow(forecasts[i])),
      h("div", { class: `age small ${cls}` }, `Stiahnuté ${ago(s.status.fetched_at) ?? "zatiaľ nie"}; ${text}`)));
  });
  return ["Prehľad", h("h1", {}, "Strediská"), h("p", { class: "muted" }, "Posledný známy stav lanoviek, tratí a snehu."), h("ul", { class: "board" }, items)];
}

function age(name, section) {
  const kind = worst({ [name]: section }, [name]);
  return h("p", { class: `small ${kind === "stale" || kind === "unknown" ? "stale" : "muted"}` },
    `${ageText(name, section)} · `, h("a", { href: section.source_url, rel: "noreferrer" }, "zdroj"));
}

/** Keď je údaj neznámy, ukážeme posledný známy, ale výrazne oddelene. */
function pick(section) {
  if (section.known) return [section.data, null];
  if (!section.last_known) return [null, null];
  return [section.last_known.data, h("p", { class: "stale" }, `Aktuálny údaj chýba. Nižšie je posledný známy, stiahnutý ${when(section.last_known.fetched_at)}.`)];
}

function table(head, rows) {
  return h("div", { class: "scroll", tabindex: "0", role: "region", "aria-label": head[0][0] },
    h("table", {}, h("thead", {}, h("tr", {}, head.map(([t, c]) => h("th", { scope: "col", class: c ?? null }, t)))), h("tbody", {}, rows)));
}

function rowState(status) {
  return h("td", { class: status }, ROW_STATE[status]);
}

function slopes(sections) {
  const [data, warning] = pick(sections.slopes);
  const parts = [h("h2", {}, "Zjazdovky"), age("slopes", sections.slopes), warning];
  if (!data) return parts;
  const [snow, snowWarning] = pick(sections.snow);
  const depth = new Map((snow?.items ?? []).map((i) => [`${i.code}|${i.name}`, i]));
  const rows = data.items.map((i) => {
    const s = depth.get(`${i.code}|${i.name}`);
    const level = i.difficulty[0];
    return h("tr", {}, h("th", { scope: "row" }, i.code ? h("span", { class: `piste ${level ?? ""}` }, i.code) : null, i.name ?? "bez názvu"),
      rowState(i.status), h("td", { class: "wide" }, i.difficulty.map((d) => PISTE[d]).join(", ") || "neznáma"),
      h("td", { class: "num" }, value(s?.depth_cm, "cm")), h("td", { class: "wide" }, s?.condition ?? "–"), h("td", { class: "num wide" }, value(i.length_m, "m")));
  });
  const same = sections.snow.source_time === sections.slopes.source_time;
  return [...parts, snowWarning, same ? null : h("div", {}, h("span", { class: "small" }, "Sneh má vlastný dátum:"), age("snow", sections.snow)),
    table([["Zjazdovka"], ["Stav"], ["Náročnosť", "wide"], ["Sneh", "num"], ["Podmienky", "wide"], ["Dĺžka", "num wide"]], rows)];
}

function lifts(section) {
  const [data, warning] = pick(section);
  const parts = [h("h2", {}, "Lanovky a vleky"), age("lifts", section), warning];
  if (!data) return parts;
  const rows = data.items.map((i) => h("tr", {}, h("th", { scope: "row" }, i.code ? h("span", { class: "piste" }, i.code) : null, i.name ?? "bez názvu"),
    rowState(i.status), h("td", { class: "wide" }, i.ski ? i.type ?? "–" : "nie je lyžiarske zariadenie"), h("td", { class: "num wide" }, value(i.length_m, "m"))));
  return [...parts, table([["Zariadenie"], ["Stav"], ["Typ alebo miesto", "wide"], ["Dĺžka", "num wide"]], rows)];
}

function forecastPart(f) {
  const parts = [h("h2", {}, "Predpoveď")];
  if (!f?.known) return [...parts, h("p", { class: "stale" }, `Predpoveď je neznáma: ${f?.reason ?? "server neodpovedal"}.`)];
  const old = f.stale || Date.now() - Date.parse(f.fetched_at) > 3 * 3600e3;
  parts.push(h("p", { class: `small ${old ? "stale" : "muted"}` }, `${old ? "Zastarané, s" : "S"}tiahnuté ${when(f.fetched_at)}, Open-Meteo`));
  for (const station of [f.data.top, f.data.bottom]) {
    const rows = station.days.map((d) => h("tr", {},
      h("th", { scope: "row" }, new Date(`${d.date}T12:00`).toLocaleDateString("sk-SK", { weekday: "short", day: "numeric", month: "numeric" })),
      h("td", {}, weatherText(d.weather_code)),
      h("td", { class: "num" }, d.temp_min_c === null || d.temp_max_c === null ? "–" : `${degrees(d.temp_min_c)} / ${degrees(d.temp_max_c)} °C`),
      h("td", { class: "num" }, value(d.snowfall_cm, "cm")), h("td", { class: "num wide" }, value(d.precipitation_mm, "mm")), h("td", { class: "num wide" }, value(d.gusts_kmh, "km/h"))));
    parts.push(h("h3", {}, `${station.name}, ${station.elevation_m} m n. m.`),
      table([["Deň"], ["Počasie"], ["Min / max", "num"], ["Nový sneh", "num"], ["Zrážky", "num wide"], ["Nárazy vetra", "num wide"]], rows));
  }
  return parts;
}

async function detail(id) {
  const path = `/${encodeURIComponent(id)}`;
  const [r, forecast, map] = await Promise.all([api(path), api(`${path}/forecast`).catch(() => null), mapPart(id)]);
  const s = r.sections;
  const status = s.status.data;
  const weather = s.weather.known ? `${value(s.weather.data.temperature_c)} °C` : "neznáme";
  return [r.name, h("p", {}, h("a", { href: "#/" }, "← Všetky strediská")), h("h1", {}, r.name),
    h("p", { class: "muted" }, `${r.region}, ${r.bottom.elevation_m}–${r.top.elevation_m} m n. m. · `, h("a", { href: r.website, rel: "noreferrer" }, "web strediska")),
    h("dl", { class: "facts" }, [["Stredisko", state(s.status)], ["Lanovky", ratio(s.lifts)], ["Trate", ratio(s.slopes)], ["Sneh", snowRange(s.snow)], ["Teplota na webe", weather]]
      .map(([k, v]) => h("div", {}, h("dt", {}, k), h("dd", {}, v)))),
    age("status", s.status), status?.hours ? h("p", {}, `Prevádzkový čas podľa strediska: ${status.hours}`) : null,
    status?.notice ? h("div", { class: "note" }, h("p", { class: "small muted" }, "Oznam strediska"), h("p", {}, status.notice)) : null,
    ...map, ...slopes(s), ...lifts(s.lifts), ...forecastPart(forecast)];
}

const LEVEL = { novice: "easy", easy: "easy", intermediate: "medium", advanced: "hard", expert: "hard" };
const LEGEND = [["easy", "ľahká"], ["medium", "stredná"], ["hard", "ťažká"], ["other", "neznáma"], ["lift", "lanovka"]];

function svg(tag, attrs, ...children) {
  const node = document.createElementNS("http://www.w3.org/2000/svg", tag);
  for (const [key, val] of Object.entries(attrs)) node.setAttribute(key, val);
  node.append(...children);
  return node;
}

const maps = new Map();
async function mapPart(id) {
  try {
    if (!maps.has(id)) {
      const response = await fetch(`maps/${encodeURIComponent(id)}.geojson`, { signal: AbortSignal.timeout(10000) });
      if (!response.ok) return [];
      maps.set(id, mapPaths(await response.json()));
    }
  } catch { return []; } // mapa je doplnok, stránka funguje aj bez nej
  const { width, height, paths } = maps.get(id);
  const order = { area: 0, slope: 1, lift: 2 };
  const shapes = [...paths].sort((a, b) => order[a.kind] - order[b.kind]).map((p) =>
    svg("path", { d: p.d, class: p.kind === "lift" ? "lift" : `${p.kind} ${LEVEL[p.difficulty] ?? "other"}` }, svg("title", {}, p.name ?? (p.kind === "lift" ? "lanovka" : "zjazdovka"))));
  return [h("h2", {}, "Mapa"), h("figure", { class: "map" },
    svg("svg", { viewBox: `0 0 ${width} ${height}`, role: "img", "aria-label": "Mapa zjazdoviek a lanoviek" }, ...shapes),
    h("figcaption", { class: "small" }, LEGEND.map(([cls, text]) => h("span", { class: `key ${cls}` }, text)),
      h("span", { class: "muted" }, "Sever je hore. © ", h("a", { href: "https://www.openstreetmap.org/copyright", rel: "noreferrer" }, "OpenStreetMap"))))];
}

let turn = 0;
async function render(focus = false) {
  const mine = ++turn;
  const id = location.hash.replace(/^#\/?/, "");
  offlineSince = null;
  let title, nodes;
  try {
    [title, ...nodes] = await (id ? detail(id) : overview());
  } catch (error) {
    title = "Chyba";
    const text = error instanceof TypeError || error.name === "TimeoutError" ? "Server neodpovedá a uložené údaje nie sú k dispozícii." : error.message;
    nodes = [h("h1", {}, "Údaje sa nepodarilo načítať"), h("p", {}, text), h("p", {}, h("a", { href: "#/" }, "Späť na prehľad"))];
  }
  if (mine !== turn) return; // medzitým sa otvorila iná stránka
  document.title = `${title} | Firn`;
  main.replaceChildren(...nodes.flat().filter(Boolean));
  banner.hidden = !offlineSince;
  banner.textContent = offlineSince ? `Server nie je dostupný. Vidíš uložené údaje z ${when(offlineSince)}.` : "";
  if (focus) { main.focus({ preventScroll: true }); scrollTo(0, 0); }
}

const button = document.getElementById("theme");
const dark = () => (document.documentElement.dataset.theme ?? (matchMedia("(prefers-color-scheme: dark)").matches ? "dark" : "light")) === "dark";
const label = () => { button.textContent = dark() ? "Svetlý režim" : "Tmavý režim"; };
button.addEventListener("click", () => {
  const next = dark() ? "light" : "dark";
  document.documentElement.dataset.theme = next;
  try { localStorage.setItem("theme", next); } catch { /* voľba platí len teraz */ }
  label();
});
matchMedia("(prefers-color-scheme: dark)").addEventListener("change", label);
label();

addEventListener("hashchange", () => render(true));
addEventListener("online", () => render());
document.addEventListener("visibilitychange", () => { if (!document.hidden) render(); });
setInterval(() => { if (!document.hidden) render(); }, 5 * 60e3);
render();
if ("serviceWorker" in navigator) navigator.serviceWorker.register("sw.js");
