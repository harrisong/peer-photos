import { z } from 'zod';
import type { FaceIndex, Person } from './people';

export const MAX_PHOTO_BYTES = 50 * 1024 * 1024;
export const MAX_ALBUM_ITEMS = 2000;
export const MAX_FRAME = 8 * 1024 * 1024;
export const SHARED_DELETE_CAPABILITY = 'album-purge-v1';
const unsafeKeys = new Set(['__proto__', 'constructor', 'prototype']);
export const idSchema = z.string().regex(/^[A-Za-z0-9_-]{8,80}$/).refine(value => !unsafeKeys.has(value));
export const hashSchema = z.string().regex(/^[a-f0-9]{64}$/);
export const deviceSchema = z.object({ id: idSchema, name: z.string().min(1).max(80).refine(value => !!value.trim()) });
export const revisionSchema = z.object({ counter: z.number().int().min(0).max(9_007_199_254_740_990), actor: idSchema });
export const entrySchema = z.object({ present: z.boolean(), revision: revisionSchema, purged: z.boolean().optional() }).refine(entry => !entry.purged || !entry.present, 'Deleted originals cannot be present');
export const albumStateSchema = z.object({
  id: idSchema, title: z.string().min(1).max(120).refine(value => !!value.trim()), description: z.string().max(1000),
  createdAt: z.number().int().positive().max(Number.MAX_SAFE_INTEGER), revision: revisionSchema,
  entries: z.record(hashSchema, entrySchema).refine(entries => Object.keys(entries).length <= MAX_ALBUM_ITEMS),
});
export const relaySchema = z.object({
  url: z.string().max(2048).refine(value => {
    try { const url = new URL(value); return url.protocol === 'wss:' && !!url.hostname && !url.username && !url.password && !url.search && !url.hash && url.pathname === '/ws'; } catch { return false; }
  }, 'Use wss://your-relay.example.com/ws'),
  accessToken: z.string().min(16).max(256).regex(/^[!-~]+$/, 'Use the access token from your relay operator'),
});
export const iceServerSchema = z.object({
  urls: z.array(z.string().max(2048).regex(/^(stun|stuns|turn|turns):([A-Za-z0-9.-]+|\[[0-9A-Fa-f:.]+\])(:[0-9]{1,5})?(\?transport=(udp|tcp))?$/)).min(1).max(8),
  username: z.string().max(256).refine(value => !/[\u0000-\u001f]/.test(value)).nullable().optional(), credential: z.string().max(512).refine(value => !/[\u0000-\u001f]/.test(value)).nullable().optional(),
}).superRefine((server, context) => {
  if (server.urls.some(url => /^turns?:/.test(url)) && (!server.username || !server.credential)) context.addIssue({ code: 'custom', message: 'TURN URLs need a username and credential' });
  for (const url of server.urls) {
    const authority = url.slice(url.indexOf(':') + 1).split('?')[0]!;
    const port = authority.startsWith('[') ? authority.slice(authority.indexOf(']') + 1).replace(/^:/, '') : authority.includes(':') ? authority.split(':').pop()! : '';
    if (port && (Number(port) < 1 || Number(port) > 65535)) context.addIssue({ code: 'custom', message: 'Invalid ICE server port' });
  }
});
export const managedSchema = z.object({
  publishableKey: z.string().max(264),
  iceServers: z.array(iceServerSchema).max(16).default([]),
  signalingUrl: z.string().max(2048).default('wss://rms.metered.ca/v1'),
  channelPrefix: z.string().regex(/^[A-Za-z0-9_./-]{1,80}$/).default('peerphotos-'),
  forceRelay: z.boolean().default(false),
  localOnly: z.boolean().default(false), localHostId: idSchema.nullish(),
}).superRefine((config, context) => {
  const issue = (message: string) => context.addIssue({ code: 'custom', message });
  try {
    const url = new URL(config.signalingUrl);
    if (!url.hostname || url.username || url.password || url.search || url.hash || url.pathname !== '/v1' || (url.port && Number(url.port) < 1)) issue('Use a signaling URL ending in /v1 with a valid port');
    if (config.localOnly) {
      const literal = config.signalingUrl.match(/^ws:\/\/([^/:?#]+)(?::[0-9]+)?\/v1$/)?.[1] ?? '';
      if (url.protocol !== 'ws:' || !isLocalIPv4(literal)) issue('Use ws:// with a private local IPv4 address');
      if (config.publishableKey || config.iceServers.length || config.forceRelay) issue('Offline Wi-Fi uses no provider keys, STUN or TURN');
    } else {
      if (url.protocol !== 'wss:' || config.localHostId) issue('Use a secure signaling URL');
      if (!/^pk_live_[A-Za-z0-9_-]{8,256}$/.test(config.publishableKey)) issue('Use a Metered Realtime publishable key (pk_live_), not a TURN API key or secret key');
    }
  } catch { issue('Invalid signaling URL'); }
});
export function isLocalIPv4(host: string): boolean {
  const parts = host.split('.'); if (parts.length !== 4 || parts.some(part => !/^\d+$/.test(part) || String(Number(part)) !== part || Number(part) > 255)) return false;
  const a = Number(parts[0]); const b = Number(parts[1]);
  return a === 10 || a === 127 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) || (a === 169 && b === 254);
}
export function isLocalIce(candidate: string): boolean {
  const fields = candidate.trim().split(/\s+/); const host = fields[4]?.toLowerCase();
  return !!host && fields.indexOf('typ') >= 0 && fields[fields.indexOf('typ') + 1] === 'host' && (isLocalIPv4(host) || host === '::1' || (/^[0-9a-f:]+$/.test(host) && host.includes(':') && /^(fc|fd|fe80:)/.test(host)) || /^[a-z0-9-]+(?:\.[a-z0-9-]+)*\.local$/.test(host));
}
export type IceServer = z.infer<typeof iceServerSchema>;
export type ManagedConfig = z.infer<typeof managedSchema>;
export type ManagedConfigInput = z.input<typeof managedSchema>;
export const trysteroSchema = z.object({
  strategy: z.enum(['nostr', 'ws-relay']).default('nostr'), relayUrls: z.array(z.string().max(2048)).max(8).default([]),
  iceServers: z.array(iceServerSchema).max(16).default([{ urls: ['stun:stun.cloudflare.com:3478', 'stun:stun.l.google.com:19302'] }]),
  forceRelay: z.boolean().default(false), localOnly: z.boolean().default(false),
}).superRefine((config, context) => {
  const issue = (message: string) => context.addIssue({ code: 'custom', message });
  if (config.strategy === 'ws-relay' && !config.relayUrls.length) issue('A self-hosted Trystero room needs a relay URL');
  if (config.localOnly && (config.strategy !== 'ws-relay' || config.iceServers.length || config.forceRelay)) issue('Offline Trystero uses only a local relay and no ICE services');
  for (const value of config.relayUrls) {
    try { const url = new URL(value); const literal = value.match(/^ws:\/\/([^/:?#]+)(?::[0-9]+)?(?:\/|$)/)?.[1] ?? '';
      if (!url.hostname || url.username || url.password || url.search || url.hash || (url.port && Number(url.port) < 1) || (config.localOnly ? url.protocol !== 'ws:' || !isLocalIPv4(literal) : url.protocol !== 'wss:')) issue('Use a secure relay, or a private IPv4 relay in offline mode');
    } catch { issue('Invalid Trystero relay URL'); }
  }
  if (config.forceRelay && !config.iceServers.some(server => server.urls.some(url => /^turns?:/.test(url)))) issue('Force TURN needs TURN credentials');
});
export type TrysteroConfig = z.infer<typeof trysteroSchema>;
export function parseIceServers(input: string | unknown): IceServer[] {
  if (input === undefined || input === null || input === '') return [];
  let value: unknown = input;
  if (typeof input === 'string') { if (input.length > 24000) throw new Error('ICE configuration is too large'); value = JSON.parse(input); }
  if (value && typeof value === 'object' && 'iceServers' in value) value = (value as { iceServers: unknown }).iceServers;
  const list = Array.isArray(value) ? value : [value];
  return z.array(iceServerSchema).max(16).parse(list.map(server => {
    if (!server || typeof server !== 'object') throw new Error('Paste the provider ICE object or array');
    const data = server as Record<string, unknown>;
    return { ...data, urls: typeof data.urls === 'string' ? [data.urls] : data.urls };
  }));
}
export const photoInfoSchema = z.object({
  id: hashSchema, fileName: z.string().min(1).max(240),
  mimeType: z.enum(['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'image/gif', 'image/avif', 'video/mp4', 'video/quicktime', 'video/webm', 'video/3gpp', 'video/x-matroska', 'video/x-m4v']),
  width: z.number().int().min(1).max(100000), height: z.number().int().min(1).max(100000),
  size: z.number().int().min(1).max(MAX_PHOTO_BYTES), takenAt: z.number().int().min(0).max(8_640_000_000_000_000), caption: z.string().max(1000),
});
export const inventorySchema = z.object({ device: deviceSchema, album: albumStateSchema, photos: z.array(photoInfoSchema).max(MAX_ALBUM_ITEMS), capabilities: z.array(z.string().max(64)).max(16).optional() }).superRefine((value, ctx) => {
  const seen = new Set<string>();
  for (const photo of value.photos) {
    if (seen.has(photo.id) || !value.album.entries[photo.id]?.present) ctx.addIssue({ code: 'custom', message: 'Photo is duplicated or outside the shared album' });
    seen.add(photo.id);
  }
});
export const invitationSchema = z.object({ version: z.union([z.literal(1), z.literal(2), z.literal(3), z.literal(4)]), album: albumStateSchema, secret: hashSchema, relay: relaySchema.nullish(), webrtc: managedSchema.nullish(), trystero: trysteroSchema.nullish() }).refine(value => !Object.keys(value.album.entries).length && (value.version === 2 || value.version === 3) === !!value.webrtc && (value.version === 3) === !!value.webrtc?.localOnly && (value.version === 4) === !!value.trystero && [value.webrtc, value.relay, value.trystero].filter(Boolean).length <= 1, 'Invalid invitation connection settings');
export const messageSchema = z.discriminatedUnion('type', [
  z.object({ type: z.literal('inventory'), inventory: inventorySchema }),
  ...(['get', 'start', 'end', 'ack'] as const).map(type => z.object({ type: z.literal(type), id: hashSchema })),
  z.object({ type: z.literal('turn') }), z.object({ type: z.literal('done') }),
]);

export type Device = z.infer<typeof deviceSchema>;
export type Revision = z.infer<typeof revisionSchema>;
export type AlbumState = z.infer<typeof albumStateSchema>;
export type RelayConfig = z.infer<typeof relaySchema>;
export type PhotoInfo = z.infer<typeof photoInfoSchema>;
export type Inventory = z.infer<typeof inventorySchema>;
export type Invitation = z.infer<typeof invitationSchema>;
export type Message = z.infer<typeof messageSchema>;
export type PeerCopy = { name: string; lastSeen: number };
export type Album = { state: AlbumState; secret: string; peers: Record<string, PeerCopy>; relay?: RelayConfig | null; webrtc?: ManagedConfig | null; trystero?: TrysteroConfig | null };
export type ConnectionProfile = { relay?: RelayConfig | null; webrtc?: ManagedConfig | null; trystero?: TrysteroConfig | null };
export type GeoPoint = { latitude: number; longitude: number; altitude?: number };
export type FaceBox = { x: number; y: number; width: number; height: number };
export type MediaInsights = { version: 1; location?: GeoPoint; faces: FaceBox[]; error?: string };
export type SemanticTags = { objects: string[]; nearbyCity?: string };
export type Photo = { semanticTags?: SemanticTags; dateSource?: 'capture' | 'file' | 'manual'; info: PhotoInfo; importedAt: number; favorite: boolean; archived: boolean; trashedAt: number | null; copies: Record<string, PeerCopy>; sharedWith?: string[]; retained?: boolean; insights?: MediaInsights; faceIndex?: FaceIndex };
export type Catalog = { placeNames?: Record<string, string>; peopleDeduplicated?: boolean; version: 1 | 2 | 3 | 4; device: Device; albums: Record<string, Album>; photos: Record<string, Photo>; internet?: ConnectionProfile | null; pendingPurges?: string[]; people?: Record<string, Person> };

export function activeIds(album: AlbumState): string[] { return Object.keys(album.entries).filter(id => album.entries[id]?.present && !album.entries[id]?.purged); }
export function purgedIds(album: AlbumState): string[] { return Object.keys(album.entries).filter(id => album.entries[id]?.purged); }
export function compareRevision(a: Revision, b: Revision): number { return a.counter - b.counter || (a.actor < b.actor ? -1 : a.actor > b.actor ? 1 : 0); }
export function nextRevision(album: AlbumState, actor: string): Revision { return { counter: Math.max(album.revision.counter, ...Object.values(album.entries).map(entry => entry.revision.counter)) + 1, actor }; }
export function mergeAlbum(local: AlbumState, remote: AlbumState): AlbumState {
  albumStateSchema.parse(remote);
  if (local.id !== remote.id) throw new Error('The peer connected a different album');
  const entries = { ...local.entries };
  for (const [id, entry] of Object.entries(remote.entries)) {
    const old = entries[id];
    if (!old || (entry.purged && !old.purged) || (!!entry.purged === !!old.purged && compareRevision(entry.revision, old.revision) > 0)) entries[id] = entry;
  }
  if (Object.keys(entries).length > MAX_ALBUM_ITEMS) throw new Error('This album reached the 2,000-entry limit');
  return { ...(compareRevision(local.revision, remote.revision) >= 0 ? local : remote), entries };
}
export function limited(value: string, units: number): string {
  const text = value.slice(0, units);
  return /[\uD800-\uDBFF]$/.test(text) ? text.slice(0, -1) : text;
}
export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 ** 2) return `${Math.round(bytes / 1024)} KB`;
  if (bytes < 1024 ** 3) return `${(bytes / 1024 ** 2).toFixed(1)} MB`;
  return `${(bytes / 1024 ** 3).toFixed(1)} GB`;
}
export function errorMessage(error: unknown): string { return error instanceof z.ZodError ? error.issues[0]?.message ?? 'Invalid peer data' : error instanceof Error ? error.message : 'Something went wrong'; }
