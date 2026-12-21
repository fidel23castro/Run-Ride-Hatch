// Run Ride Hatch Service Worker – v1.3 – 2026-12-21
// Bei jedem Update VERSION hochzählen, dann holen sich alle Geräte die neue Fassung.
const VERSION = 'runridehatch-v1.3';
const FILES = ['./', './index.html', './manifest.webmanifest', './icons/icon-192.png', './icons/icon-512.png', './icons/icon-maskable-512.png', './icons/apple-touch-icon.png'];

self.addEventListener('install', e => {
  e.waitUntil(caches.open(VERSION).then(c => c.addAll(FILES)));
  self.skipWaiting();
});

self.addEventListener('activate', e => {
  e.waitUntil(
    caches.keys()
      .then(keys => Promise.all(keys.filter(k => k !== VERSION).map(k => caches.delete(k))))
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', e => {
  const req = e.request;
  if (req.method !== 'GET' || new URL(req.url).origin !== location.origin) return;
  // Seite: erst Netz (immer neueste Version), offline aus dem Cache
  if (req.mode === 'navigate') {
    e.respondWith(
      fetch(req, { cache: 'no-store' }).then(res => {
        const copy = res.clone();
        caches.open(VERSION).then(c => c.put('./index.html', copy));
        return res;
      }).catch(() => caches.match('./index.html'))
    );
    return;
  }
  // Versionsdatei nie aus dem Cache
  if (new URL(req.url).pathname.endsWith('version.json')) return;
  // Rest: Cache zuerst
  e.respondWith(caches.match(req).then(hit => hit || fetch(req)));
});
