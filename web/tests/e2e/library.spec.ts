import { storedHash } from './stored-original';
import { test, expect, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { hash, nativeFixture, png, startRelay } from './helpers.mjs';

async function importPhoto(page: Page, name: string, bytes: Buffer) {
  const chooser = page.waitForEvent('filechooser');
  await page.getByRole('button', { name: /^(Import photos|Add photos from device)$/ }).click();
  await (await chooser).setFiles({ name, mimeType: 'image/png', buffer: bytes });
  await expect(page.getByRole('button', { name: `View ${name}` })).toBeVisible();
}
async function join(page: Page, invitation: string) {
  await page.getByRole('button', { name: 'Join album', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Join a shared album' });
  await dialog.getByLabel('Album invitation').fill(invitation);
   await expect(dialog.getByRole('checkbox', { name: 'Sync automatically while open' })).toHaveCount(0);
  await dialog.getByRole('button', { name: 'Join album', exact: true }).click();
  await expect(dialog).not.toBeVisible();
}


test('sidebar adapts to width and remembers the icon-only preference', async ({ page }) => {
  await page.goto('/');
  await page.setViewportSize({ width: 960, height: 800 });
  const sidebar = page.locator('#library-sidebar');
  await expect(sidebar).toHaveCSS('width', '72px');
  await page.getByRole('button', { name: 'Expand sidebar' }).click();
  await expect(sidebar).not.toHaveCSS('width', '72px');
  await page.getByRole('button', { name: 'Collapse sidebar' }).click();
  await page.setViewportSize({ width: 1400, height: 900 });
  await page.reload();
  await expect(sidebar).toHaveCSS('width', '72px');
  await sidebar.getByRole('button', { name: 'Albums', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Shared albums' })).toBeVisible();
  await page.setViewportSize({ width: 390, height: 844 });
  await page.getByRole('button', { name: 'Open navigation' }).click();
  await expect(sidebar.getByText('Albums', { exact: true })).toBeVisible();
});

test('a metadata-free camera export appears on the day in its original filename', async ({ page }) => {
  await page.goto('/');
  await importPhoto(page, 'IMG_20180714_123045.png', png(81));
  await expect(page.locator('.date-group h2')).toContainText('July 14, 2018');
  await page.reload();
  await expect(page.locator('.date-group h2')).toContainText('July 14, 2018');
});

test('the photo viewport fills the screen beneath one toolbar until details are requested', async ({ page }) => {
  await page.goto('/');
  await importPhoto(page, 'Viewport.png', png(37));
  await page.getByRole('button', { name: 'View Viewport.png' }).click();
  for (const [width, height] of [[1400, 900], [390, 844], [844, 390]] as const) {
    await page.setViewportSize({ width, height });
    const area = await page.locator('.viewer-image-area').boundingBox();
    expect(area!.width).toBeGreaterThanOrEqual(width - 2);
    expect(area!.height).toBeGreaterThanOrEqual(height - 60);
    await expect(page.getByLabel('Local image analysis')).toHaveCount(0);
  }
  await page.getByRole('button', { name: 'Photo details' }).click();
  await expect(page.getByLabel('Capture date')).toBeVisible();
});

test('the Photos month scrollbar jumps across years and respects filtered results', async ({ page }) => {
  await page.setViewportSize({ width: 440, height: 560 });
  await page.goto('/');
  for (const [index, name] of ['IMG_20240115_090000.png', 'IMG_20220615_090000.png', 'IMG_20190115_090000.png'].entries()) {
    await importPhoto(page, name, png(index + 80));
  }
  const rail = page.getByRole('slider', { name: 'Scroll photos by month' });
  await expect(rail).toHaveAttribute('aria-valuetext', 'January 2024');
  const dial = page.getByRole('complementary', { name: 'Timeline navigation' });
  await expect(dial).toHaveCSS('opacity', '0');
  await page.mouse.wheel(0, 60);
  await expect(dial).toHaveCSS('opacity', '1');
  const bounds = (await rail.boundingBox())!;
  const before = await page.evaluate(() => window.scrollY);
  await page.mouse.move(bounds.x + bounds.width / 2, bounds.y + 4);
  await page.mouse.down();
  await page.mouse.move(bounds.x + bounds.width / 2, bounds.y + bounds.height - 4, { steps: 6 });
  await expect(rail).toHaveAttribute('aria-valuetext', 'January 2019');
  expect(await page.evaluate(() => window.scrollY)).toBe(before);
  await page.mouse.up();
  await expect(rail).toHaveAttribute('aria-valuetext', 'January 2019');
  await expect(page.getByRole('button', { name: 'View IMG_20190115_090000.png' })).toBeInViewport();
  await expect(dial).toHaveCSS('opacity', '0');
  await rail.press('Home');
  await expect(rail).toHaveAttribute('aria-valuetext', 'January 2024');
  await page.getByRole('textbox', { name: 'Search photos' }).fill('20220615');
  await expect(rail).toHaveCount(0);
});

test('Shift-click selects a visible range in the gallery and album picker', async ({ page }) => {
  await page.goto('/');
  await page.locator('#import-photos').setInputFiles([1, 2, 3, 4].map(day => ({ name: `IMG_2024050${day}_120000.png`, mimeType: 'image/png', buffer: png(day) })));
  const tiles = page.locator('.photo-open');
  await expect(tiles).toHaveCount(4);
  await tiles.nth(3).click({ modifiers: ['Shift'] });
  await tiles.nth(1).click({ modifiers: ['Shift'] });
  await expect(page.locator('.selection-bar strong')).toHaveText('3 selected');
  await expect(page.getByRole('dialog')).toHaveCount(0);
  await page.getByRole('button', { name: 'Albums', exact: true }).click();
  await page.getByRole('button', { name: 'New album' }).click();
  await page.getByLabel('Album name', { exact: true }).fill('Range');
  await page.getByRole('dialog').getByRole('button', { name: 'Create album' }).click();
  await page.getByRole('button', { name: 'Add photos from library' }).click();
  const picker = page.getByRole('dialog');
  await picker.locator('.photo-check').first().click();
  await picker.locator('.photo-open').nth(2).click({ modifiers: ['Shift'] });
  await picker.getByRole('button', { name: 'Add 3 photos' }).click();
  await expect(tiles).toHaveCount(3);
});

test('short timelines switch from days to timed photo stops even when timestamps tie', async ({ page }) => {
  await page.goto('/');
  const names = ['IMG_20240531_120000.jpg.png', 'IMG_20240601_103000-A.png', 'IMG_20240601_103000-B.png'];
  await page.locator('#import-photos').setInputFiles(names.map((name, i) => ({ name, mimeType: 'image/png', buffer: png(90 + i) })));
  await expect(page.locator('.photo-open')).toHaveCount(3);
  const days = page.getByRole('slider', { name: 'Scroll photos by day' });
  await expect(days).toHaveAttribute('max', '1');
  await days.focus(); await days.press('End');
  await expect(days).toHaveAttribute('aria-valuetext', 'May 31, 2024');
  await page.getByRole('textbox', { name: 'Search photos' }).fill('20240601');
  const photos = page.getByRole('slider', { name: 'Scroll photos by photo' });
  await expect(photos).toHaveAttribute('max', '1');
  await photos.focus(); await photos.press('End');
  await expect(photos).toHaveAttribute('aria-valuetext', /2\/2$/);
});

test('single-day dial tracks the first photo in the current grid row', async ({ page }) => {
  await page.setViewportSize({ width: 440, height: 420 });
  await page.goto('/');
  await page.locator('#import-photos').setInputFiles(Array.from({ length: 24 }, (_, i) => ({
    name: `IMG_20240601_103000-${i}.png`, mimeType: 'image/png', buffer: png(i + 40, 32, 32),
  })));
  const tiles = page.locator('.timeline .photo-tile');
  await expect(tiles).toHaveCount(24);
  const row = await tiles.evaluateAll(items => {
    const top = items[0]!.getBoundingClientRect().top;
    const first = items.findIndex(item => item.getBoundingClientRect().top > top + 1);
    items[first]!.scrollIntoView({ block: 'start' });
    return first;
  });
  await expect(page.getByRole('slider', { name: 'Scroll photos by photo' })).toHaveValue(String(row));
});

test('using arrow keys in a focused video does not navigate to another original', async ({ page }) => {
  await page.goto('/');
  const clip = Buffer.from(readFileSync(resolve('../protocol/fixtures/clip.mp4.base64'), 'utf8'), 'base64');
  await page.locator('#import-photos').setInputFiles([{ name: 'Clip.mp4', mimeType: 'video/mp4', buffer: clip }, { name: 'Other.png', mimeType: 'image/png', buffer: png(64) }]);
  await expect(page.getByRole('button', { name: 'View Other.png' })).toBeVisible();
  await page.getByRole('button', { name: 'View Clip.mp4' }).click();
  const dialog = page.getByRole('dialog', { name: 'Clip.mp4' });
  const key = await dialog.getByRole('button', { name: 'Next photo' }).count() ? 'ArrowRight' : 'ArrowLeft';
  await dialog.locator('video').press(key);
  await expect(dialog).toBeVisible();
});

test('Turkish photo search preserves dotted and dotless I when folding accents', async ({ browser }) => {
  const context = await browser.newContext({ locale: 'tr-TR' });
  try {
    const page = await context.newPage(); await page.goto('/');
    await importPhoto(page, 'İstanbul.png', png(56));
    await importPhoto(page, 'Isparta.png', png(57));
    const search = page.getByRole('textbox', { name: 'Search photos' });
    await search.fill('istanbul');
    await expect(page.getByRole('button', { name: 'View İstanbul.png' })).toBeVisible();
    await search.fill('ısparta');
    await expect(page.getByRole('button', { name: 'View Isparta.png' })).toBeVisible();
  } finally { await context.close(); }
});

test('editing a caption out of search results does not reopen the viewer on a later search', async ({ page }) => {
  await page.goto('/');
  await importPhoto(page, 'Caption.png', png(153, 48, 48));
  const tile = page.getByRole('button', { name: 'View Caption.png' });
  const search = page.getByRole('textbox', { name: 'Search photos' });
  async function editCaption(value: string) {
    await tile.click();
    await page.getByRole('button', { name: 'Photo details', exact: true }).click();
    await page.getByPlaceholder('A little more about this moment').fill(value);
    await page.getByRole('button', { name: 'Save caption' }).click();
  }
  await editCaption('Québec winter walk');
  await page.getByRole('button', { name: 'Close dialog' }).click();
  await search.fill('walk quebec');
  await editCaption('Spring picnic');
  await expect(page.getByRole('heading', { name: 'No matching photos' })).toBeVisible();
  await search.fill('picnic spring');
  await expect(tile).toBeVisible();
  await expect(page.getByRole('dialog')).toHaveCount(0);
});

test('local import, album persistence, favorites, search, and original download', async ({ page }) => {
  const errors: string[] = []; page.on('pageerror', error => errors.push(error.message));
  await page.goto('/');
  await expect(page.getByRole('heading', { name: 'Your photos' })).toBeVisible();
  const original = png(22); await importPhoto(page, 'Laptop-memory.png', original);
  await page.getByRole('button', { name: 'View Laptop-memory.png' }).click();
  await page.getByRole('button', { name: 'Favorite photo', exact: true }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await page.getByLabel('Capture date', { exact: true }).fill('2021-07-04');
  await expect(page.getByLabel('Capture date', { exact: true })).toHaveValue('2021-07-04');
  const download = page.waitForEvent('download'); await page.getByRole('button', { name: 'Download original', exact: true }).click();
  const downloaded = await download; expect(hash(readFileSync((await downloaded.path())!))).toBe(hash(original));
  await page.getByRole('button', { name: 'Close dialog' }).click();
  await page.getByRole('button', { name: 'Albums', exact: true }).click();
  await page.getByRole('button', { name: 'New album', exact: true }).click();
  await page.getByRole('dialog').getByLabel('Album name').fill('Laptop memories');
  await page.getByRole('dialog').getByRole('button', { name: 'Create album', exact: true }).click();
  await expect(page.getByRole('heading', { name: 'Laptop memories' })).toBeVisible();
  await expect(page.locator('.page-heading').getByRole('status')).toBeVisible();
  await page.getByRole('button', { name: 'All albums', exact: true }).click();
  const albumCard = page.getByRole('button', { name: /Laptop memories/ });
  await expect(albumCard.getByRole('status')).toBeVisible();
  await albumCard.click();
  await page.getByRole('button', { name: 'Add photos from library', exact: true }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Select Laptop-memory.png' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'Add 1 photos' }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
  await expect(page.getByRole('button', { name: 'View Laptop-memory.png' })).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Search this album' })).toHaveCount(0);
  await page.getByRole('button', { name: 'Search album', exact: true }).click();
  const albumSearch = page.getByRole('textbox', { name: 'Search this album' });
  await expect(albumSearch).toBeFocused();
  await albumSearch.fill('no such photo');
  await expect(page.getByRole('heading', { name: 'No matching photos' })).toBeVisible();
  await albumSearch.press('Escape');
  await expect(albumSearch).toHaveCount(0);
  await expect(page.getByRole('button', { name: 'View Laptop-memory.png' })).toBeVisible();
  await page.reload();
  await expect(page.getByRole('button', { name: 'View Laptop-memory.png' })).toBeVisible();
  await page.getByRole('button', { name: 'View Laptop-memory.png' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await expect(page.getByLabel('Capture date', { exact: true })).toHaveValue('2021-07-04');
  await page.getByRole('button', { name: 'Close dialog' }).click();
  await page.getByRole('button', { name: /^Favorites/ }).click();
  await expect(page.getByRole('button', { name: 'View Laptop-memory.png' })).toBeVisible();
  await page.getByRole('textbox', { name: 'Search photos' }).fill('Laptop memories');
  await expect(page.getByRole('button', { name: 'View Laptop-memory.png' })).toBeVisible();
  expect(await storedHash(page, hash(original))).toBe(hash(original));
  expect(errors).toEqual([]);
});

test('add more than fifty device photos directly to a shared album', async ({ page }) => {
  await page.goto('/');
  await page.getByRole('button', { name: 'Albums', exact: true }).click();
  await page.getByRole('button', { name: 'New album' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel('Album name').fill('Trip');
  await dialog.getByRole('button', { name: 'Create album' }).click();
  const chooser = page.waitForEvent('filechooser');
  await page.getByRole('button', { name: 'Add photos from device' }).click();
  await (await chooser).setFiles(Array.from({ length: 51 }, (_, i) => ({ name: `Trip-${i}.png`, mimeType: 'image/png', buffer: png(i + 1, 32, 32) })));
  await expect(page.getByRole('button', { name: /^View Trip-\d+\.png$/ })).toHaveCount(51);
});

test('the real Android WSS protocol exchanges originals with the browser', async ({ page }) => {
  const relay = await startRelay(); const fixture = nativeFixture(relay);
  const classpath = readFileSync(resolve('../core/build/browser-interop-classpath.txt'), 'utf8');
  let child: ReturnType<typeof spawn> | undefined;
  try {
    await page.goto('/');
    await join(page, fixture.invitation);
    const laptop = png(77); await importPhoto(page, 'Laptop-original.png', laptop);
    child = spawn('java', ['-cp', classpath, 'app.peerphotos.core.BrowserInteropPeer', fixture.path], { stdio: ['ignore', 'pipe', 'pipe'] });
    let output = ''; let failures = ''; child.stdout!.on('data', bytes => { output += bytes.toString(); }); child.stderr!.on('data', bytes => { failures += bytes.toString(); });
    const completed = once(child, 'exit');
    // Automatic rechecks can replace the brief completion status. The native
    // process and both committed hashes are the durable success criteria.
    const [code] = await completed; expect(code, `${output}\n${failures}`).toBe(0);
    const result = JSON.parse(readFileSync(fixture.output, 'utf8')) as { hashes: Record<string, string>; received: number };
    expect(result.hashes[hash(laptop)]).toBe(hash(laptop)); expect(result.received).toBe(1);
    expect(await storedHash(page, fixture.id)).toBe(fixture.id);
    await page.getByRole('button', { name: 'Photos', exact: true }).click();
    await expect(page.getByRole('button', { name: 'View Phone-original.png' })).toBeVisible();
    await page.reload();
    await expect(page.getByRole('button', { name: 'View Phone-original.png' })).toBeVisible();
    await expect(page.getByRole('button', { name: 'View Phone-original.png' }).locator('img')).toBeVisible();
  } finally { child?.kill(); await relay.close(); }
});

test('a hidden tab syncs during a scheduled window', async ({ browser }) => {
  const relay = await startRelay(); const fixture = nativeFixture(relay);
  const a = await browser.newContext({ ignoreHTTPSErrors: true }); const b = await browser.newContext({ ignoreHTTPSErrors: true });
  try {
    const hidden = await a.newPage(); const member = await b.newPage();
    await hidden.clock.install(); await hidden.goto('/'); await join(hidden, fixture.invitation);
    await hidden.evaluate(() => {
      Object.defineProperty(document, 'visibilityState', { configurable: true, value: 'hidden' });
      document.dispatchEvent(new Event('visibilitychange'));
    });
    await member.goto('/'); await join(member, fixture.invitation);
    const photo = png(5); await importPhoto(member, 'Background.png', photo);
    expect(await storedHash(hidden, hash(photo))).toBeNull();
    await hidden.clock.fastForward(60 * 60_000);
    await expect.poll(() => storedHash(hidden, hash(photo)), { timeout: 30000 }).toBe(hash(photo));
    await hidden.clock.fastForward(2 * 60_000);
    await expect(hidden.locator('.album-sync-note')).toContainText('Waiting for another device');
  } finally { await a.close(); await b.close(); await relay.close(); }
});

test('two browser libraries sync and reconnect without duplicating files', async ({ browser }) => {
  test.setTimeout(120_000);
  const relay = await startRelay(); const fixture = nativeFixture(relay);
  const a = await browser.newContext({ ignoreHTTPSErrors: true }); const b = await browser.newContext({ ignoreHTTPSErrors: true });
  const first = await a.newPage(); const second = await b.newPage();
  try {
    await first.goto('/'); await second.goto('/');
    await join(first, fixture.invitation); await join(second, fixture.invitation);
    const one = png(4); const two = png(5);
    await importPhoto(first, 'First.png', one); await importPhoto(second, 'Second.png', two);
    await expect.poll(() => storedHash(first, hash(two)), { timeout: 60000 }).toBe(hash(two));
    await expect.poll(() => storedHash(second, hash(one)), { timeout: 60000 }).toBe(hash(one));
    await expect(first.getByRole('status').filter({ hasText: 'Up to date' })).toBeVisible();
    await expect(second.getByRole('status').filter({ hasText: 'Up to date' })).toBeVisible();
    await expect(first.getByRole('status').filter({ hasText: 'Up to date' })).toContainText('0 sent · 0 received', { timeout: 45000 });
    expect(await storedHash(first, hash(two))).toBe(hash(two)); expect(await storedHash(second, hash(one))).toBe(hash(one));
  } finally { await a.close(); await b.close(); await relay.close(); }
});

test('installed app shell and saved originals remain usable offline', async ({ page, context }) => {
  await page.goto('/'); const original = png(99); await importPhoto(page, 'Offline.png', original);
  await page.evaluate(async () => { await navigator.serviceWorker.ready; });
  await page.reload();
  await context.setOffline(true);
  await page.reload();
  await expect(page.getByRole('heading', { name: 'Your photos' })).toBeVisible();
  await expect(page.getByRole('button', { name: 'View Offline.png' }).locator('img')).toBeVisible();
  expect(await storedHash(page, hash(original))).toBe(hash(original));
  await context.setOffline(false);
});

test('folder export preserves existing edits and skips identical exported originals', async ({ page }) => {
  await page.goto('/'); const original = png(46); await importPhoto(page, 'Landscape.png', original);
  const existingName = `Landscape-${hash(original).slice(0, 16)}.png`;
  await page.evaluate(name => {
    const files = new Map<string, File>([[name, new File([new Uint8Array([1, 2, 3])], name)]]);
    Object.defineProperty(window, 'testExportFiles', { value: files });
    Object.defineProperty(window, 'showDirectoryPicker', { configurable: true, value: async () => ({
      name: 'My photos',
      async getFileHandle(name: string, options?: { create?: boolean }) {
        if (!files.has(name)) {
          if (!options?.create) throw new DOMException('Not found', 'NotFoundError');
          files.set(name, new File([], name));
        }
        return {
          async getFile() { return files.get(name); },
          async createWritable() {
            let data: Blob;
            return { async write(value: Blob) { data = value; }, async close() { files.set(name, new File([data], name)); }, async abort() {} };
          },
        };
      },
    }) });
  }, existingName);
  await page.getByRole('button', { name: 'Laptop storage settings' }).click();
  for (let attempt = 0; attempt < 2; attempt++) {
    await page.getByRole('button', { name: 'Export originals to a folder', exact: true }).click();
    await expect(page.getByRole('status').filter({ hasText: 'Saved 1 originals to My photos' })).toBeVisible();
    await page.getByRole('button', { name: 'Dismiss message' }).click();
  }
  const exported = await page.evaluate(async () => {
    const files = (window as unknown as { testExportFiles: Map<string, File> }).testExportFiles;
    return Promise.all([...files].map(async ([name, file]) => ({ name, hash: Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', await file.arrayBuffer())), byte => byte.toString(16).padStart(2, '0')).join('') })));
  });
  expect(exported).toHaveLength(2);
  expect(exported.find(file => file.name === existingName)?.hash).toBe(hash(new Uint8Array([1, 2, 3])));
  expect(exported.find(file => file.name !== existingName)?.hash).toBe(hash(original));
});
