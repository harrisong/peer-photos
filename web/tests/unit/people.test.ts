import { expect, test } from 'vitest';
import { applyEmbeddings, assignFace, bestMatch, decodeEmbedding, mergePeople, prepareFaces, renamePerson, retryFaces } from '../../src/core/people';
import type { Catalog, Photo } from '../../src/core/models';

function vector(value: number): string { const data = new Uint8Array(512); const view = new DataView(data.buffer); for (let i = 0; i < 128; i++) view.setFloat32(i * 4, value, true); return btoa(String.fromCharCode(...data)); }
function photo(id: string, count = 1): Photo { return { info: { id, fileName: 'person.jpg', mimeType: 'image/jpeg', width: 100, height: 100, size: 3, takenAt: 1700000000000, caption: '' }, importedAt: 1, favorite: false, archived: false, trashedAt: null, copies: {}, insights: { version: 1, faces: Array.from({ length: count }, (_, i) => ({ x: i * 0.3, y: 0.1, width: 0.2, height: 0.2 })) } }; }
function catalog(): Catalog { return { version: 4, device: { id: 'device-aaaaaaaa', name: 'Device' }, albums: {}, photos: { a: photo('a'), b: photo('b') }, people: {} }; }

test('ambiguous faces stay separate and invalid embeddings cannot match', () => {
  const a = decodeEmbedding(vector(0.1))!; const b = decodeEmbedding(vector(0.11))!;
  expect(bestMatch(a, new Map([['person-a', [a]]]))).toBe('person-a');
  expect(bestMatch(decodeEmbedding(vector(0.105))!, new Map([['person-a', [a]], ['person-b', [b]]]))).toBeUndefined();
  expect(decodeEmbedding(vector(NaN))).toBeUndefined(); expect(decodeEmbedding(vector(0))).toBeUndefined();
});
test('automatic identity groups preserve user corrections and reject stale completion', () => {
  const state = catalog(); prepareFaces(state, 'a'); const first = state.photos.a!.faceIndex!;
  applyEmbeddings(state, 'a', first.generation, { [first.faces[0]!.id]: vector(0.1) });
  const person = first.faces[0]!.personId; renamePerson(state, person, 'Casey');
  prepareFaces(state, 'b'); const second = state.photos.b!.faceIndex!;
  applyEmbeddings(state, 'b', second.generation, { [second.faces[0]!.id]: vector(0.11) });
  expect(second.faces[0]!.personId).toBe(person);
  assignFace(state, 'b', second.faces[0]!.id, undefined, 'Robin'); const corrected = second.faces[0]!.personId;
  const stale = second.generation; retryFaces(state, 'b');
  applyEmbeddings(state, 'b', stale, { [second.faces[0]!.id]: vector(0.1) }); expect(second.status).toBe('pending');
  applyEmbeddings(state, 'b', second.generation, { [second.faces[0]!.id]: vector(0.1) }); expect(second.faces[0]!.personId).toBe(corrected);
  mergePeople(state, corrected, person); expect(second.faces[0]!.personId).toBe(person);
  delete state.photos.b; applyEmbeddings(state, 'b', second.generation, { [second.faces[0]!.id]: vector(0.1) }); expect(state.photos.b).toBeUndefined();
});
test('faces in the same photo are kept distinct unless the user merges them', () => {
  const state = catalog(); state.photos.a = photo('a', 2); prepareFaces(state, 'a'); const index = state.photos.a.faceIndex!;
  applyEmbeddings(state, 'a', index.generation, Object.fromEntries(index.faces.map(face => [face.id, vector(0.1)])));
  expect(new Set(index.faces.map(face => face.personId)).size).toBe(2);
});
test('merging pending groups protects both sides from later automatic assignment', () => {
  const state = catalog(); state.photos.c = photo('c'); prepareFaces(state, 'c'); const reference = state.photos.c.faceIndex!;
  applyEmbeddings(state, 'c', reference.generation, { [reference.faces[0]!.id]: vector(0.1) });
  prepareFaces(state, 'a'); prepareFaces(state, 'b'); const a = state.photos.a!.faceIndex!; const b = state.photos.b!.faceIndex!;
  const target = b.faces[0]!.personId; mergePeople(state, a.faces[0]!.personId, target);
  for (const [id, index] of [['a', a], ['b', b]] as const) applyEmbeddings(state, id, index.generation, { [index.faces[0]!.id]: vector(0.1) });
  expect(a.faces[0]!.personId).toBe(target); expect(b.faces[0]!.personId).toBe(target);
});
