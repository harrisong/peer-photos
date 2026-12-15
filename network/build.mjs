import { build } from 'esbuild';
import { mkdir, writeFile } from 'node:fs/promises';
import { networkingLicenses } from './licenses.mjs';
await mkdir(new URL('./dist', import.meta.url), { recursive: true });
await build({ entryPoints: ['src/native.ts'], bundle: true, minify: true, format: 'iife', target: ['es2022'], outfile: 'dist/trystero.js', legalComments: 'linked' });
await writeFile('dist/index.html', '<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width"></head><body><script src="trystero.js"></script></body></html>');
await writeFile('dist/third-party-licenses.txt', networkingLicenses());
