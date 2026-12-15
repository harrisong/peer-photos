import { beforeEach, afterEach, expect, test, vi } from 'vitest';
import 'fake-indexeddb/auto';
import { IDBFactory } from 'fake-indexeddb';
import { BrowserLibrary } from '../../src/storage/library';
import { hash } from '../../src/core/crypto';
import type { Inventory, PhotoInfo } from '../../src/core/models';

beforeEach(() => {
  vi.stubGlobal('indexedDB', new IDBFactory());
  vi.stubGlobal('isSecureContext', true);
  vi.stubGlobal('BroadcastChannel', class { onmessage = null; postMessage() {} });
});
afterEach(() => vi.unstubAllGlobals());

async function setup() {
  const library = await BrowserLibrary.open(); const album = await library.createAlbum('Shared');
  const bytes = new Uint8Array([1, 3, 7, 9]);
  const info: PhotoInfo = { id: await hash(bytes), fileName: 'memory.png', mimeType: 'image/png', width: 1, height: 1, size: bytes.length, takenAt: 1700000000000, caption: '' };
  await library.changeMembership(album, [info.id], true);
  await library.saveSharedPhoto(album, info, bytes, library.device);
  const stale = structuredClone(await library.inventory(album));
  return { library, album, bytes, info, stale };
}
function purge(inventory: Inventory): Inventory {
  const result = structuredClone(inventory); result.device = { id: 'device-other-0001', name: 'Other member' }; result.photos = [];
  for (const id of Object.keys(result.album.entries)) result.album.entries[id] = { present: false, purged: true, revision: { counter: 3, actor: result.device.id } };
  return result;
}

test('durable purge defeats offline higher revisions, late saves and reimports across tabs', async () => {
  const { library, album, info, bytes, stale } = await setup();
  const tab = await BrowserLibrary.open();
  await library.deleteForEveryone(album, [info.id]);
  stale.album.entries[info.id]!.revision.counter = 999;
  await tab.mergeInventory(stale);
  await expect(tab.saveSharedPhoto(album, info, bytes, library.device)).rejects.toThrow('deleted');
  await expect(tab.changeMembership(album, [info.id], true)).rejects.toThrow('deleted');
  expect(await tab.hasPhoto(info.id)).toBe(false);
  await expect(tab.readPhoto(info.id)).rejects.toThrow('missing');
  const reopened = await BrowserLibrary.open();
  expect(reopened.album(album)?.state.entries[info.id]?.purged).toBe(true);
  expect((await reopened.inventory(album)).photos).toEqual([]);
});

test('a deletion committed during thumbnail preparation rejects the in-flight original', async () => {
  const { library, album, info, bytes } = await setup();
  await library.deletePhotos([info.id]);
  let release!: () => void; let started!: () => void;
  const ready = new Promise<void>(resolve => { started = resolve; });
  vi.stubGlobal('createImageBitmap', async () => { started(); await new Promise<void>(resolve => { release = resolve; }); throw new Error('No preview'); });
  const saving = library.saveSharedPhoto(album, info, bytes, library.device);
  await ready; await library.deleteForEveryone(album, [info.id]); release();
  await expect(saving).rejects.toThrow('deleted');
  expect(await library.hasPhoto(info.id)).toBe(false);
});

test('other albums and independently retained files survive while shared originals are removed', async () => {
  const { library, album, info, bytes, stale } = await setup();
  const other = await library.createAlbum('Another group'); await library.changeMembership(other, [info.id], true);
  await library.mergeInventory(purge(stale));
  expect(await library.hasPhoto(info.id)).toBe(true); expect((await library.inventory(other)).photos).toHaveLength(1);
  await library.deleteForEveryone(other, [info.id]); expect(await library.hasPhoto(info.id)).toBe(false);
  await library.savePhoto(info, bytes, library.device); await library.mergeInventory(purge(stale));
  expect(await library.hasPhoto(info.id)).toBe(true); expect((await library.inventory(album)).photos).toHaveLength(0);
  const independent = await library.createAlbum('Independent'); await library.changeMembership(independent, [info.id], true);
  await library.mergeInventory(purge(await library.inventory(independent)));
  expect(await library.hasPhoto(info.id)).toBe(true);
});

test('remote membership cannot expose an unrelated original or delete its private copy', async () => {
  const { library, info, bytes, stale } = await setup();
  const other = await library.createAlbum('Another group');
  const remote = { ...stale, album: { ...stale.album, id: other } };
  await library.mergeInventory(remote);
  expect((await library.inventory(other)).photos).toHaveLength(0);
  expect(await library.hasSharedPhoto(other, info.id)).toBe(false);
  await library.mergeInventory(purge(remote));
  expect(await library.readPhoto(info.id)).toEqual(bytes);
});

test('an aborted deletion transaction preserves both metadata and the original', async () => {
  const { library, album, info } = await setup();
  const original = IDBObjectStore.prototype.delete;
  const failure = vi.spyOn(IDBObjectStore.prototype, 'delete').mockImplementation(function (this: IDBObjectStore, key) {
    if (this.name === 'originals') { this.transaction.abort(); throw new DOMException('Disk error', 'UnknownError'); }
    return original.call(this, key);
  });
  try { await expect(library.deleteForEveryone(album, [info.id])).rejects.toThrow(); } finally { failure.mockRestore(); }
  const reopened = await BrowserLibrary.open();
  expect(reopened.album(album)?.state.entries[info.id]?.present).toBe(true);
  expect(await reopened.hasPhoto(info.id)).toBe(true);
});
