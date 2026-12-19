import { test, expect, type Page } from '@playwright/test';
import { hash, png } from './helpers.mjs';

async function importPhoto(page: Page, name: string, bytes: Buffer) {
  await page.getByRole('button', { name: 'Photos', exact: true }).click();
  const chooser = page.waitForEvent('filechooser'); await page.getByRole('button', { name: 'Import photos', exact: true }).click();
  await (await chooser).setFiles({ name, mimeType: 'image/png', buffer: bytes }); await expect(page.getByRole('button', { name: `View ${name}` })).toBeVisible();
}
test('authorized folder receives originals, persists, preserves edits, and can be disconnected', async ({ page }) => {
  // Replace only the OS picker with a real sandbox filesystem handle. File
  // creation, streaming writes, handle persistence and reload use browser APIs.
  await page.addInitScript(() => {
    type PermissionHandle = FileSystemHandle & { queryPermission(options: { mode: 'readwrite' }): Promise<PermissionState> };
    const query = (FileSystemHandle.prototype as PermissionHandle).queryPermission;
    Object.defineProperty(FileSystemDirectoryHandle.prototype, 'queryPermission', { configurable: true, value: function(this: PermissionHandle, options: { mode: 'readwrite' }) {
      return this.name === 'Pictures-test' && sessionStorage.getItem('test-folder-blocked') ? Promise.resolve('prompt') : query.call(this, options);
    } });
    Object.defineProperty(FileSystemDirectoryHandle.prototype, 'requestPermission', { configurable: true, value: function(this: PermissionHandle, options: { mode: 'readwrite' }) {
      sessionStorage.removeItem('test-folder-blocked'); return query.call(this, options);
    } });
    Object.defineProperty(window, 'showDirectoryPicker', { configurable: true, value: async (options: unknown) => {
      Object.assign(window, { testFolderPickerOptions: options });
      return (await navigator.storage.getDirectory()).getDirectoryHandle('Pictures-test', { create: true });
    } });
  });
  await page.goto('/');
  const first = png(103); const second = png(104);
  const firstName = `First-${hash(first).slice(0, 16)}.png`; const secondName = `Second-${hash(second).slice(0, 16)}.png`;
  await importPhoto(page, 'First.png', first);
  await page.getByRole('button', { name: 'Laptop storage settings' }).click();
  await page.getByRole('button', { name: 'Choose Pictures or another folder' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Folder up to date · 1 originals saved' })).toBeVisible();
  expect(await page.evaluate(() => (window as unknown as { testFolderPickerOptions: { startIn: string } }).testFolderPickerOptions.startIn)).toBe('pictures');
  await page.evaluate(() => {
    const create = FileSystemFileHandle.prototype.createWritable;
    FileSystemFileHandle.prototype.createWritable = async function(options) {
      const writer = await create.call(this, options);
      if (this.name.startsWith('Second-')) writer.write = async () => { Object.assign(window, { testWritePending: true }); await new Promise<void>(() => {}); };
      return writer;
    };
  });
  await importPhoto(page, 'Second.png', second);
  await page.waitForFunction(() => (window as unknown as { testWritePending?: boolean }).testWritePending);
  await page.reload(); await page.getByRole('button', { name: 'Laptop storage settings' }).click();
  await expect(page.getByText('Destination: Pictures-test')).toBeVisible();
  await expect(page.getByRole('status').filter({ hasText: 'Folder up to date · 2 originals saved' })).toBeVisible();
  const folderHash = async (name: string) => page.evaluate(async name => {
    const directory = await (await navigator.storage.getDirectory()).getDirectoryHandle('Pictures-test');
    const file = await (await directory.getFileHandle(name)).getFile();
    return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', await file.arrayBuffer())), byte => byte.toString(16).padStart(2, '0')).join('');
  }, name);
  expect(await folderHash(firstName)).toBe(hash(first)); expect(await folderHash(secondName)).toBe(hash(second));
  await page.evaluate(async name => {
    const directory = await (await navigator.storage.getDirectory()).getDirectoryHandle('Pictures-test');
    const writable = await (await directory.getFileHandle(name)).createWritable(); await writable.write(new Uint8Array([1, 2, 3])); await writable.close();
  }, firstName);
  await page.getByRole('button', { name: 'Save all originals now' }).click();
  await expect.poll(() => folderHash(firstName.replace('.png', ' (1).png')).catch(() => '')).toBe(hash(first));
  expect(await folderHash(firstName)).toBe(hash(new Uint8Array([1, 2, 3])));
  await page.evaluate(() => sessionStorage.setItem('test-folder-blocked', 'yes'));
  await page.reload(); await page.getByRole('button', { name: 'Laptop storage settings' }).click();
  await expect(page.getByRole('button', { name: 'Allow folder access', exact: true })).toBeVisible();
  const third = png(105); await importPhoto(page, 'Third.png', third);
  await page.getByRole('button', { name: 'Laptop storage settings' }).click();
  await page.getByRole('button', { name: 'Allow folder access', exact: true }).click();
  await expect.poll(() => folderHash(`Third-${hash(third).slice(0, 16)}.png`).catch(() => '')).toBe(hash(third));
  await page.getByRole('button', { name: 'Stop saving to folder' }).click();
  await expect(page.getByRole('status').filter({ hasText: 'Automatic folder saving is off' })).toBeVisible();
  await page.reload(); await page.getByRole('button', { name: 'Laptop storage settings' }).click();
  await expect(page.getByRole('button', { name: 'Choose Pictures or another folder' })).toBeVisible();
  expect(await folderHash(secondName)).toBe(hash(second));
});
