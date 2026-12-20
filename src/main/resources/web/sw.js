// Keeps the page, its script and styles on the phone so Launch Day opens at the field with no signal.
// Network first (always the newest version when online), the cached copy when not. API calls are never cached.
const CACHE = 'arcsim-shell-v1';
const SHELL = ['/', '/app.js', '/quick.js', '/app.css', '/icon.png'];
// Fill the cache straight away: the page that registered this worker loaded before it was there.
self.addEventListener('install', (e) => {
  self.skipWaiting();
  e.waitUntil(caches.open(CACHE).then((c) => Promise.all(SHELL.map((u) => fetch(u, { credentials: 'same-origin' })
    .then((r) => { if (r.ok && !r.headers.get('X-ArcSim-Login')) return c.put(u, r); }).catch(() => {})))));
});
self.addEventListener('activate', (e) => { e.waitUntil(self.clients.claim()); });
self.addEventListener('fetch', (e) => {
  const url = new URL(e.request.url);
  if (e.request.method !== 'GET' || url.origin !== location.origin || url.pathname.startsWith('/api/')) return;
  const key = e.request.mode === 'navigate' ? '/' : url.pathname;
  if (e.request.mode !== 'navigate' && !SHELL.includes(key)) return;
  e.respondWith(fetch(e.request).then((r) => {
    // Only a real page: not the sign-in page a signed-out visitor gets at '/'.
    if (r.ok && !(key === '/' && r.headers.get('X-ArcSim-Login'))) { const copy = r.clone(); caches.open(CACHE).then((c) => c.put(key, copy)); }
    return r;
  }).catch(() => caches.open(CACHE).then((c) => c.match(key)).then((m) => m || new Response('Offline, and this page was never opened here before.', { status: 503 }))));
});
