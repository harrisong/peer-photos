import { defineConfig, type Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { networkingLicenses } from '../network/licenses.mjs';

const visionAssets = new Map([
  ['objects.tflite', new URL('../assets/semantic/objects.tflite', import.meta.url)],
  ['cities.tsv', new URL('../assets/semantic/cities.tsv', import.meta.url)],
  ['face_detector.tflite', new URL('./assets/vision/blaze_face_short_range.tflite', import.meta.url)],
  ...['vision_wasm_internal.js', 'vision_wasm_internal.wasm', 'vision_wasm_nosimd_internal.js', 'vision_wasm_nosimd_internal.wasm'].map(name => [name, new URL(`./node_modules/@mediapipe/tasks-vision/wasm/${name}`, import.meta.url)] as [string, URL]),
]);
const faceAssets = new Map(['face_landmark_68_tiny_model', 'face_recognition_model'].flatMap(model => [`${model}.bin`, `${model}-weights_manifest.json`]).map(name => [name, new URL(`../network/node_modules/@vladmandic/face-api/model/${name}`, import.meta.url)]));

function offlineShell(): Plugin {
  return {
    name: 'peerphotos-offline-shell',
    enforce: 'post',
    generateBundle(_, bundle) {
      const files = ['index.html', 'manifest.webmanifest', 'icon.svg', 'icon-192.png', 'icon-512.png', ...Object.keys(bundle).filter(name => /\.(js|css|wasm|tflite|woff2|tsv)$/.test(name) || name.startsWith('face-models/'))];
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
    configureServer(server) {
      server.middlewares.use((request, response, next) => {
        const path = request.url?.split('?')[0] ?? ''; const prefix = `${server.config.base}vision/`; const faces = `${server.config.base}face-models/`;
        const name = path.startsWith(prefix) ? path.slice(prefix.length) : path.startsWith(faces) ? path.slice(faces.length) : '';
        const file = path.startsWith(faces) ? faceAssets.get(name) : visionAssets.get(name);
        if (!file) return next();
        response.setHeader('Content-Type', name.endsWith('.js') ? 'text/javascript' : name.endsWith('.json') ? 'application/json' : name.endsWith('.wasm') ? 'application/wasm' : 'application/octet-stream');
        response.end(readFileSync(file));
      });
    },
    generateBundle() {
      const licenses = readFileSync(new URL('../assets/semantic/NOTICE.txt', import.meta.url), 'utf8') + '\n' + networkingLicenses() + '\n\nLeaflet\n' + readFileSync(new URL('./node_modules/leaflet/LICENSE', import.meta.url), 'utf8') + '\n\nMediaPipe Tasks Vision — Copyright 2022 The MediaPipe Authors; Apache-2.0.\n' + readFileSync(new URL('../LICENSE', import.meta.url), 'utf8');
      this.emitFile({ type: 'asset', fileName: 'third-party-licenses.txt', source: licenses });
      for (const [name, path] of visionAssets) this.emitFile({ type: 'asset', fileName: `vision/${name}`, source: readFileSync(path) });
      for (const [name, path] of faceAssets) this.emitFile({ type: 'asset', fileName: `face-models/${name}`, source: readFileSync(path) });
    },
  }, offlineShell()],
  build: { target: 'es2022', sourcemap: false },
});
