import { readFileSync } from 'node:fs';

export function networkingLicenses() {
  const files = [
    ['PeerPhotos — Apache-2.0', '../LICENSE'],
    ['Trystero and @trystero-p2p packages — MIT', './node_modules/trystero/LICENSE'],
    ['Noble secp256k1 — MIT', './node_modules/@noble/secp256k1/LICENSE'],
    ['MapLibre Native — BSD-2-Clause', '../licenses/maplibre-native.txt'],
    ['FaceAPI / face-api.js — MIT', './node_modules/@vladmandic/face-api/LICENSE'],
    ['Original face-api.js — MIT', '../licenses/face-api-original.txt'],
    ['TensorFlow.js (bundled in FaceAPI) — Copyright Google LLC, Apache-2.0', '../LICENSE'],
  ];
  return files.map(([name, path]) => `${name}\n${readFileSync(new URL(path, import.meta.url), 'utf8')}`).join('\n\n');
}
