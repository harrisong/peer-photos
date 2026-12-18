import { test, expect, type Page } from '@playwright/test';
import { png, hash } from './helpers.mjs';
import { publishableKey, startManagedFixture } from './managed-helper.mjs';

async function join(page: Page, link: string) {
  await page.goto('/'); await page.getByRole('button', { name: 'Join album', exact: true }).click();
  await page.getByLabel('Album invitation').fill(link);
  await expect(page.getByRole('dialog').getByRole('checkbox', { name: 'Sync automatically while open' })).toHaveCount(0);
  await page.getByRole('dialog').getByRole('button', { name: 'Join album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
  await expect(page.getByRole('checkbox', { name: 'Sync automatically while open' })).toHaveCount(0);
}
async function add(page: Page, name: string, bytes: Buffer) {
  const chooser = page.waitForEvent('filechooser'); await page.getByRole('button', { name: 'Add photos', exact: true }).click();
  await (await chooser).setFiles({ name, mimeType: 'image/png', buffer: bytes }); await expect(page.getByRole('button', { name: `View ${name}` })).toBeVisible();
}
for (const forceRelay of [false, true]) test(`managed WebRTC transfers originals using ${forceRelay ? 'real TURN relay' : 'direct ICE path'}`, async ({ browser }) => {
  test.setTimeout(120_000);
  const fixture = await startManagedFixture();
  const a = await browser.newContext({ ignoreHTTPSErrors: true }); const b = await browser.newContext({ ignoreHTTPSErrors: true });
  const one = await a.newPage(); const two = await b.newPage();
  const body = { version: 2, album: { id: 'managed-album-0001', title: 'Managed album', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '00'.repeat(31) + '01', webrtc: { publishableKey, signalingUrl: fixture.url, channelPrefix: 'peerphotos-', forceRelay, iceServers: forceRelay ? fixture.servers : [] } };
  const invitation = 'peerphotos://join?invite=' + Buffer.from(JSON.stringify(body)).toString('base64url');
  try {
    const first = png(14); const second = png(25);
    await join(one, invitation); await add(one, 'Managed-first.png', first);
    await join(two, invitation); await add(two, 'Managed-second.png', second);
    await expect(one.getByRole('button', { name: 'View Managed-second.png' })).toBeVisible({ timeout: 60000 });
    await expect(two.getByRole('button', { name: 'View Managed-first.png' })).toBeVisible({ timeout: 60000 });
    await one.getByRole('button', { name: 'Sync devices', exact: true }).click(); await two.getByRole('button', { name: 'Sync devices', exact: true }).click();
    for (const page of [one, two]) {
      const status = page.getByRole('status').filter({ hasText: 'Up to date with My laptop' });
      await expect(status).toBeVisible({ timeout: 45_000 }); await expect(status).not.toContainText(/TURN relay|Direct WebRTC/);
      await page.getByRole('button', { name: 'Photos', exact: true }).click();
    }
    await one.getByRole('button', { name: 'View Managed-second.png' }).click();
    const download = one.waitForEvent('download'); await one.getByRole('button', { name: 'Download original' }).click();
    const path = await (await download).path(); const fs = await import('node:fs'); expect(hash(fs.readFileSync(path!))).toBe(hash(second));
    expect(fixture.messages.filter(message => ['publish', 'send'].includes(message.type)).every(message => ['hello','offer','answer','ice','busy'].includes(message.data?.kind ?? ''))).toBe(true);
    expect(JSON.stringify(fixture.messages)).not.toContain('Managed-first.png');
    expect(JSON.stringify(fixture.messages)).not.toContain('Managed-second.png');
    if (forceRelay) expect(JSON.stringify(fixture.messages)).toContain('typ relay');
  } finally { await a.close(); await b.close(); await fixture.close(); }
});

test('managed settings accept the provider URLs username and credential fields', async ({ page }) => {
  const fixture = await startManagedFixture({ useTurn: false });
  try {
  await page.goto('/'); await page.getByRole('button', { name: 'Albums', exact: true }).click(); await page.getByRole('button', { name: 'New album' }).click();
  await page.getByLabel('Album name', { exact: true }).fill('Connection settings'); await page.getByRole('dialog').getByRole('button', { name: 'Create album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible(); await page.getByRole('button', { name: 'Sync devices' }).click();
   await page.getByRole('button', { name: 'Connection settings', exact: true }).click();
   const dialog = page.getByRole('dialog'); await dialog.getByLabel('Connection method').selectOption('managed'); await dialog.getByLabel('Metered signaling publishable key').fill(publishableKey);
  await dialog.getByRole('combobox', { name: 'TURN configuration', exact: true }).selectOption('fields');
  await dialog.getByLabel('TURN / STUN URLs').fill('stun:stun.example.com:3478\nturn:turn.example.com:3478');
  await dialog.getByLabel('TURN username', { exact: true }).fill('my-username'); await dialog.getByLabel('TURN credential (password)').fill('my-password');
  await dialog.getByText('Advanced connection options').click(); await dialog.getByLabel('Signaling server', { exact: true }).fill(fixture.url);
  await dialog.getByRole('button', { name: 'Save connection settings' }).click(); await expect(dialog).not.toBeVisible();
  await page.getByRole('button', { name: 'Share invitation', exact: true }).click();
  const link = await page.getByRole('dialog').getByRole('textbox', { name: 'Invitation link', exact: true }).inputValue();
  const code = new URLSearchParams(new URL(link).hash.slice(1)).get('invite')!; const invitation = JSON.parse(Buffer.from(code, 'base64url').toString());
  expect(invitation.version).toBe(2); expect(invitation.webrtc.iceServers[0].username).toBe('my-username'); expect(invitation.webrtc.iceServers[0].credential).toBe('my-password');
  expect(new URL(link).protocol).toBe('https:');
  await page.getByRole('button', { name: 'Show QR code' }).click(); await expect(page.getByAltText('Album invitation QR code')).toBeVisible();
  await page.getByRole('button', { name: 'Done', exact: true }).click();
  await page.getByRole('button', { name: /^Albums\b/ }).click(); await page.getByRole('button', { name: 'New album' }).click();
  await page.getByLabel('Album name', { exact: true }).fill('Reuses connection'); await page.getByRole('dialog').getByRole('button', { name: 'Create album', exact: true }).click();
  await page.getByRole('button', { name: 'Add people', exact: true }).click();
  const inherited = await page.getByRole('dialog').getByRole('textbox', { name: 'Invitation link' }).inputValue();
  const inheritedCode = new URLSearchParams(new URL(inherited).hash.slice(1)).get('invite')!;
  expect(JSON.parse(Buffer.from(inheritedCode, 'base64url').toString()).webrtc).toEqual(invitation.webrtc);
  } finally { await fixture.close(); }
});

test('automatic sync ignores legacy pause preferences and follows new photos across peers', async ({ browser }) => {
  test.setTimeout(180_000);
  const fixture = await startManagedFixture();
  const a = await browser.newContext(); const b = await browser.newContext(); const c = await browser.newContext();
  const one = await a.newPage(); const two = await b.newPage();
  await two.addInitScript(() => { Object.defineProperty(window, 'showDirectoryPicker', { configurable: true, value: async () => (await navigator.storage.getDirectory()).getDirectoryHandle('Received-photos', { create: true }) }); });
  const invitation = (id: string) => 'peerphotos://join?invite=' + Buffer.from(JSON.stringify({ version: 2, album: { id, title: id, description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '00'.repeat(31) + '01', webrtc: { publishableKey, signalingUrl: fixture.url, forceRelay: true, iceServers: fixture.servers } })).toString('base64url');
  try {
    await join(one, invitation('automatic-album-001'));
    const original = png(88); await add(one, 'Automatic.png', original);
    await two.goto('/'); await two.getByRole('button', { name: 'Laptop storage settings' }).click();
    await two.getByRole('button', { name: 'Choose Pictures or another folder' }).click();
    await expect(two.getByRole('status').filter({ hasText: 'Folder up to date' })).toBeVisible();
    // The owner is already listening; the invited device only joins the album.
    await join(two, invitation('automatic-album-001'));
    await expect(two.getByRole('button', { name: 'View Automatic.png' })).toBeVisible({ timeout: 45000 });
    await expect.poll(() => two.evaluate(async name => {
      try { const directory = await (await navigator.storage.getDirectory()).getDirectoryHandle('Received-photos'); const file = await (await directory.getFileHandle(name)).getFile(); return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', await file.arrayBuffer())), byte => byte.toString(16).padStart(2, '0')).join(''); } catch { return ''; }
    }, `Automatic-${hash(original).slice(0, 16)}.png`)).toBe(hash(original));
    await expect(one.getByRole('status').filter({ hasText: 'Up to date' }).first()).toBeVisible();
    await two.evaluate(async () => {
      const db = await new Promise<IDBDatabase>((resolve, reject) => { const request = indexedDB.open('peerphotos-browser-v1'); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
      await new Promise<void>((resolve, reject) => {
        const tx = db.transaction('state', 'readwrite'); const request = tx.objectStore('state').get('catalog');
        request.onsuccess = () => { const catalog = request.result; catalog.albums['automatic-album-001'].autoSync = false; tx.objectStore('state').put(catalog, 'catalog'); };
        tx.oncomplete = () => resolve(); tx.onabort = () => reject(tx.error);
      }); db.close();
    });
    await two.reload();
    await expect(two.getByRole('checkbox', { name: 'Sync automatically while open' })).toHaveCount(0);
    await add(one, 'Later.png', png(89));
    await expect(two.getByRole('button', { name: 'View Later.png' })).toBeVisible({ timeout: 45000 });
    await two.getByRole('button', { name: 'View Automatic.png' }).click();
    const download = two.waitForEvent('download'); await two.getByRole('button', { name: 'Download original' }).click();
    const fs = await import('node:fs'); expect(hash(fs.readFileSync((await (await download).path())!))).toBe(hash(original));
    expect(JSON.stringify(fixture.messages)).toContain('typ relay');
    await two.getByRole('button', { name: 'Close dialog' }).click();
    // Another album must also rendezvous; it cannot be stuck behind an idle album.
    await join(one, invitation('automatic-album-002')); await add(one, 'Other-album.png', png(90));
    await join(two, invitation('automatic-album-002'));
    await expect(two.getByRole('button', { name: 'View Other-album.png' })).toBeVisible({ timeout: 45000 });
    const third = await c.newPage(); await join(third, invitation('automatic-album-001'));
    await expect(third.getByRole('button', { name: 'View Automatic.png' })).toBeVisible({ timeout: 60000 });
    await expect(third.getByRole('button', { name: 'View Later.png' })).toBeVisible({ timeout: 60000 });
  } finally { await a.close(); await b.close(); await c.close(); await fixture.close(); }
});

test('cancelling a transfer does not disable automatic retries', async ({ browser }) => {
  test.setTimeout(90000);
  const fixture = await startManagedFixture({ useTurn: false });
  const a = await browser.newContext(); const b = await browser.newContext();
  const page = await a.newPage(); const other = await b.newPage();
  await page.addInitScript(() => {
    let requests = 0;
    Object.defineProperty(navigator, 'wakeLock', { value: { request: () => ++requests > 1 ? Promise.resolve({ release: async () => {} }) : new Promise(resolve => {
      Object.assign(window, { releaseTestWakeRequest: () => resolve({ release: async () => {} }) });
    }) } });
  });
  const body = { version: 2, album: { id: 'managed-cancel-0001', title: 'Cancel sync', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '00'.repeat(31) + '01', webrtc: { publishableKey, signalingUrl: fixture.url, iceServers: fixture.servers } };
  const invitation = 'peerphotos://join?invite=' + Buffer.from(JSON.stringify(body)).toString('base64url');
  try {
  await join(page, invitation); await add(page, 'After-cancel.png', png(144)); await join(other, invitation);
  await page.getByRole('button', { name: 'Sync devices', exact: true }).click();
  await page.waitForFunction(() => 'releaseTestWakeRequest' in window);
  await page.getByRole('button', { name: 'Cancel sync', exact: true }).click();
  await page.evaluate(() => (window as unknown as { releaseTestWakeRequest(): void }).releaseTestWakeRequest());
  await expect(page.getByRole('status').filter({ hasText: 'Sync cancelled. Completed photos are saved.' })).toBeVisible();
  await expect(other.getByRole('button', { name: 'View After-cancel.png' })).toBeVisible({ timeout: 60000 });
  } finally { await a.close(); await b.close(); await fixture.close(); }
});
