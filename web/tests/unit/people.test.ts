import { expect, test } from 'vitest';
import { applyEmbeddings, assignFace, bestMatch, consolidateDuplicates, decodeEmbedding, mergePeople, prepareFaces, renamePerson, retryFaces } from '../../src/core/people';
import type { Catalog, Photo } from '../../src/core/models';

function vector(value: number): string { const data = new Uint8Array(512); const view = new DataView(data.buffer); for (let i = 0; i < 128; i++) view.setFloat32(i * 4, value, true); return btoa(String.fromCharCode(...data)); }
function photo(id: string, count = 1): Photo { return { info: { id, fileName: 'person.jpg', mimeType: 'image/jpeg', width: 100, height: 100, size: 3, takenAt: 1700000000000, caption: '' }, importedAt: 1, favorite: false, archived: false, trashedAt: null, copies: {}, insights: { version: 1, faces: Array.from({ length: count }, (_, i) => ({ x: i * 0.3, y: 0.1, width: 0.2, height: 0.2 })) } }; }
function catalog(): Catalog { return { version: 4, device: { id: 'device-aaaaaaaa', name: 'Device' }, albums: {}, photos: { a: photo('a'), b: photo('b') }, people: {} }; }

test('consolidation repairs existing duplicate groups without merging faces in one photo or manual splits', () => {
  const state = catalog(); state.photos.a = photo('a', 2); state.photos.c = photo('c');
  for (const id of ['a', 'b', 'c']) {
    prepareFaces(state, id);
    const index = state.photos[id]!.faceIndex!; index.status = 'ready';
    index.faces.forEach(face => { face.embedding = vector(0.1); });
  }
  const separate = state.photos.c!.faceIndex!.faces[0]!; separate.manual = true;
  const retained = separate.personId;
  // Use distinct embeddings for the two people in the same photo.
  state.photos.a!.faceIndex!.faces[1]!.embedding = vector(0.3);
  consolidateDuplicates(state);
  const faces = state.photos.a!.faceIndex!.faces;
  expect(faces[0]!.personId).toBe(state.photos.b!.faceIndex!.faces[0]!.personId);
  expect(faces[0]!.personId).not.toBe(faces[1]!.personId);
  expect(separate.personId).toBe(retained);
  expect(Object.keys(state.people!)).toHaveLength(3);
});

test('ambiguous faces stay separate and invalid embeddings cannot match', () => {
  const a = decodeEmbedding(vector(0.1))!; const b = decodeEmbedding(vector(0.11))!;
  expect(bestMatch(a, new Map([['person-a', [a]]]))).toBe('person-a');
  expect(bestMatch(decodeEmbedding(vector(0.105))!, new Map([['person-a', [a]], ['person-b', [b]]]))).toBeUndefined();
  expect(decodeEmbedding(vector(NaN))).toBeUndefined(); expect(decodeEmbedding(vector(0))).toBeUndefined();
});

test('a close exemplar still matches when other views in its group are more distant', () => {
  const vector = (offset: number) => [offset, ...Array<number>(127).fill(0)];
  expect(bestMatch(vector(0.2), new Map([['person-a', [vector(0.3), vector(0.95), vector(0.95)]]]))).toBe('person-a');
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
