import { z } from 'zod';

export const MAX_PHOTO_BYTES = 50 * 1024 * 1024;
export const MAX_ALBUM_ITEMS = 2000;
export const MAX_FRAME = 8 * 1024 * 1024;
const unsafeKeys = new Set(['__proto__', 'constructor', 'prototype']);
export const idSchema = z.string().regex(/^[A-Za-z0-9_-]{8,80}$/).refine(value => !unsafeKeys.has(value));
export const hashSchema = z.string().regex(/^[a-f0-9]{64}$/);
export const deviceSchema = z.object({ id: idSchema, name: z.string().min(1).max(80).refine(value => !!value.trim()) });
export const revisionSchema = z.object({ counter: z.number().int().min(0).max(9_007_199_254_740_990), actor: idSchema });
export const entrySchema = z.object({ present: z.boolean(), revision: revisionSchema });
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
export const photoInfoSchema = z.object({
  id: hashSchema, fileName: z.string().min(1).max(240),
  mimeType: z.enum(['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'image/gif', 'image/avif']),
  width: z.number().int().min(1).max(100000), height: z.number().int().min(1).max(100000),
  size: z.number().int().min(1).max(MAX_PHOTO_BYTES), takenAt: z.number().int().min(0).max(8_640_000_000_000_000), caption: z.string().max(1000),
});
export const inventorySchema = z.object({ device: deviceSchema, album: albumStateSchema, photos: z.array(photoInfoSchema).max(MAX_ALBUM_ITEMS) }).superRefine((value, ctx) => {
  const seen = new Set<string>();
  for (const photo of value.photos) {
    if (seen.has(photo.id) || !value.album.entries[photo.id]?.present) ctx.addIssue({ code: 'custom', message: 'Photo is duplicated or outside the shared album' });
    seen.add(photo.id);
  }
});
export const invitationSchema = z.object({ version: z.literal(1), album: albumStateSchema, secret: hashSchema, relay: relaySchema.nullish() }).refine(value => !Object.keys(value.album.entries).length, 'An invitation must not contain a photo inventory');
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
export type Album = { state: AlbumState; secret: string; peers: Record<string, PeerCopy>; relay?: RelayConfig | null };
export type Photo = { info: PhotoInfo; importedAt: number; favorite: boolean; archived: boolean; trashedAt: number | null; copies: Record<string, PeerCopy> };
export type Catalog = { version: 1; device: Device; albums: Record<string, Album>; photos: Record<string, Photo> };

export function activeIds(album: AlbumState): string[] { return Object.keys(album.entries).filter(id => album.entries[id]?.present); }
export function compareRevision(a: Revision, b: Revision): number { return a.counter - b.counter || (a.actor < b.actor ? -1 : a.actor > b.actor ? 1 : 0); }
export function nextRevision(album: AlbumState, actor: string): Revision { return { counter: Math.max(album.revision.counter, ...Object.values(album.entries).map(entry => entry.revision.counter)) + 1, actor }; }
export function mergeAlbum(local: AlbumState, remote: AlbumState): AlbumState {
  albumStateSchema.parse(remote);
  if (local.id !== remote.id) throw new Error('The peer connected a different album');
  const entries = { ...local.entries };
  for (const [id, entry] of Object.entries(remote.entries)) if (!entries[id] || compareRevision(entry.revision, entries[id].revision) > 0) entries[id] = entry;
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
