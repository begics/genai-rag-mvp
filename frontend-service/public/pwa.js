// Registers the offline-shell service worker and shows connection and update notices.
// Styles are set through the DOM so the strict Content-Security-Policy needs no new hashes.
(() => {
  const BANNER_ID = 'pwa-banner';

  function showBanner(message, actionLabel, onAction) {
    let banner = document.getElementById(BANNER_ID);
    if (!banner) {
      banner = document.createElement('div');
      banner.id = BANNER_ID;
      banner.setAttribute('role', 'status');
      banner.setAttribute('aria-live', 'polite');
      Object.assign(banner.style, {
        position: 'fixed', left: '50%', bottom: '16px', transform: 'translateX(-50%)', zIndex: '1000',
        display: 'flex', gap: '12px', alignItems: 'center', maxWidth: 'calc(100% - 32px)',
        padding: '10px 14px', borderRadius: '10px', background: '#172033', color: '#fff',
        font: '500 0.9rem/1.4 system-ui, sans-serif', boxShadow: '0 6px 24px rgba(0,0,0,.2)'
      });
      document.body.appendChild(banner);
    }
    banner.replaceChildren(document.createTextNode(message));
    if (actionLabel) {
      const button = document.createElement('button');
      button.type = 'button';
      button.textContent = actionLabel;
      Object.assign(button.style, {
        minHeight: '36px', padding: '6px 12px', border: '0', borderRadius: '8px',
        background: '#315ee8', color: '#fff', font: 'inherit', cursor: 'pointer'
      });
      button.addEventListener('click', onAction);
      banner.appendChild(button);
    }
  }

  function hideBanner() {
    const banner = document.getElementById(BANNER_ID);
    if (banner) {
      banner.remove();
    }
  }

  let updateWaiting = null;
  let reloadRequested = false;

  function offerUpdate(worker) {
    updateWaiting = worker;
    showBanner('A new version of the app is available.', 'Reload', () => {
      reloadRequested = true;
      worker.postMessage({ type: 'SKIP_WAITING' });
    });
  }

  // A deploy activates the new worker at once (it also clears old caches), but an open page keeps running:
  // reloading by itself would cut off a streaming answer, an upload or unsaved work. Offer the reload instead.
  function offerReload() {
    showBanner('A new version of the app is available.', 'Reload', () => window.location.reload());
  }

  function syncConnectionState() {
    if (!navigator.onLine) {
      showBanner('You are offline. Search, chat, and uploads need a connection.');
    } else if (updateWaiting) {
      offerUpdate(updateWaiting);
    } else {
      hideBanner();
    }
  }

  window.addEventListener('online', syncConnectionState);
  window.addEventListener('offline', syncConnectionState);
  document.addEventListener('DOMContentLoaded', syncConnectionState);

  if (!('serviceWorker' in navigator)) {
    return;
  }
  window.addEventListener('load', () => {
    const hadController = Boolean(navigator.serviceWorker.controller);
    let reloading = false;
    navigator.serviceWorker.addEventListener('controllerchange', () => {
      if (!hadController || reloading) return;
      if (reloadRequested) {
        reloading = true;
        window.location.reload();
      } else {
        offerReload();
      }
    });
    navigator.serviceWorker.register('/sw.js', { scope: '/' }).then((registration) => {
      if (registration.waiting && navigator.serviceWorker.controller) {
        offerUpdate(registration.waiting);
      }
      registration.addEventListener('updatefound', () => {
        const installing = registration.installing;
        if (!installing) {
          return;
        }
        installing.addEventListener('statechange', () => {
          if (installing.state === 'installed' && navigator.serviceWorker.controller) {
            offerUpdate(installing);
          }
        });
      });
    }).catch(() => {
      // The app works without offline support; registration fails on insecure origins.
    });
  });
})();
