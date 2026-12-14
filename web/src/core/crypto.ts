const utf8 = new TextEncoder();
export const encode = (text: string): Uint8Array => utf8.encode(text);
export const decode = (bytes: Uint8Array): string => new TextDecoder('utf-8', { fatal: true }).decode(bytes);
export function concat(...chunks: Uint8Array[]): Uint8Array { const result = new Uint8Array(chunks.reduce((sum, bytes) => sum + bytes.length, 0)); let offset = 0; for (const bytes of chunks) { result.set(bytes, offset); offset += bytes.length; } return result; }
export function hex(bytes: Uint8Array): string { return Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join(''); }
export function unhex(value: string): Uint8Array { if (!/^(?:[a-f0-9]{2})*$/.test(value)) throw new Error('Invalid hexadecimal data'); return Uint8Array.from(value.match(/../g) ?? [], byte => parseInt(byte, 16)); }
function buffer(bytes: Uint8Array): ArrayBuffer { return Uint8Array.from(bytes).buffer; }
export function randomHex(size = 32): string { return hex(crypto.getRandomValues(new Uint8Array(size))); }
export async function hash(bytes: Uint8Array): Promise<string> { return hex(new Uint8Array(await crypto.subtle.digest('SHA-256', buffer(bytes)))); }
export async function hmac(key: Uint8Array, data: Uint8Array): Promise<Uint8Array> {
  const imported = await crypto.subtle.importKey('raw', buffer(key), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', imported, buffer(data)));
}
export async function sessionKey(secret: string, clientNonce: string, serverNonce: string, direction: string): Promise<Uint8Array> {
  const prk = await hmac(unhex(clientNonce + serverNonce), unhex(secret));
  return hmac(prk, concat(encode(`peerphotos-v1/${direction}`), new Uint8Array([1])));
}
export async function proof(secret: string, role: 'client' | 'server', albumId: string, clientNonce: string, serverNonce: string): Promise<string> {
  return hex(await hmac(unhex(secret), encode(`peerphotos-v1|${role}|${albumId}|${clientNonce}|${serverNonce}`)));
}
export async function room(secret: string, albumId: string): Promise<string> { return hex(await hmac(unhex(secret), encode(`peerphotos-relay-v1|${albumId}`))); }
export function equalHex(a: string, b: string): boolean {
  if (a.length !== b.length || !/^[a-f0-9]+$/.test(a) || !/^[a-f0-9]+$/.test(b)) return false;
  let difference = 0; for (let i = 0; i < a.length; i++) difference |= a.charCodeAt(i) ^ b.charCodeAt(i); return difference === 0;
}
export async function importKey(key: Uint8Array): Promise<CryptoKey> { return crypto.subtle.importKey('raw', buffer(key), 'AES-GCM', false, ['encrypt', 'decrypt']); }
function nonce(sequence: bigint): Uint8Array {
  if (sequence < 0 || sequence >= 0x7fff_ffff_ffff_ffffn) throw new Error('Session sequence exhausted');
  const nonce = new Uint8Array(12); new DataView(nonce.buffer).setBigUint64(4, sequence); return nonce;
}
export async function seal(key: CryptoKey, sequence: bigint, bytes: Uint8Array): Promise<Uint8Array> {
  return new Uint8Array(await crypto.subtle.encrypt({ name: 'AES-GCM', iv: buffer(nonce(sequence)), additionalData: buffer(encode('peerphotos-v1')), tagLength: 128 }, key, buffer(bytes)));
}
export async function open(key: CryptoKey, sequence: bigint, bytes: Uint8Array): Promise<Uint8Array> {
  try { return new Uint8Array(await crypto.subtle.decrypt({ name: 'AES-GCM', iv: buffer(nonce(sequence)), additionalData: buffer(encode('peerphotos-v1')), tagLength: 128 }, key, buffer(bytes))); }
  catch { throw new Error('Encrypted record verification failed. Reconnect to retry.'); }
}
