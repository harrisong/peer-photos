import { limited, type Catalog, type FaceBox } from './models';

export const FACE_MODEL = 'faceapi-128-v1';
export type Person = { id: string; name: string; createdAt: number };
export type IndexedFace = { id: string; box: FaceBox; personId: string; embedding?: string | null; manual: boolean };
export type FaceIndex = { generation: string; model: string; faces: IndexedFace[]; status: 'pending' | 'ready' | 'error'; error?: string | null };
export function decodeEmbedding(encoded?: string | null): number[] | undefined {
  try {
    if (encoded?.length !== 684) return;
    const bytes = Uint8Array.from(atob(encoded), char => char.charCodeAt(0)); if (bytes.length !== 512) return;
    const view = new DataView(bytes.buffer); const vector = Array.from({ length: 128 }, (_, i) => view.getFloat32(i * 4, true));
    const norm = vector.reduce((sum, value) => sum + value * value, 0);
    return vector.every(value => Number.isFinite(value) && Math.abs(value) <= 2) && norm >= 0.01 && norm <= 64 ? vector : undefined;
  } catch { return; }
}
export function bestMatch(vector: number[], samples: Map<string, number[][]>, excluded = new Set<string>()): string | undefined {
  const ranked = [...samples].filter(([id]) => !excluded.has(id)).flatMap(([id, examples]) => {
    const distances = examples.slice(0, 8).map(example => Math.sqrt(vector.reduce((sum, value, i) => sum + (value - example[i]!) ** 2, 0))).sort((a, b) => a - b).slice(0, 3);
    return distances.length ? [{ id, score: (distances[0]! + distances.reduce((sum, value) => sum + value, 0) / distances.length) / 2 }] : [];
  }).sort((a, b) => a.score - b.score || a.id.localeCompare(b.id));
  const best = ranked[0]; return best && best.score <= 0.50 && (!ranked[1] || ranked[1].score - best.score >= 0.06) ? best.id : undefined;
}
export function prepareFaces(catalog: Catalog, photoId: string): void {
  const photo = catalog.photos[photoId]; if (!photo || photo.faceIndex || photo.trashedAt !== null) return;
  const faces = (photo.insights?.faces ?? []).slice(0, 32).map(box => ({ id: crypto.randomUUID(), box, personId: crypto.randomUUID(), manual: false }));
  if (!faces.length) return;
  catalog.people ??= {};
  for (const face of faces) catalog.people[face.personId] = { id: face.personId, name: '', createdAt: Date.now() };
  photo.faceIndex = { generation: crypto.randomUUID(), model: FACE_MODEL, faces, status: 'pending' };
}
export function applyEmbeddings(catalog: Catalog, photoId: string, generation: string, descriptors: Record<string, string | null>, error?: string): void {
  const photo = catalog.photos[photoId]; const index = photo?.faceIndex;
  if (!photo || !index || index.generation !== generation || index.model !== FACE_MODEL || index.status !== 'pending' || photo.trashedAt !== null) return;
  const samples = new Map<string, number[][]>();
  const existing = Object.values(catalog.photos).filter(other => other.info.id !== photoId && other.trashedAt === null && other.faceIndex?.model === FACE_MODEL).flatMap(other => other.faceIndex!.faces).sort((a, b) => Number(b.manual) - Number(a.manual) || a.id.localeCompare(b.id));
  for (const face of existing) {
    const vector = decodeEmbedding(face.embedding); if (!vector || !catalog.people?.[face.personId]) continue;
    const examples = samples.get(face.personId) ?? []; if (examples.length < 8) examples.push(vector); samples.set(face.personId, examples);
  }
  const used = new Set(index.faces.filter(face => face.manual || face.embedding).map(face => face.personId));
  for (const face of index.faces) {
    const encoded = descriptors[face.id] ?? face.embedding; const vector = decodeEmbedding(encoded);
    if (!face.manual && !face.embedding && vector) face.personId = bestMatch(vector, samples, used) ?? face.personId;
    face.embedding = vector ? encoded : null; used.add(face.personId);
  }
  index.status = error ? 'error' : 'ready'; index.error = error ? limited(error, 300) : null; prunePeople(catalog);
}
// Revisit automatic groups against established groups, without undoing
// corrections or combining two faces from the same photograph.
export function consolidateDuplicates(catalog: Catalog): void {
  const groups = new Map<string, { photoId: string; face: IndexedFace }[]>();
  for (const photo of Object.values(catalog.photos)) for (const face of photo.faceIndex?.faces ?? []) {
    const rows = groups.get(face.personId) ?? [];
    rows.push({ photoId: photo.info.id, face }); groups.set(face.personId, rows);
  }
  const samples = new Map<string, number[][]>();
  for (const [id, rows] of [...groups].sort((a, b) => b[1].length - a[1].length || a[0].localeCompare(b[0]))) {
    if (catalog.people?.[id]?.name || rows.some(row => row.face.manual)) continue;
    const vectors = rows.slice().sort((a, b) => a.face.id.localeCompare(b.face.id)).filter(row => {
      const photo = catalog.photos[row.photoId]!;
      return photo.trashedAt === null && photo.faceIndex?.model === FACE_MODEL && photo.faceIndex.status === 'ready';
    }).map(row => decodeEmbedding(row.face.embedding)).filter((v): v is number[] => !!v);
    if (!vectors.length) continue;
    if (vectors.length === rows.length) {
      const excluded = new Set(rows.flatMap(row => catalog.photos[row.photoId]!.faceIndex!.faces.map(face => face.personId)));
      const match = bestMatch(vectors[0]!, samples, excluded);
      if (match && vectors.slice(1).every(vector => bestMatch(vector, samples, excluded) === match)) {
        for (const row of rows) row.face.personId = match;
        continue;
      }
    }
    samples.set(id, vectors.slice(0, 8));
  }
  prunePeople(catalog);
}
export function renamePerson(catalog: Catalog, personId: string, name: string): void {
  const person = catalog.people?.[personId]; if (!person) throw new Error('Person no longer exists');
  if (!name.trim()) throw new Error('Enter a name'); person.name = limited(name.trim(), 80);
  for (const photo of Object.values(catalog.photos)) for (const face of photo.faceIndex?.faces ?? []) if (face.personId === personId) face.manual = true;
}
export function assignFace(catalog: Catalog, photoId: string, faceId: string, personId?: string, name = ''): void {
  const face = catalog.photos[photoId]?.faceIndex?.faces.find(face => face.id === faceId); if (!face) throw new Error('Face no longer exists');
  catalog.people ??= {};
  if (personId && !catalog.people[personId]) throw new Error('Person no longer exists');
  const target = personId ?? crypto.randomUUID();
  if (!personId) catalog.people[target] = { id: target, name: limited(name.trim(), 80), createdAt: Date.now() };
  face.personId = target; face.manual = true; prunePeople(catalog);
}
export function mergePeople(catalog: Catalog, source: string, target: string): void {
  if (source === target || !catalog.people?.[source] || !catalog.people[target]) throw new Error('Choose two different people');
  for (const photo of Object.values(catalog.photos)) for (const face of photo.faceIndex?.faces ?? []) if (face.personId === source || face.personId === target) { face.personId = target; face.manual = true; }
  delete catalog.people[source];
}
export function retryFaces(catalog: Catalog, photoId: string): void {
  const index = catalog.photos[photoId]?.faceIndex; if (!index) return prepareFaces(catalog, photoId);
  index.generation = crypto.randomUUID(); index.status = 'pending'; index.error = null;
}
export function prunePeople(catalog: Catalog): void {
  const used = new Set(Object.values(catalog.photos).flatMap(photo => photo.faceIndex?.faces.map(face => face.personId) ?? []));
  for (const [id, person] of Object.entries(catalog.people ?? {})) if (!person.name && !used.has(id)) delete catalog.people![id];
}
