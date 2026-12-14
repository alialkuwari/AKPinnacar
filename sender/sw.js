/* Minimal SW so Chrome can install the PWA (Android share target). */
const CACHE = 'pinnacar-sender-v2';
const ASSETS = ['./', './index.html', './manifest.webmanifest', './icon-192.png', './icon-512.png'];

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((c) => c.addAll(ASSETS)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys().then((keys) =>
      Promise.all(keys.filter((k) => k !== CACHE).map((k) => caches.delete(k)))
    ).then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  if (url.origin !== self.location.origin) return;
  const path = url.pathname;
  const allowed = ASSETS.some((a) => {
    if (a === './') return path.endsWith('/') || path.endsWith('/index.html');
    return path.endsWith(a.replace(/^\.\//, ''));
  });
  if (!allowed) return;
  event.respondWith(
    caches.match(req).then((cached) => cached || fetch(req))
  );
});
