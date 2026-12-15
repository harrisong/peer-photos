export function startTrysteroFixture(options?: { secure?: boolean; nostr?: boolean }): Promise<{ url: string; certificate: string; messages: any[]; close(): Promise<void> }>;
