export const publishableKey: string;
export function startManagedFixture(options?: { useTurn?: boolean }): Promise<{ url: string; certificate: string; servers: Array<{ urls: string[]; username: string; credential: string }>; messages: Array<{ type: string; data?: { kind: string; payload: string } }>; close(): Promise<void> }>;
