// The build stamps this version. Protected navigations are never cached.
const VERSION = '__BUILD_ID__';
const CACHE = `rag-shell-${VERSION}`;
const SHELL = [
  '/offline.html',
  '/auth-status.js', '/ops-ragas.js', '/rag-overview.css',
  '/app-shell.css', '/app-shell.js', '/chat-store.js',
  '/assistant.css', '/assistant.js', '/assistant-answers.js', '/answer-evidence.js', '/markdown-lite.js', '/assistant-scope.js', '/memo.js', '/compare.js', '/assistant-files.js', '/assistant-pipeline.js',
  '/files.css', '/files.js', '/files-library.js', '/files-detail.js', '/files-bulk.js',
  '/files-upload.js', '/files-catalog.js', '/bibtex.js', '/files-progress.js', '/files-search.js', '/files-samples.js', '/progress-model.js', '/charts.js',
  '/rag-flow.css', '/ops-metrics.css', '/data-display.css', '/offline.css', '/pwa.js', '/api-client.js', '/dialog.js',
  '/how-map.css', '/how-map.js', '/how-it-works.css', '/how-it-works.js', '/ops.js', '/ops-audit.js', '/ops-mode.js', '/theme.js', '/panel-resize.js', '/theme-dark.css', '/admin-budget.js', '/ops-incidents.js',
  '/manifest.webmanifest', '/icons/icon.svg', '/icons/icon-192.png', '/icons/icon-512.png',
  '/icons/icon-maskable-512.png', '/icons/apple-touch-icon.png'
];
const NETWORK_ONLY = ['/api/', '/oauth2/', '/login/', '/logout', '/sign-in', '/files/sign-in'];
const SHELL_PATHS = new Set(SHELL);

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE)
    .then((cache) => cache.addAll(SHELL.map((path) => new Request(path, { cache: 'reload' }))))
    .then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys
      .filter((key) => key.startsWith('rag-shell-') && key !== CACHE)
      .map((key) => caches.delete(key))))
    .then(() => self.clients.claim()));
});

self.addEventListener('message', (event) => {
  if (event.data && event.data.type === 'SKIP_WAITING') {
    self.skipWaiting();
  }
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  const url = new URL(request.url);
  if (request.method !== 'GET' || url.origin !== self.location.origin) {
    return;
  }
  if (request.mode === 'navigate') {
    if (!NETWORK_ONLY.some((prefix) => url.pathname.startsWith(prefix))) {
      event.respondWith(fetch(request).catch(async () => {
        const fallback = await caches.match('/offline.html', { cacheName: CACHE });
        if (fallback) return fallback;
        throw new Error('Offline page is unavailable');
      }));
    }
  } else if (SHELL_PATHS.has(url.pathname)) {
    event.respondWith(networkFirst(request, url.pathname, null));
  }
});

async function networkFirst(request, path, fallback) {
  try {
    const response = await fetch(request);
    if (response.ok && response.type === 'basic' && SHELL_PATHS.has(path)) {
      const copy = response.clone();
      caches.open(CACHE).then((cache) => cache.put(path, copy));
    }
    return response;
  } catch (error) {
    const cached = await caches.match(path, { cacheName: CACHE })
      || (fallback && await caches.match(fallback, { cacheName: CACHE }));
    if (cached) {
      return cached;
    }
    throw error;
  }
}