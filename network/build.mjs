import { build } from 'esbuild';
import { copyFile, mkdir, writeFile } from 'node:fs/promises';
import { networkingLicenses } from './licenses.mjs';
await mkdir(new URL('./dist', import.meta.url), { recursive: true });
await build({ entryPoints: ['src/native.ts'], bundle: true, minify: true, format: 'iife', target: ['es2022'], outfile: 'dist/trystero.js', legalComments: 'linked' });
await writeFile('dist/index.html', '<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"></head><body><script src="trystero.js"></script></body></html>');
await writeFile('dist/third-party-licenses.txt', networkingLicenses());
await mkdir('dist/face-models', { recursive: true });
for (const model of ['face_landmark_68_tiny_model', 'face_recognition_model']) {
  for (const name of [`${model}.bin`, `${model}-weights_manifest.json`]) await copyFile(`node_modules/@vladmandic/face-api/model/${name}`, `dist/face-models/${name}`);
}
