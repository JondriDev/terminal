/* ═══════════════════════════════════════════════
   MESIN · service worker — offline app shell
   Makes the web terminal installable and fully usable
   offline, matching the self-contained, no-backend model.

   Strategy:
     • app shell   → precached on install (relative paths,
                      so it works under the /mesin/ subpath)
     • navigations → network-first, fall back to cached shell
     • same-origin → cache-first (static assets rarely change)
     • cross-origin (fonts) → stale-while-revalidate
   ═══════════════════════════════════════════════ */

const VERSION = 'mesin-v1';
const SHELL = [
  './',
  './index.html',
  './manifest.webmanifest',
  './styles.css',
  './palette.js',
  './terminal.js',
  './shell.js',
  './main.js',
  './favicon.png',
  './icons/icon-192.png',
  './icons/icon-512.png',
];

self.addEventListener('install', (e) => {
  e.waitUntil((async () => {
    const cache = await caches.open(VERSION);
    // Cache entries individually so one missing asset can't fail the whole install.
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

self.addEventListener('message', (e) => {
  if (e.data === 'skipWaiting') self.skipWaiting();
});

self.addEventListener('fetch', (e) => {
  const req = e.request;
  if (req.method !== 'GET') return;

  const url = new URL(req.url);
  const sameOrigin = url.origin === self.location.origin;

  // App navigations: network-first so deploys show up, shell fallback offline.
  if (req.mode === 'navigate') {
    e.respondWith((async () => {
      try {
        const fresh = await fetch(req);
        const cache = await caches.open(VERSION);
        cache.put('./index.html', fresh.clone());
        return fresh;
      } catch {
        return (await caches.match('./index.html')) || (await caches.match('./')) || Response.error();
      }
    })());
    return;
  }

  // Same-origin static assets: cache-first.
  if (sameOrigin) {
    e.respondWith((async () => {
      const cached = await caches.match(req);
      if (cached) return cached;
      try {
        const fresh = await fetch(req);
        if (fresh.ok) (await caches.open(VERSION)).put(req, fresh.clone());
        return fresh;
      } catch {
        return Response.error();
      }
    })());
    return;
  }

  // Cross-origin (e.g. Google Fonts): stale-while-revalidate.
  e.respondWith((async () => {
    const cached = await caches.match(req);
    const fetching = fetch(req).then((res) => {
      if (res.ok) caches.open(VERSION).then((c) => c.put(req, res.clone()));
      return res;
    }).catch(() => cached);
    return cached || fetching;
  })());
});
