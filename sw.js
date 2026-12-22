// Run Ride Hatch Service Worker – v1.5 – 2026-12-22
// Startet die Seite sofort aus dem Cache (spart rund 4 MB pro Start) – auch ohne Netz.
// Neue Versionen holt die Seite selbst: index.html vergleicht APP_VER mit version.json (checkUpdate).
// VERSION nur erhöhen, wenn sich diese Datei oder die Icons ändern.
const VERSION = 'runridehatch-icons-1';
const SEITE = 'runridehatch-seite';
const FILES = ['./manifest.webmanifest', './icons/icon-192.png', './icons/icon-512.png', './icons/icon-maskable-512.png', './icons/apple-touch-icon.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(VERSION).then(c => c.addAll(FILES)));
  self.skipWaiting();
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys()
      .then(keys => Promise.all(keys.filter(k => k !== VERSION && k !== SEITE).map(k => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

async function seite(req) {
  const c = await caches.open(SEITE);
  const hit = await c.match('./index.html');
  if (hit) return hit;
  const res = await fetch(req, { cache: 'no-store' });
  if (res.ok) await c.put('./index.html', res.clone());   // Fehlerseiten nie speichern
  return res;
}

self.addEventListener('fetch', e => {
  const req = e.request, url = new URL(req.url);
  if (req.method !== 'GET' || url.origin !== location.origin) return;
  const start = new URL('./', self.registration.scope).pathname;
  if (req.mode === 'navigate') {
    if (url.pathname === start || url.pathname === start + 'index.html') e.respondWith(seite(req));
    return;
  }
  // Versionsdatei, neue Seite und Datenschutz immer aus dem Netz
  if (url.pathname.endsWith('version.json') || url.pathname.endsWith('.html')) return;
  e.respondWith(caches.match(req).then(hit => hit || fetch(req)));
});
