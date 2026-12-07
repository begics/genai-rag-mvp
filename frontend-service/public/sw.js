// Offline shell for the RAG Assistant. Only static, user-independent files are cached.
// Subresources are handled by allowlist: only the listed shell files are intercepted. Page
// navigations fall back to offline.html, except NETWORK_ONLY paths (API downloads, sign-in,
// sign-out), which always go straight to the network. Only shell files are ever stored.
// The image build replaces __BUILD_ID__ with a hash of public/, so any shell change yields a new
// cache name and installed clients see the update notice. Unstamped (local) copies keep the placeholder.
const VERSION = '__BUILD_ID__';
const CACHE = `rag-shell-${VERSION}`;
const PAGES = ['/', '/index.html', '/files', '/files.html', '/how-it-works', '/how-it-works.html', '/ops', '/ops.html'];
const SHELL = [
  ...PAGES, '/offline.html',
  '/assistant.css', '/assistant.js', '/assistant-answers.js', '/assistant-files.js', '/assistant-pipeline.js',
  '/files.css', '/files.js', '/files-library.js', '/files-detail.js', '/files-bulk.js', '/files-compare.js',
  '/files-upload.js', '/files-budget.js',
  '/rag-flow.css', '/ops-guide.css', '/ops-metrics.css', '/data-display.css', '/offline.css', '/pwa.js', '/api-client.js',
  '/how-map.css', '/how-map.js', '/how-it-works.js', '/ops.js', '/ops-incidents.js',
  '/manifest.webmanifest', '/icons/icon.svg', '/icons/icon-192.png', '/icons/icon-512.png',
  '/icons/icon-maskable-512.png', '/icons/apple-touch-icon.png'
];
const NETWORK_ONLY = ['/api/', '/oauth2/', '/login/', '/logout', '/sign-in', '/files/sign-in'];
const SHELL_PATHS = new Set(SHELL);

self.addEventListener('install', (event) => {
  // No skipWaiting here: a new version waits until the page accepts the update notice.
  // cache: 'reload' bypasses the browser HTTP cache, so a new version never stores assets from the previous build.
  event.waitUntil(caches.open(CACHE)
    .then((cache) => cache.addAll(SHELL.map((path) => new Request(path, { cache: 'reload' })))));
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
      event.respondWith(networkFirst(request, url.pathname, '/offline.html'));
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
