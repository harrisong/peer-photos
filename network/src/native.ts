import { TrysteroTransport, type TrysteroOptions } from './transport';

type Host = typeof globalThis & {
  PeerPhotosNative?: { receive(value: string): void };
  webkit?: { messageHandlers?: { peerphotos?: { postMessage(value: string): void } } };
  PeerPhotosBridge?: { command(value: Record<string, unknown>): Promise<void> };
};
const host = globalThis as Host;
function emit(value: object): void { const data = JSON.stringify(value); if (host.PeerPhotosNative) host.PeerPhotosNative.receive(data); else host.webkit?.messageHandlers?.peerphotos?.postMessage(data); }
const connections = new Map<string, TrysteroTransport>();
const reservations = new Map<string, (accepted: boolean) => void>();
function base64(bytes: Uint8Array): string {
  const native = bytes as Uint8Array & { toBase64?(): string };
  if (native.toBase64) return native.toBase64();
  let text = '';
  for (let i = 0; i < bytes.length; i += 8192) text += String.fromCharCode(...bytes.subarray(i, i + 8192));
  return btoa(text);
}
function decodeBase64(data: string): Uint8Array {
  const native = Uint8Array as Uint8ArrayConstructor & { fromBase64?(text: string): Uint8Array };
  if (native.fromBase64) return native.fromBase64(data);
  const text = atob(data), bytes = new Uint8Array(text.length);
  for (let i = 0; i < text.length; i++) bytes[i] = text.charCodeAt(i);
  return bytes;
}
host.PeerPhotosBridge = { async command(value) {
  const id = String(value.id ?? ''); const request = String(value.request ?? '');
  try {
    if (value.type === 'embed-face') {
      const data = String(value.data ?? ''); if (!data || data.length > 90000) throw new Error('Face crop is too large');
      const { describeFace, FACE_MODEL } = await import('./face-embedding');
      const bytes = Uint8Array.from(atob(data), char => char.charCodeAt(0));
      const embedding = await describeFace(new Blob([bytes], { type: 'image/jpeg' }), new URL('face-models/', location.href).href);
      emit({ type: 'face-embedding', id, request, model: FACE_MODEL, embedding });
    } else if (value.type === 'open') {
      if (!/^[a-zA-Z0-9_-]{8,80}$/.test(id) || connections.has(id)) throw new Error('Invalid connection ID');
      const transport = new TrysteroTransport(value.options as TrysteroOptions, () => new Promise<boolean>(resolve => { reservations.set(id, resolve); emit({ type: 'reserve', id }); }),
        message => emit({ type: 'status', id, message }), bytes => emit({ type: 'data', id, data: base64(bytes) }), error => emit({ type: 'error', id, message: error.message }));
      connections.set(id, transport);
      try { const caller = await transport.connect(); emit({ type: 'connected', id, caller }); }
      catch (error) { transport.close(); connections.delete(id); throw error; }
    } else if (value.type === 'reserve') { reservations.get(id)?.(value.accepted === true); reservations.delete(id); }
    else if (value.type === 'close') { reservations.get(id)?.(false); reservations.delete(id); connections.get(id)?.close(); connections.delete(id); }
    else {
      const connection = connections.get(id); if (!connection) throw new Error('Trystero connection closed');
      if (value.type === 'write') {
        const data = String(value.data); if (data.length > 90000) throw new Error('Bridge write is too large');
        await connection.write(decodeBase64(data));
      } else if (value.type === 'finish') await connection.finish();
      else throw new Error('Unknown bridge command');
      emit({ type: 'completed', id, request });
    }
  } catch (error) { emit({ type: 'error', id, request, message: error instanceof Error ? error.message : String(error) }); }
} };
emit({ type: 'ready', secure: isSecureContext, crypto: !!crypto.subtle, rtc: typeof RTCPeerConnection === 'function' });
