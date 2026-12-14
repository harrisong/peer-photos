import { expect, test } from 'vitest';
import { isLocalIce, managedSchema, parseIceServers, type Album } from '../../src/core/models';
import { managedChannel, signSignal, verifySignal } from '../../src/core/signaling';
import { invitationLink, parseInvitation } from '../../src/core/invitations';

test('offline mode rejects internet endpoints, external ICE and provider credentials', () => {
  const config = { publishableKey: '', signalingUrl: 'ws://192.168.1.20:48488/v1', localOnly: true };
  expect(managedSchema.parse(config).iceServers).toEqual([]);
  for (const signalingUrl of ['ws://8.8.8.8:80/v1', 'ws://example.com/v1', 'ws://2130706433/v1']) expect(() => managedSchema.parse({ ...config, signalingUrl })).toThrow();
  expect(() => managedSchema.parse({ ...config, forceRelay: true })).toThrow();
  expect(() => managedSchema.parse({ ...config, publishableKey: 'pk_live_not_for_offline' })).toThrow();
  expect(isLocalIce('candidate:1 1 udp 1 192.168.1.5 12345 typ host')).toBe(true);
  expect(isLocalIce('candidate:1 1 udp 1 peer-test.local 12345 typ host')).toBe(true);
  expect(isLocalIce('candidate:1 1 udp 1 8.8.8.8 12345 typ host')).toBe(false);
  expect(isLocalIce('candidate:1 1 udp 1 192.168.1.5 12345 typ relay')).toBe(false);
});

test('managed invitations normalize provider ICE values and require the right key type', () => {
  const servers = parseIceServers('[{"urls":"stun:host:3478"},{"urls":["turn:host:3478"],"username":"user","credential":"pass"}]');
  expect(servers[0]?.urls).toEqual(['stun:host:3478']); expect(servers[1]?.credential).toBe('pass');
  expect(() => parseIceServers('{"urls":"turn:host:3478"}')).toThrow();
  expect(() => managedSchema.parse({ publishableKey: 'sk_secret_private' })).toThrow();
  const config = managedSchema.parse({ publishableKey: 'pk_live_peerphotos_test', iceServers: servers });
  const album: Album = { state: { id: 'album-fixture-0001', title: 'Managed', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-aaaaaaaa' }, entries: {} }, secret: '00'.repeat(31) + '01', peers: {}, webrtc: config };
  expect(parseInvitation(invitationLink(album)).version).toBe(2); expect(parseInvitation(invitationLink(album)).webrtc).toEqual(config);
});
test('signal MAC matches the native/Python fixture and rejects tampering or rerouting', async () => {
  const album: Album = { state: { id: 'album-fixture-0001', title: 'Managed', description: '', createdAt: 1700000000000, revision: { counter: 1, actor: 'device-aaaaaaaa' }, entries: {} }, secret: '00'.repeat(31) + '01', peers: {} };
  const channel = await managedChannel(album, 'peerphotos-');
  expect(channel).toBe('peerphotos-b35892b4adadec33879c668cc19595d7dc4f8f84fb2407e9229400e6c4825237');
  const signal = await signSignal({ version: 1, channel, from: 'peer-alpha', to: '*', session: 'session-aaaaaaaa', kind: 'hello', sequence: 1, payload: '{"deviceId":"device-aaaaaaaa"}' }, album.secret);
  expect(signal.mac).toBe('72564cda74b4ecb90102fc2f121481d4dfcbf83efd98ceea4e167753863ac101');
  expect(await verifySignal(signal, album.secret, channel, 'peer-alpha', 'peer-beta')).toEqual(signal);
  expect(await verifySignal({ ...signal, payload: '{}' }, album.secret, channel, 'peer-alpha', 'peer-beta')).toBeUndefined();
  expect(await verifySignal(signal, album.secret, channel, 'impostor', 'peer-beta')).toBeUndefined();
});
