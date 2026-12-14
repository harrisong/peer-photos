import { expect, test } from 'vitest';
import { managedSchema, parseIceServers, type Album } from '../../src/core/models';
import { managedChannel, signSignal, verifySignal } from '../../src/core/signaling';
import { invitationLink, parseInvitation } from '../../src/core/invitations';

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
