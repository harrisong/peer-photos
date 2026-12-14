import { test, expect, type Page } from '@playwright/test';
import { png, hash } from './helpers.mjs';
import { publishableKey, startManagedFixture } from './managed-helper.mjs';

async function join(page: Page, link: string) {
  await page.goto('/'); await page.getByRole('button', { name: 'Join album', exact: true }).click();
  await page.getByLabel('Album invitation').fill(link); await page.getByRole('dialog').getByRole('button', { name: 'Join album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
}
async function add(page: Page, name: string, bytes: Buffer) {
  const chooser = page.waitForEvent('filechooser'); await page.getByRole('button', { name: 'Add photos', exact: true }).click();
  await (await chooser).setFiles({ name, mimeType: 'image/png', buffer: bytes }); await expect(page.getByRole('button', { name: `View ${name}` })).toBeVisible();
}
for (const forceRelay of [false, true]) test(`managed WebRTC transfers originals using ${forceRelay ? 'real TURN relay' : 'direct ICE path'}`, async ({ browser }) => {
  const fixture = await startManagedFixture();
  const a = await browser.newContext({ ignoreHTTPSErrors: true }); const b = await browser.newContext({ ignoreHTTPSErrors: true });
  const one = await a.newPage(); const two = await b.newPage();
  const body = { version: 2, album: { id: 'managed-album-0001', title: 'Managed album', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '00'.repeat(31) + '01', webrtc: { publishableKey, signalingUrl: fixture.url, channelPrefix: 'peerphotos-', forceRelay, iceServers: forceRelay ? fixture.servers : [] } };
  const invitation = 'peerphotos://join?invite=' + Buffer.from(JSON.stringify(body)).toString('base64url');
  try {
    await join(one, invitation); await join(two, invitation);
    const first = png(14); const second = png(25);
    await add(one, 'Managed-first.png', first); await add(two, 'Managed-second.png', second);
    await one.getByRole('button', { name: 'Sync album', exact: true }).click(); await two.getByRole('button', { name: 'Sync album', exact: true }).click();
    await one.getByRole('button', { name: 'Sync now', exact: true }).click();
    await expect(one.getByRole('status').filter({ hasText: 'Waiting for an album member on Metered' })).toBeVisible();
    await two.getByRole('button', { name: 'Sync now', exact: true }).click();
    for (const page of [one, two]) {
      const status = page.getByRole('status').filter({ hasText: 'Up to date with My laptop' });
      await expect(status).toBeVisible({ timeout: 45_000 }); await expect(status).toContainText(forceRelay ? 'TURN relay' : 'Direct WebRTC');
      await expect(status).toContainText('1 sent · 1 received');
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
  await page.goto('/'); await page.getByRole('button', { name: 'Albums', exact: true }).click(); await page.getByRole('button', { name: 'New album' }).click();
  await page.getByLabel('Album name', { exact: true }).fill('Connection settings'); await page.getByRole('dialog').getByRole('button', { name: 'Create album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible(); await page.getByRole('button', { name: 'Sync album' }).click();
  await page.getByRole('button', { name: 'Set up', exact: true }).click();
  const dialog = page.getByRole('dialog'); await dialog.getByLabel('Metered signaling publishable key').fill(publishableKey);
  await dialog.getByRole('combobox', { name: 'TURN configuration', exact: true }).selectOption('fields');
  await dialog.getByLabel('TURN / STUN URLs').fill('stun:stun.example.com:3478\nturn:turn.example.com:3478');
  await dialog.getByLabel('TURN username', { exact: true }).fill('my-username'); await dialog.getByLabel('TURN credential (password)').fill('my-password');
  await dialog.getByRole('button', { name: 'Save connection settings' }).click(); await expect(dialog).not.toBeVisible();
  await page.getByRole('button', { name: 'Share invitation', exact: true }).click();
  const link = await page.getByRole('dialog').getByRole('textbox', { name: 'Invitation link', exact: true }).inputValue();
  const code = new URL(link).searchParams.get('invite')!; const invitation = JSON.parse(Buffer.from(code, 'base64url').toString());
  expect(invitation.version).toBe(2); expect(invitation.webrtc.iceServers[0].username).toBe('my-username'); expect(invitation.webrtc.iceServers[0].credential).toBe('my-password');
});

test('cancelling during screen wake-up prevents a managed connection from starting', async ({ page }) => {
  await page.addInitScript(() => {
    Object.defineProperty(navigator, 'wakeLock', { value: { request: () => new Promise(resolve => {
      Object.assign(window, { releaseTestWakeRequest: () => resolve({ release: async () => {} }) });
    }) } });
  });
  let sockets = 0; page.on('websocket', socket => { if (new URL(socket.url()).pathname === '/v1') sockets++; });
  const body = { version: 2, album: { id: 'managed-cancel-0001', title: 'Cancel sync', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '00'.repeat(31) + '01', webrtc: { publishableKey, signalingUrl: 'wss://127.0.0.1:9/v1' } };
  await join(page, 'peerphotos://join?invite=' + Buffer.from(JSON.stringify(body)).toString('base64url'));
  await page.getByRole('button', { name: 'Sync album', exact: true }).click();
  await page.getByRole('button', { name: 'Sync now', exact: true }).click();
  await page.waitForFunction(() => 'releaseTestWakeRequest' in window);
  await page.getByRole('button', { name: 'Cancel sync', exact: true }).click();
  await page.evaluate(() => (window as unknown as { releaseTestWakeRequest(): void }).releaseTestWakeRequest());
  await expect(page.getByRole('status').filter({ hasText: 'Sync cancelled. Completed photos are saved.' })).toBeVisible();
  expect(sockets).toBe(0);
});
