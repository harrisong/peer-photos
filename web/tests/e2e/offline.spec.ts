import { test, expect, type BrowserContext, type Page } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { spawn } from 'node:child_process';
import { hash, png } from './helpers.mjs';

async function offlineApp(context: BrowserContext) {
  if (context.browser()?.browserType().name() === 'chromium') await context.grantPermissions(['local-network-access'], { origin: 'https://peerphotos.test' });
  const external: string[] = [];
  await context.route('**/*', async route => {
    const url = new URL(route.request().url());
    if (url.protocol === 'blob:' && url.origin === 'https://peerphotos.test') return route.continue();
    if (url.hostname !== 'peerphotos.test') { external.push(url.href); return route.abort(); }
    const path = url.pathname === '/' ? 'index.html' : url.pathname.slice(1);
    try { await route.fulfill({ body: readFileSync(resolve('dist', path)), contentType: path.endsWith('.wasm') ? 'application/wasm' : path.endsWith('.tflite') ? 'application/octet-stream' : path.endsWith('.js') ? 'text/javascript' : path.endsWith('.css') ? 'text/css' : path.endsWith('.svg') ? 'image/svg+xml' : path.endsWith('.json') || path.endsWith('.webmanifest') ? 'application/json' : 'text/html' }); }
    catch { await route.fulfill({ status: 404, body: '' }); }
  });
  // Public signaling is unavailable; the local ws:// connection uses the real
  // browser network stack, including its secure-context/LAN permission checks.
  await context.routeWebSocket(/^wss:/, socket => { external.push(socket.url()); socket.close(); });
  await context.addInitScript(() => {
    const Original = RTCPeerConnection;
    Object.defineProperty(window, 'rtcConfigurations', { value: [] });
    window.RTCPeerConnection = class extends Original {
      constructor(config?: RTCConfiguration) { super(config); (window as unknown as { rtcConfigurations: RTCConfiguration[] }).rtcConfigurations.push(config ?? {}); }
    };
  });
  return external;
}
async function join(page: Page, invitation: string) {
  await page.goto('https://peerphotos.test/'); await page.getByRole('button', { name: 'Join album', exact: true }).click();
  await page.getByLabel('Album invitation').fill(invitation); await page.getByRole('dialog').getByRole('button', { name: 'Join album', exact: true }).click();
  await expect(page.getByRole('dialog')).not.toBeVisible();
}
test('offline LAN uses Android signaling with no provider or ICE servers, transfers video, and deletes only the local album', async ({ browser, browserName }) => {
  test.skip(browserName !== 'chromium', 'HTTPS-to-local-WS transfer requires a browser supporting the local-network permission.');
  test.setTimeout(120000);
  const classpath = readFileSync(resolve('../core/build/browser-interop-classpath.txt'), 'utf8');
  const child = spawn('java', ['-cp', classpath, 'app.peerphotos.core.LocalSignalingFixture'], { stdio: ['ignore', 'pipe', 'pipe'] });
  const contexts: BrowserContext[] = [];
  try {
    let output = ''; let errors = ''; child.stderr.on('data', data => { errors += data; });
    const url = await new Promise<string>((resolve, reject) => {
      const timeout = setTimeout(() => reject(new Error(`Local signaling did not start: ${errors}`)), 15000);
      child.on('exit', code => { clearTimeout(timeout); reject(new Error(`Local signaling exited ${code}: ${errors}`)); });
      child.stdout.on('data', bytes => { output += bytes; const match = output.match(/READY (ws:\/\/[^\s]+)/); if (match) { clearTimeout(timeout); resolve(match[1]!); } });
    });
    const a = await browser.newContext({ serviceWorkers: 'block' }); contexts.push(a);
    const b = await browser.newContext({ serviceWorkers: 'block' }); contexts.push(b);
    const blockedA = await offlineApp(a); const blockedB = await offlineApp(b);
    const one = await a.newPage(); const two = await b.newPage();
    const sockets: string[] = []; one.on('websocket', socket => sockets.push(socket.url())); two.on('websocket', socket => sockets.push(socket.url()));
    const invitation = 'peerphotos://join?invite=' + Buffer.from(JSON.stringify({ version: 3, album: { id: 'offline-album-001', title: 'Offline group', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '00'.repeat(31) + '01', webrtc: { publishableKey: '', signalingUrl: url, localOnly: true } })).toString('base64url');
    await join(one, invitation);
    const clip = Buffer.from(readFileSync(resolve('../protocol/fixtures/clip.mp4.base64'), 'utf8'), 'base64'); const photo = png(146);
    const chooser = one.waitForEvent('filechooser'); await one.getByRole('button', { name: 'Add photos from device', exact: true }).click();
    await (await chooser).setFiles([{ name: 'Clip.mp4', mimeType: 'video/mp4', buffer: clip }, { name: 'Local.png', mimeType: 'image/png', buffer: photo }]);
    await expect(one.getByRole('button', { name: 'View Clip.mp4' })).toBeVisible(); await expect(one.getByRole('button', { name: 'View Local.png' })).toBeVisible();
    await two.addInitScript(() => {
      const put = IDBObjectStore.prototype.put;
      IDBObjectStore.prototype.put = function(value, key) {
        if (this.name === 'originals' && !sessionStorage.getItem('qa-space-freed')) throw new DOMException('Disk full', 'QuotaExceededError');
        return put.call(this, value, key);
      };
    });
    await join(two, invitation);
    await expect(two.getByRole('status').filter({ hasText: 'Browser storage is full' })).toBeVisible({ timeout: 30000 });
    await two.evaluate(() => sessionStorage.setItem('qa-space-freed', '1'));
    await expect(two.getByRole('button', { name: 'View Clip.mp4' })).toBeVisible({ timeout: 60000 }); await expect(two.getByRole('button', { name: 'View Local.png' })).toBeVisible();
    await two.getByRole('button', { name: 'View Clip.mp4' }).click();
    await expect.poll(() => two.locator('video').evaluate(video => (video as HTMLVideoElement).readyState)).toBeGreaterThanOrEqual(2);
    await expect(two.locator('video')).toHaveJSProperty('videoWidth', 32);
    const downloaded = two.waitForEvent('download'); await two.getByRole('button', { name: 'Download original' }).click();
    const download = await downloaded; expect(download.suggestedFilename()).toMatch(/\.mp4$/); expect(hash(readFileSync((await download.path())!))).toBe(hash(clip));
    await two.getByRole('button', { name: 'Close dialog' }).click();
    await two.getByRole('button', { name: 'Delete album', exact: true }).click(); await two.getByRole('dialog').getByRole('button', { name: 'Delete album', exact: true }).click();
    await expect(two.getByRole('heading', { name: 'Shared albums' })).toBeVisible();
    await two.getByRole('button', { name: 'Photos', exact: true }).click(); await expect(two.getByRole('button', { name: 'View Clip.mp4' })).toBeVisible();
    await expect(one.getByRole('heading', { name: 'Offline group' })).toBeVisible();
    const configs = await one.evaluate(() => (window as unknown as { rtcConfigurations: RTCConfiguration[] }).rtcConfigurations);
    expect(configs.length).toBeGreaterThan(0); expect(configs.every(config => config.iceServers?.length === 0 && config.iceTransportPolicy === 'all')).toBe(true);
    expect(sockets.length).toBeGreaterThanOrEqual(2); expect(sockets.every(socket => socket === url)).toBe(true);
    expect(blockedA).toEqual([]); expect(blockedB).toEqual([]);
  } finally { child.kill(); await Promise.allSettled(contexts.map(context => context.close())); }
});

test('an unreachable Offline Wi-Fi host shows local-network recovery guidance', async ({ context, page }) => {
  await offlineApp(context);
  const invitation = 'peerphotos://join?invite=' + Buffer.from(JSON.stringify({ version: 3, album: { id: 'offline-unavailable', title: 'Offline host', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-fixture-0001' }, entries: {} }, secret: '01'.repeat(32), webrtc: { publishableKey: '', signalingUrl: 'ws://127.0.0.1:9/v1', localOnly: true } })).toString('base64url');
  await join(page, invitation);
  await expect(page.getByRole('status').filter({ hasText: 'Offline Wi-Fi unavailable' })).toContainText('allow local-network access');
});
