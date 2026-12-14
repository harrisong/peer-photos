export const token: string;
export const secret: string;
export function hash(bytes: Uint8Array): string;
export function png(seed?: number, width?: number, height?: number): Buffer;
export function startRelay(): Promise<{ directory: string; certificate: string; url: string; close(): Promise<void> }>;
export function nativeFixture(relay: Awaited<ReturnType<typeof startRelay>>): { id: string; bytes: Buffer; path: string; output: string; invitation: string };
