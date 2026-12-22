// Offline režim. Aplikácia aj dáta: najprv sieť, cache iba keď server neodpovedá.
const CACHE = "firn-v1";
const SHELL = ["./", "style.css", "theme.js", "app.js", "logic.js", "manifest.webmanifest", "icons/icon.svg", "icons/icon-192.png"];

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener("activate", (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k))))
    .then(() => self.clients.claim()));
});

self.addEventListener("fetch", (event) => {
  const url = new URL(event.request.url);
  if (event.request.method !== "GET" || url.origin !== location.origin) return;
  if (url.pathname === "/health" || url.pathname.startsWith("/docs") || url.pathname === "/openapi.json") return;
  event.respondWith(networkFirst(event.request, url.pathname.startsWith("/api/")));
});

async function networkFirst(request, isApi) {
  const cache = await caches.open(CACHE);
  try {
    const response = await fetch(request, { signal: AbortSignal.timeout(8000) });
    if (response.ok) {
      const headers = new Headers(response.headers);
      headers.set("X-Firn-Saved", new Date().toISOString());
      await cache.put(request, new Response(await response.clone().blob(), { status: 200, headers }));
    }
    return response;
  } catch (error) {
    const saved = await cache.match(request, { ignoreSearch: !isApi });
    if (!saved) throw error;
    if (!isApi) return saved;
    // Stránka musí vedieť, že ide o uložené údaje.
    const headers = new Headers(saved.headers);
    headers.set("X-Firn-Cached", saved.headers.get("X-Firn-Saved") ?? "");
    return new Response(await saved.blob(), { status: 200, headers });
  }
}
