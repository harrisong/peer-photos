import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { networkingLicenses } from '../network/licenses.mjs';

function offlineShell(): Plugin {
  return {
    name: 'peerphotos-offline-shell',
    enforce: 'post',
    generateBundle(_, bundle) {
      const files = ['index.html', 'manifest.webmanifest', 'icon.svg', 'icon-192.png', 'icon-512.png', ...Object.keys(bundle).filter(name => /\.(js|css|wasm|tflite)$/.test(name))];
      const fingerprint = createHash('sha256').update(files.join('|'));
      for (const entry of Object.values(bundle)) fingerprint.update(entry.type === 'chunk' ? entry.code : entry.source);
      for (const file of ['manifest.webmanifest', 'icon.svg', 'icon-192.png', 'icon-512.png']) fingerprint.update(readFileSync(new URL(`./public/${file}`, import.meta.url)));
      const version = fingerprint.digest('hex').slice(0, 16);
      this.emitFile({ type: 'asset', fileName: 'sw.js', source: `
const PREFIX = 'peerphotos-shell:' + self.registration.scope + ':';
const CACHE = PREFIX + '${version}';
const FILES = ${JSON.stringify(files)};
const urls = FILES.map(file => new URL(file, self.registration.scope).href);
self.addEventListener('install', event => event.waitUntil(caches.open(CACHE).then(cache => cache.addAll(urls))));
self.addEventListener('activate', event => event.waitUntil(caches.keys().then(keys => Promise.all(keys.filter(key => key.startsWith(PREFIX) && key !== CACHE).map(key => caches.delete(key)))).then(() => self.clients.claim())));
self.addEventListener('fetch', event => {
  if (event.request.method !== 'GET') return;
  const url = new URL(event.request.url);
  if (url.origin !== self.location.origin) return;
  if (event.request.mode === 'navigate' && url.href.startsWith(self.registration.scope)) {
    event.respondWith(fetch(event.request).catch(() => caches.open(CACHE).then(cache => cache.match(new URL('index.html', self.registration.scope).href, { ignoreVary: true }))));
  } else if (urls.includes(url.href)) {
    // These are public, immutable app assets. Ignore a host's Vary: Origin
    // header so anonymous module/CSS requests match the precached response.
    event.respondWith(caches.open(CACHE).then(cache => cache.match(url.href, { ignoreVary: true })).then(cached => cached || fetch(event.request)));
  }
});
` });
    },
  };
}

export default defineConfig({
  base: process.env.WEB_BASE_PATH || '/',
  plugins: [react(), {
    name: 'bundled-face-model',
    generateBundle() {
      const licenses = networkingLicenses() + '\n\nLeaflet\n' + readFileSync(new URL('./node_modules/leaflet/LICENSE', import.meta.url), 'utf8') + '\n\nMediaPipe\n' + readFileSync(new URL('./node_modules/@mediapipe/tasks-vision/LICENSE', import.meta.url), 'utf8') + '\n\n' + readFileSync(new URL('./node_modules/@mediapipe/tasks-vision/NOTICE', import.meta.url), 'utf8');
      this.emitFile({ type: 'asset', fileName: 'third-party-licenses.txt', source: licenses });
      this.emitFile({ type: 'asset', fileName: 'vision/face_detector.tflite', source: readFileSync(new URL('./assets/vision/blaze_face_short_range.tflite', import.meta.url)) });
      for (const name of ['vision_wasm_internal.js', 'vision_wasm_internal.wasm', 'vision_wasm_nosimd_internal.js', 'vision_wasm_nosimd_internal.wasm']) {
        this.emitFile({ type: 'asset', fileName: `vision/${name}`, source: readFileSync(new URL(`./node_modules/@mediapipe/tasks-vision/wasm/${name}`, import.meta.url)) });
      }
    },
  }, offlineShell()],
  build: { target: 'es2022', sourcemap: false },
});
