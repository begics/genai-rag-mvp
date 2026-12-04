// Offline shell for the RAG Assistant. Only static, user-independent files are cached;
// API, sign-in, and sign-out traffic always goes to the network and is never stored.
const CACHE = 'rag-shell-v1';
const SHELL = [
  '/', '/index.html', '/files', '/files.html', '/offline.html',
  '/files.css', '/files.js', '/rag-flow.css', '/offline.css', '/pwa.js',
  '/manifest.webmanifest', '/icons/icon.svg', '/icons/icon-192.png', '/icons/icon-512.png'
];
const SHELL_PATHS = new Set(SHELL);
const PASS_THROUGH = ['/api/', '/oauth2/', '/login/', '/logout', '/files/sign-in'];

self.addEventListener('install', (event) => {
  event.waitUntil(caches.open(CACHE).then((cache) => cache.addAll(SHELL)).then(() => self.skipWaiting()));
});

self.addEventListener('activate', (event) => {
  event.waitUntil(caches.keys()
    .then((keys) => Promise.all(keys.filter((key) => key !== CACHE).map((key) => caches.delete(key))))
    .then(() => self.clients.claim()));
});

self.addEventListener('fetch', (event) => {
  const request = event.request;
  const url = new URL(request.url);
  if (request.method !== 'GET' || url.origin !== self.location.origin
      || PASS_THROUGH.some((prefix) => url.pathname.startsWith(prefix))) {
    return;
  }
  if (request.mode === 'navigate') {
    event.respondWith(networkFirst(request, url.pathname, '/offline.html'));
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
    const cached = await caches.match(path) || (fallback && await caches.match(fallback));
    if (cached) {
      return cached;
    }
    throw error;
  }
}
