import { z } from 'zod';
import { concat, encode, equalHex, hex, hmac, unhex } from './crypto';
import { hashSchema, idSchema, type Album } from './models';

export const signalSchema = z.object({
  version: z.literal(1), channel: z.string().max(256), from: z.string().regex(/^[!-~]{1,128}$/), to: z.string().max(128),
  session: idSchema, kind: z.enum(['hello', 'offer', 'answer', 'ice', 'busy']), sequence: z.number().int().min(1).max(9_007_199_254_740_990), payload: z.string().max(48000), mac: hashSchema,
});
export type Signal = z.infer<typeof signalSchema>;
export async function managedChannel(album: Album, prefix: string): Promise<string> { return prefix + hex(await hmac(unhex(album.secret), encode(`peerphotos-webrtc-room-v1|${album.state.id}`))); }
export function signalingBytes(signal: Omit<Signal, 'mac'>): Uint8Array {
  const fields = [signal.channel, signal.from, signal.to, signal.session, signal.kind, String(signal.sequence), signal.payload];
  return concat(encode('peerphotos-signal-v1\n'), ...fields.map(value => { const bytes = encode(value); return concat(encode(`${bytes.length}:`), bytes); }));
}
export async function signSignal(signal: Omit<Signal, 'mac'>, secret: string): Promise<Signal> { return { ...signal, mac: hex(await hmac(unhex(secret), signalingBytes(signal))) }; }
export async function verifySignal(input: unknown, secret: string, channel: string, sender: string, recipient: string): Promise<Signal | undefined> {
  const result = signalSchema.safeParse(input);
  if (!result.success) return;
  const signal = result.data;
  if (signal.channel !== channel || signal.from !== sender || (signal.to !== recipient && !(signal.kind === 'hello' && signal.to === '*')) || encode(signal.payload).length > 48000) return;
  return equalHex(signal.mac, hex(await hmac(unhex(secret), signalingBytes(signal)))) ? signal : undefined;
}
