// Minimal service worker to enable PWA installability on HTTPS origins.
// FlipPad is a live LAN controller; API, cert, and WebSocket traffic bypass the SW.
const SW_CACHE_PREFIX = 'flippad-';

self.addEventListener('install', () => {
  self.skipWaiting();
});

self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches.keys()
      .then((keys) => Promise.all(keys.filter((k) => k.startsWith(SW_CACHE_PREFIX) || k === 'flippad').map((k) => caches.delete(k))))
      .catch(() => {})
      .then(() => self.clients.claim())
  );
});

self.addEventListener('fetch', (event) => {
  const req = event.request;
  if (req.method !== 'GET') return;

  let url;
  try {
    url = new URL(req.url);
  } catch {
    return;
  }

  if (url.origin !== self.location.origin) return;
  const p = url.pathname;
  if (
    p.startsWith('/api/') ||
    p === '/cert' ||
    p === '/flippad-ca.crt' ||
    p === '/ws' ||
    p.startsWith('/ws/')
  ) {
    return;
  }

  event.respondWith(
    fetch(req).catch(() => {
      if (req.mode === 'navigate') {
        return new Response('FlipPad companion is restarting. Please reload in a moment.', {
          status: 503,
          headers: { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' },
        });
      }
      return Response.error();
    })
  );
});
