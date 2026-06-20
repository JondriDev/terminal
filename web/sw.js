/* MESIN · service worker — offline app shell.
   The web terminal is fully static, so cache it on install and serve
   cache-first; that lets Mesin run with no network, like the native app.
   Navigations are network-first so deploys show up, falling back to the
   cached shell when offline. */

const VERSION = 'mesin-web-v1';
const SHELL = [
  './',
  './index.html',
  './styles.css',
  './palette.js',
  './terminal.js',
  './shell.js',
  './main.js',
  './manifest.webmanifest',
  './favicon.png',
  './icons/icon-192.png',
  './icons/icon-512.png',
];

self.addEventListener('install', (e) => {
  e.waitUntil((async () => {
    const cache = await caches.open(VERSION);
    await Promise.allSettled(SHELL.map((u) => cache.add(u)));
    self.skipWaiting();
  })());
});

self.addEventListener('activate', (e) => {
  e.waitUntil((async () => {
    const keys = await caches.keys();
    await Promise.all(keys.filter((k) => k !== VERSION).map((k) => caches.delete(k)));
    await self.clients.claim();
  })());
});

self.addEventListener('fetch', (e) => {
  const req = e.request;
  if (req.method !== 'GET') return;
  const url = new URL(req.url);
  const sameOrigin = url.origin === self.location.origin;

  if (req.mode === 'navigate') {
    e.respondWith((async () => {
      try {
        const fresh = await fetch(req);
        (await caches.open(VERSION)).put('./index.html', fresh.clone());
        return fresh;
      } catch {
        return (await caches.match('./index.html')) || (await caches.match('./')) || Response.error();
      }
    })());
    return;
  }

  if (sameOrigin) {
    e.respondWith((async () => {
      const cached = await caches.match(req);
      if (cached) return cached;
      try {
        const fresh = await fetch(req);
        if (fresh.ok) (await caches.open(VERSION)).put(req, fresh.clone());
        return fresh;
      } catch { return Response.error(); }
    })());
    return;
  }

  // Cross-origin (fonts): stale-while-revalidate.
  e.respondWith((async () => {
    const cached = await caches.match(req);
    const fetching = fetch(req).then((res) => {
      if (res.ok) caches.open(VERSION).then((c) => c.put(req, res.clone()));
      return res;
    }).catch(() => cached);
    return cached || fetching;
  })());
});
