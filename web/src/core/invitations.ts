import { invitationSchema, type Album, type Invitation } from './models';
import { decode, encode } from './crypto';

export function invitationCode(album: Album): string {
  const invitation: Invitation = { version: album.trystero ? 4 : album.webrtc?.localOnly ? 3 : album.webrtc ? 2 : 1, album: { ...album.state, entries: {} }, secret: album.secret, relay: album.relay ?? null, webrtc: album.webrtc ?? null, trystero: album.trystero ?? null };
  const bytes = encode(JSON.stringify(invitation));
  return btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join('')).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
export function invitationLink(album: Album, webBase?: string): string {
  return webBase ? `${webBase.split('#')[0]}#invite=${invitationCode(album)}` : `peerphotos://join?invite=${invitationCode(album)}`;
}
export function parseInvitation(text: string): Invitation {
  if (text.length > 48000) throw new Error('This invitation is too long');
  let url: URL;
  try { url = new URL(text.trim()); } catch { throw new Error('Paste a complete PeerPhotos album link'); }
  const native = url.protocol === 'peerphotos:' && url.hostname === 'join';
  const web = url.protocol === 'https:' || (url.protocol === 'http:' && ['localhost', '127.0.0.1'].includes(url.hostname));
  if (!native && !web) throw new Error('This is not a PeerPhotos invitation');
  const code = new URLSearchParams(web ? url.hash.slice(1) : url.search).get('invite') ?? '';
  if (!/^[A-Za-z0-9_-]+$/.test(code)) throw new Error('Invalid invitation encoding');
  try {
    const raw = code.replace(/-/g, '+').replace(/_/g, '/');
    const bytes = Uint8Array.from(atob(raw.padEnd(Math.ceil(raw.length / 4) * 4, '=')), char => char.charCodeAt(0));
    return invitationSchema.parse(JSON.parse(decode(bytes)));
  } catch { throw new Error('This invitation is invalid or needs a newer PeerPhotos version'); }
}
