// Čisté funkcie bez DOM, aby sa dali testovať samostatne (backend/tests/test_web.py).

const HOUR = 3600e3;
export const MAX_FETCH_AGE = 3 * HOUR;
const MAX_SOURCE_AGE = { status: 24 * HOUR, lifts: 24 * HOUR, slopes: 24 * HOUR, snow: 36 * HOUR, weather: 3 * HOUR };

/** Zastaranosť sa prepočíta aj v prehliadači: odpoveď z offline cache mohla medzitým zostarnúť. */
export function freshness(name, section, now = Date.now()) {
  if (!section.known) return "unknown";
  if (section.stale === true) return "stale";
  if (now - Date.parse(section.fetched_at) > MAX_FETCH_AGE) return "stale";
  if (!section.source_time) return "unverified";
  return now - Date.parse(section.source_time) > MAX_SOURCE_AGE[name] ? "stale" : "fresh";
}

export function ago(iso, now = Date.now()) {
  if (!iso) return null;
  const minutes = Math.round((now - Date.parse(iso)) / 60e3);
  if (minutes < 1) return "práve teraz";
  if (minutes < 60) return `pred ${minutes} min`;
  const hours = Math.round(minutes / 60);
  if (hours < 48) return `pred ${hours} h`;
  return `pred ${Math.round(hours / 24)} dňami`;
}

export function when(iso) {
  return iso ? new Date(iso).toLocaleString("sk-SK", { timeZone: "Europe/Bratislava", day: "numeric", month: "numeric", hour: "2-digit", minute: "2-digit" }) : null;
}

export function ageText(name, section, now = Date.now()) {
  const kind = freshness(name, section, now);
  if (kind === "unknown") return section.reason ? `neznáme: ${section.reason}` : "neznáme";
  if (kind === "unverified") return `vek neznámy, stiahnuté ${ago(section.fetched_at, now)}`;
  const text = section.source_time ? `údaj strediska z ${when(section.source_time)}` : `stiahnuté ${ago(section.fetched_at, now)}`;
  return kind === "stale" ? `zastarané, ${text}` : text;
}

/** Pri viacerých častiach platí tá najhoršia. */
export function worst(sections, names, now = Date.now()) {
  const order = ["unknown", "stale", "unverified", "fresh"];
  return names.map((n) => freshness(n, sections[n], now)).sort((a, b) => order.indexOf(a) - order.indexOf(b))[0];
}

export function snowRange(section) {
  if (!section.known || section.data.max_cm === null) return "neznáme";
  const { min_cm: min, max_cm: max } = section.data;
  return min === max ? `${max} cm` : `${min}–${max} cm`;
}

export function ratio(section) {
  return section.known ? `${section.data.open} z ${section.data.total}` : "neznáme";
}

export function value(v, unit = "") {
  return v === null || v === undefined ? "–" : `${v.toLocaleString("sk-SK")}${unit && ` ${unit}`}`;
}

/** Zaokrúhlená teplota; + 0 zmení „-0“ na „0“. */
export function degrees(v) {
  return v === null || v === undefined ? "–" : String(Math.round(v) + 0);
}

const WEATHER = [
  [[0], "jasno"], [[1], "takmer jasno"], [[2], "polooblačno"], [[3], "zamračené"], [[45, 48], "hmla"],
  [[51, 53, 55], "mrholenie"], [[56, 57], "mrznúce mrholenie"], [[61, 63, 65], "dážď"], [[66, 67], "mrznúci dážď"],
  [[71, 73, 75, 77], "sneženie"], [[80, 81, 82], "prehánky"], [[85, 86], "snehové prehánky"], [[95, 96, 99], "búrka"],
];
export function weatherText(code) {
  return WEATHER.find(([codes]) => codes.includes(code))?.[1] ?? "neznáme";
}

/** GeoJSON na cesty pre SVG. Poludníky sa smerom na sever zbiehajú, preto sa šírka násobí kosínusom. */
export function mapPaths(geojson, width = 1000) {
  const lines = geojson.features.map((f) => (f.geometry.type === "Polygon" ? f.geometry.coordinates[0] : f.geometry.coordinates));
  const all = lines.flat();
  const range = (i) => all.reduce(([lo, hi], p) => [Math.min(lo, p[i]), Math.max(hi, p[i])], [Infinity, -Infinity]);
  const [west, east] = range(0);
  const [south, north] = range(1);
  const shrink = Math.cos((((south + north) / 2) * Math.PI) / 180);
  const pad = 20;
  const scale = (width - 2 * pad) / Math.max((east - west) * shrink, 1e-6);
  const at = ([lon, lat]) => `${(pad + (lon - west) * shrink * scale).toFixed(1)} ${(pad + (north - lat) * scale).toFixed(1)}`;
  return {
    width, height: Math.round((north - south) * scale + 2 * pad),
    paths: geojson.features.map((f, i) => ({
      ...f.properties, d: `M${lines[i].map(at).join("L")}${f.geometry.type === "Polygon" ? "Z" : ""}`,
    })),
  };
}
