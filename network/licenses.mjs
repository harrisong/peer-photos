import { readFileSync } from 'node:fs';

export function networkingLicenses() {
  const files = [
    ['PeerPhotos — Apache-2.0', '../LICENSE'],
    ['Trystero and @trystero-p2p packages — MIT', './node_modules/trystero/LICENSE'],
    ['Noble secp256k1 — MIT', './node_modules/@noble/secp256k1/LICENSE'],
    ['MapLibre Native — BSD-2-Clause', '../licenses/maplibre-native.txt'],
  ];
  return files.map(([name, path]) => `${name}\n${readFileSync(new URL(path, import.meta.url), 'utf8')}`).join('\n\n');
}
