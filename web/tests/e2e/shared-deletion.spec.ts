import { test, expect, type Page } from '@playwright/test';
import { png, hash, startRelay, nativeFixture } from './helpers.mjs';

test.use({ actionTimeout: 10000 });

async function join(page: Page, invite: string) {
  await page.goto('/'); await page.getByRole('button', { name: 'Join album', exact: true }).click();
  await page.getByLabel('Album invitation').fill(invite);
  await page.getByRole('dialog').getByRole('button', { name: 'Join album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
}
async function stored(page: Page, id: string) {
  return page.evaluate(async id => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => { const open = indexedDB.open('peerphotos-browser-v1'); open.onsuccess = () => resolve(open.result); open.onerror = () => reject(open.error); });
    const result = await new Promise<boolean>((resolve, reject) => { const read = db.transaction('originals').objectStore('originals').get(id); read.onsuccess = () => resolve(!!read.result); read.onerror = () => reject(read.error); });
    db.close(); return result;
  }, id);
}
async function deleteEveryone(page: Page) {
  await page.getByRole('button', { name: 'View Shared.png' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await page.getByRole('button', { name: 'Delete for everyone', exact: true }).click();
  const dialog = page.getByRole('dialog', { name: 'Delete for everyone?' });
  await expect(dialog).toContainText('when they reconnect');
  await dialog.getByRole('button', { name: 'Delete for everyone', exact: true }).click();
  await expect(dialog).not.toBeVisible();
}
test('shared deletion reaches an offline browser via another member and preserves a second album', async ({ browser }) => {
  test.setTimeout(180000);
  const relay = await startRelay(); const invite = nativeFixture(relay).invitation;
  const contexts = await Promise.all([0, 1, 2].map(() => browser.newContext({ ignoreHTTPSErrors: true })));
  const [a, b, c] = await Promise.all(contexts.map(context => context.newPage()));
  const bytes = png(184); const id = hash(bytes);
  try {
    await join(a!, invite);
    const chooser = a!.waitForEvent('filechooser'); await a!.getByRole('button', { name: 'Add photos from device', exact: true }).click();
    await (await chooser).setFiles({ name: 'Shared.png', mimeType: 'image/png', buffer: bytes });
    await expect(a!.getByRole('button', { name: 'View Shared.png' })).toBeVisible();
    await join(b!, invite); await expect.poll(() => stored(b!, id), { timeout: 60000 }).toBe(true);
    await a!.goto('about:blank');
    await join(c!, invite); await expect.poll(() => stored(c!, id), { timeout: 60000 }).toBe(true);
    // A later offline re-add must lose to the permanent purge.
    for (let i = 0; i < 3; i++) {
      await c!.getByRole('button', { name: 'Add photos from library', exact: true }).click();
      await c!.getByRole('dialog').getByRole('button', { name: 'Select Shared.png' }).click();
      await c!.getByRole('dialog').getByRole('button', { name: 'Add 1 photos' }).click();
    }
    await c!.goto('about:blank');
    await b!.getByRole('button', { name: /^Albums\b/ }).click();
    await b!.getByRole('button', { name: 'New album', exact: true }).click();
    await b!.getByRole('dialog').getByLabel('Album name').fill('Keep in another album');
    await b!.getByRole('dialog').getByRole('button', { name: 'Create album', exact: true }).click();
    await b!.getByRole('button', { name: 'Add photos from library', exact: true }).click();
    await b!.getByRole('dialog').getByRole('button', { name: 'Select Shared.png' }).click();
    await b!.getByRole('dialog').getByRole('button', { name: 'Add 1 photos' }).click();
    await join(a!, invite); await deleteEveryone(a!);
    await expect.poll(() => stored(a!, id)).toBe(false);
    // Give B the deletion, then take A away to require transitive propagation.
    await expect.poll(() => b!.evaluate(async () => {
      const db = await new Promise<IDBDatabase>(resolve => { const open = indexedDB.open('peerphotos-browser-v1'); open.onsuccess = () => resolve(open.result); });
      const state = await new Promise<any>(resolve => { const read = db.transaction('state').objectStore('state').get('catalog'); read.onsuccess = () => resolve(read.result); }); db.close();
      return Object.values(state.albums['album-fixture-0001'].state.entries).some((entry: any) => entry.purged);
    }), { timeout: 60000 }).toBe(true);
    expect(await stored(b!, id)).toBe(true); await a!.goto('about:blank');
    await c!.goto('/'); await expect.poll(() => stored(c!, id), { timeout: 60000 }).toBe(false);
    await c!.reload(); expect(await stored(c!, id)).toBe(false);
    await deleteEveryone(b!); expect(await stored(b!, id)).toBe(false);
  } finally { await Promise.allSettled(contexts.map(context => context.close())); await relay.close(); }
});
