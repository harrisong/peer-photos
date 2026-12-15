import { test, expect, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { startTrysteroFixture } from '../../../network/test-relay.mjs';
import { hash } from './helpers.mjs';

async function join(page: Page, invitation: string) {
  await page.goto('/'); await page.getByRole('button', { name: 'Join album', exact: true }).click();
  await page.getByLabel('Album invitation').fill(invitation);
  await page.getByRole('dialog').getByRole('button', { name: 'Join album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
}
async function originalHash(page: Page, id: string) {
  return page.evaluate(async id => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => { const request = indexedDB.open('peerphotos-browser-v1'); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
    const original = await new Promise<Blob | undefined>(resolve => { const request = db.transaction('originals').objectStore('originals').get(id); request.onsuccess = () => resolve(request.result); }); db.close();
    return original ? [...new Uint8Array(await crypto.subtle.digest('SHA-256', await original.arrayBuffer()))].map(byte => byte.toString(16).padStart(2, '0')).join('') : null;
  }, id);
}

for (const strategy of ['nostr', 'ws-relay'] as const) test(`Trystero ${strategy} discovers peers, transfers unchanged originals and propagates deletion`, async ({ browser }) => {
  test.setTimeout(120000);
  const relay = await startTrysteroFixture({ secure: true, nostr: strategy === 'nostr' });
  const contexts = await Promise.all([0, 1].map(() => browser.newContext({ ignoreHTTPSErrors: true })));
  const [a, b] = await Promise.all(contexts.map(context => context.newPage()));
  const bytes = readFileSync(resolve('../protocol/fixtures/face-gps.jpg')); const id = hash(bytes);
  const invitation = 'peerphotos://join?invite=' + Buffer.from(JSON.stringify({ version: 4, album: { id: `album-trystero-${strategy}`, title: 'Trystero shared story', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: 'a1'.repeat(32), trystero: { strategy, relayUrls: [relay.url], iceServers: [], forceRelay: false, localOnly: false } })).toString('base64url');
  try {
    await join(a!, invitation);
    const chooser = a!.waitForEvent('filechooser'); await a!.getByRole('button', { name: 'Add photos', exact: true }).click();
    await (await chooser).setFiles({ name: 'Trystero-original.jpg', mimeType: 'image/jpeg', buffer: bytes });
    await expect(a!.getByRole('button', { name: 'View Trystero-original.jpg' })).toBeVisible();
    await join(b!, invitation);
    await expect.poll(() => originalHash(b!, id), { timeout: 60000 }).toBe(id);
    await a!.getByRole('button', { name: 'View Trystero-original.jpg' }).click();
    await a!.getByRole('button', { name: 'Delete for everyone', exact: true }).click();
    await a!.getByRole('dialog', { name: 'Delete for everyone?' }).getByRole('button', { name: 'Delete for everyone', exact: true }).click();
    await expect.poll(() => originalHash(b!, id), { timeout: 60000 }).toBe(null);
    expect(JSON.stringify(relay.messages)).not.toContain('Trystero-original.jpg');
    expect(JSON.stringify(relay.messages)).not.toContain(id);
    expect(relay.messages.length).toBeGreaterThan(0);
  } finally { await Promise.allSettled(contexts.map(context => context.close())); await relay.close(); }
});
