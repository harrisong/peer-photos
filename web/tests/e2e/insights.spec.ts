import { test, expect } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { hash, png } from './helpers.mjs';

test('local face detection and EXIF GPS indexing survive reload and render map coordinates', async ({ page }) => {
  test.setTimeout(90000);
  const errors: string[] = []; page.on('pageerror', error => errors.push(error.message));
  // Map rendering uses real Leaflet; tiles are a separate, replaceable basemap.
  await page.route('https://tile.openstreetmap.org/**', route => route.abort());
  await page.goto('/');
  const bytes = readFileSync(resolve('../protocol/fixtures/face-gps-rotated.jpg')); const id = hash(bytes);
  await page.locator('#import-photos').setInputFiles({ name: 'Face-and-location.jpg', mimeType: 'image/jpeg', buffer: bytes });
  await page.getByRole('button', { name: 'View Face-and-location.jpg' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await expect(page.getByLabel('Local image analysis')).toContainText(/[1-9]\d* faces? detected/, { timeout: 60000 });
  await expect(page.locator('.face-overlay rect').first()).toBeVisible();
  await page.getByRole('button', { name: /37\.77490, -122\.41940 · View map/ }).click();
  await expect(page.getByLabel('Photo locations map')).toBeVisible();
  await expect(page.getByRole('dialog', { name: 'Image GPS location' })).toContainText('37.77490, -122.41940');
  const stored = await page.evaluate(async id => {
    const db = await new Promise<IDBDatabase>(resolve => { const request = indexedDB.open('peerphotos-browser-v1'); request.onsuccess = () => resolve(request.result); });
    const tx = db.transaction(['state', 'originals']);
    const state = await new Promise<any>(resolve => { const request = tx.objectStore('state').get('catalog'); request.onsuccess = () => resolve(request.result); });
    const original = await new Promise<Blob>(resolve => { const request = tx.objectStore('originals').get(id); request.onsuccess = () => resolve(request.result); }); db.close();
    return { insights: state.photos[id].insights, hash: [...new Uint8Array(await crypto.subtle.digest('SHA-256', await original.arrayBuffer()))].map(byte => byte.toString(16).padStart(2, '0')).join('') };
  }, id);
  expect(stored.hash).toBe(id); expect(stored.insights.location.latitude).toBeCloseTo(37.7749, 5); expect(stored.insights.location.longitude).toBeCloseTo(-122.4194, 5);
  await page.reload(); await expect(page.getByRole('button', { name: 'Faces', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'People', exact: true }).click();
  // The face rectangle is available before background identity matching finishes.
  await expect(page.locator('.person-card').first()).toBeVisible({ timeout: 60000 });
  await page.getByRole('button', { name: 'Places', exact: true }).click();
  await page.getByRole('button', { name: /37\.775, -122\.419/ }).click();
  await expect(page.getByLabel('Photo locations map')).toBeVisible();
  expect(errors).toEqual([]);
});

test('a local name for zero-degree coordinates persists, can be renamed, and can be removed', async ({ page }) => {
  await page.route('https://tile.openstreetmap.org/**', route => route.abort());
  await page.goto('/');
  await page.locator('#import-photos').setInputFiles({ name: 'Equator.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/zero-gps.jpg')) });
  await page.getByRole('button', { name: 'Places', exact: true }).click();
  await page.getByRole('button', { name: /0\.000, 0\.000/ }).click();
  await page.getByRole('button', { name: 'Name place', exact: true }).click();
  await page.getByLabel('Place name', { exact: true }).fill('Equator trip');
  await page.getByRole('button', { name: 'Save name' }).click();
  await expect(page.getByRole('heading', { name: 'Equator trip' })).toBeVisible();
  await page.getByRole('button', { name: 'Rename place', exact: true }).click();
  await page.getByLabel('Place name', { exact: true }).fill('Café Equator trip');
  await page.getByRole('button', { name: 'Save name' }).click();
  await page.getByRole('button', { name: 'Photos', exact: true }).click();
  const search = page.getByRole('textbox', { name: 'Search photos' });
  await search.fill('  PHOTO   trip cafe  ');
  await expect(page.getByRole('button', { name: 'View Equator.jpg' })).toBeVisible();
  await search.fill('video cafe');
  await expect(page.getByRole('heading', { name: 'No matching photos' })).toBeVisible();
  await page.reload();
  await page.getByRole('button', { name: 'Places', exact: true }).click();
  await page.getByRole('button', { name: /Equator trip/ }).click();
  for (const name of ['Ocean stop', '']) {
    await page.getByRole('button', { name: 'Rename place', exact: true }).click();
    await page.getByLabel('Place name', { exact: true }).fill(name);
    await page.getByRole('button', { name: 'Save name' }).click();
    await expect(page.getByRole('heading', { name: name || '0.000, 0.000' })).toBeVisible();
  }
});

test('zero-degree GPS coordinates are retained as real metadata', async ({ page }) => {
  await page.goto('/');
  await page.locator('#import-photos').setInputFiles({ name: 'Zero-coordinates.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/zero-gps.jpg')) });
  await page.getByRole('button', { name: 'View Zero-coordinates.jpg' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await expect(page.getByRole('button', { name: '0.00000, 0.00000 · View map' })).toBeVisible({ timeout: 60000 });
});

test('cached face detection, person grouping and GPS extraction work without internet', async ({ page, context }) => {
  test.setTimeout(90000);
  await page.goto('/'); await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  await page.reload(); await context.setOffline(true);
  await page.locator('#import-photos').setInputFiles({ name: 'Offline-face.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/face-gps.jpg')) });
  await page.getByRole('button', { name: 'View Offline-face.jpg' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await expect(page.getByLabel('Local image analysis')).toContainText(/[1-9]\d* faces? detected/, { timeout: 60000 });
  await expect(page.getByRole('button', { name: /37\.77490, -122\.41940 · View map/ })).toBeVisible();
  await expect(page.locator('.face-people-heading')).toContainText('Tap a face to name or correct it', { timeout: 60000 });
  await expect(page.getByRole('button', { name: /^Name face 1:/ })).toBeVisible();
  await expect(page.getByLabel('Local image analysis')).toContainText('Objects: person', { timeout: 60000 });
  await expect(page.getByLabel('Local image analysis')).toContainText('Near San Francisco');
  await page.getByRole('button', { name: 'Close dialog' }).click();
  await page.getByRole('textbox', { name: 'Search photos' }).fill('person francisco');
  await expect(page.getByRole('button', { name: 'View Offline-face.jpg' })).toBeVisible();
  await context.setOffline(false);
});

test('face analysis makes no third-party or analytics requests', async ({ page }) => {
  const external: string[] = [];
  page.on('request', request => { const url = new URL(request.url()); if (['http:', 'https:'].includes(url.protocol) && url.hostname !== '127.0.0.1') external.push(url.href); });
  await page.clock.install(); await page.goto('/');
  await page.locator('#import-photos').setInputFiles({ name: 'Local-analysis.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/face-gps.jpg')) });
  await page.getByRole('button', { name: 'View Local-analysis.jpg' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await expect(page.getByLabel('Local image analysis')).toContainText(/[1-9]\d* faces? detected/, { timeout: 60000 });
  await expect(page.locator('.face-people-heading')).toContainText('Tap a face to name or correct it', { timeout: 60000 });
  await page.clock.fastForward(61000);
  expect(external).toEqual([]);
});

test('map tile requests identify the site without leaking private URL data', async ({ page }) => {
  const requests: { url: string; referer?: string }[] = [];
  await page.route('https://tile.openstreetmap.org/**', async route => {
    requests.push({ url: route.request().url(), referer: route.request().headers()['referer'] });
    await route.fulfill({ contentType: 'image/png', body: png(1, 32, 32), headers: { 'Cache-Control': 'public, max-age=604800' } });
  });
  await page.goto('/?private-query=secret#private-fragment=secret');
  await page.locator('#import-photos').setInputFiles({ name: 'Map-policy.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/face-gps.jpg')) });
  await page.getByRole('button', { name: 'View Map-policy.jpg' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await page.getByRole('button', { name: /View map/ }).click();
  await expect.poll(() => requests.length).toBeGreaterThan(0);
  expect(requests.every(request => request.referer === 'http://127.0.0.1:4173/')).toBe(true);
  expect(requests.every(request => /^https:\/\/tile\.openstreetmap\.org\/\d+\/\d+\/\d+\.png$/.test(request.url))).toBe(true);
  await expect(page.locator('.leaflet-control-attribution')).toContainText('OpenStreetMap');
  await expect(page.getByRole('button', { name: 'Show all locations' })).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Close dialog' }).click();
  await page.getByRole('button', { name: 'Places', exact: true }).click();
  await expect(page.getByLabel('Photo locations map')).toHaveCount(0);
  const initialTiles = new Set(requests.map(request => request.url)); const initialCount = requests.length;
  await page.locator('#import-photos').setInputFiles({ name: 'Far-away.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/zero-gps.jpg')) });
  const farAway = page.getByRole('button', { name: /0\.000, 0\.000/ });
  await expect(farAway).toBeVisible({ timeout: 60000 });
  expect(requests.slice(initialCount).every(request => initialTiles.has(request.url))).toBe(true);
  await farAway.click();
  await expect.poll(() => requests.some(request => !initialTiles.has(request.url))).toBe(true);
  await page.getByRole('button', { name: 'Create album', exact: true }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel('Album name').fill('Trip');
  await dialog.getByRole('button', { name: 'Create album' }).click();
  await expect(page.getByRole('button', { name: 'View Far-away.jpg' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'View Map-policy.jpg' })).toHaveCount(0);
});
