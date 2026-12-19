import type { Page } from '@playwright/test';

export async function storedHash(page: Page, id: string): Promise<string | null> {
  return page.evaluate(async id => {
    const db = await new Promise<IDBDatabase>((resolve, reject) => { const request = indexedDB.open('peerphotos-browser-v1'); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
    const stored = await new Promise<Blob | { bytes: ArrayBuffer } | undefined>((resolve, reject) => { const request = db.transaction('originals').objectStore('originals').get(id); request.onsuccess = () => resolve(request.result); request.onerror = () => reject(request.error); });
    db.close();
    if (!stored) return null;
    const bytes = stored instanceof Blob ? await stored.arrayBuffer() : stored.bytes;
    return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', bytes)), byte => byte.toString(16).padStart(2, '0')).join('');
  }, id);
}
