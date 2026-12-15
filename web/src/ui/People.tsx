import { useEffect, useMemo, useState } from 'react';
import { ArrowLeft, Merge, Pencil, Users } from 'lucide-react';
import type { Catalog, Photo } from '../core/models';
import type { IndexedFace, Person } from '../core/people';
import type { BrowserLibrary } from '../storage/library';
import { Modal, PhotoTile } from './components';

type Occurrence = { photo: Photo; face: IndexedFace };
type Group = { person: Person; faces: Occurrence[]; photos: Photo[] };
function groupsFor(catalog: Catalog): Group[] {
  const groups = new Map<string, Occurrence[]>();
  for (const photo of Object.values(catalog.photos)) {
    if (photo.trashedAt !== null || photo.archived) continue;
    for (const face of photo.faceIndex?.faces ?? []) {
      if (photo.faceIndex?.status === 'pending' && !face.manual) continue;
      const list = groups.get(face.personId) ?? []; list.push({ photo, face }); groups.set(face.personId, list);
    }
  }
  return [...groups].flatMap(([id, faces]) => {
    const person = catalog.people?.[id]; if (!person) return [];
    const photos = [...new Map(faces.map(item => [item.photo.info.id, item.photo])).values()].sort((a, b) => b.info.takenAt - a.info.takenAt);
    return [{ person, faces, photos }];
  }).sort((a, b) => Number(!a.person.name) - Number(!b.person.name) || a.person.name.localeCompare(b.person.name) || a.person.createdAt - b.person.createdAt);
}

export function FacePortrait({ photo, face, library }: Occurrence & { library: BrowserLibrary }) {
  const [image, setImage] = useState<{ uri: string; width: number; height: number }>();
  useEffect(() => {
    let active = true; let decoded: HTMLImageElement | undefined;
    void library.uri(photo.info.id).then(uri => {
      if (!uri || !active) return;
      decoded = new Image(); decoded.onload = () => { if (active) setImage({ uri, width: decoded!.naturalWidth, height: decoded!.naturalHeight }); }; decoded.src = uri;
    }).catch(() => {});
    return () => { active = false; if (decoded) decoded.onload = null; };
  }, [photo.info.id, library]);
  const box = face.box;
  return <span className="face-portrait">{image ? <svg viewBox={`${box.x * image.width} ${box.y * image.height} ${box.width * image.width} ${box.height * image.height}`} preserveAspectRatio="xMidYMid slice" aria-hidden="true"><image href={image.uri} width={image.width} height={image.height} /></svg> : <Users size={26} />}</span>;
}

export function PeoplePage({ library, catalog, open, query }: { library: BrowserLibrary; catalog: Catalog; open: (id: string, ids: string[]) => void; query: string }) {
  const groups = useMemo(() => groupsFor(catalog), [catalog]);
  const [selected, setSelected] = useState<string>(); const [naming, setNaming] = useState<string>(); const [merging, setMerging] = useState(false);
  const [target, setTarget] = useState(''); const [error, setError] = useState('');
  const group = groups.find(group => group.person.id === selected);
  const pending = Object.values(catalog.photos).filter(photo => photo.trashedAt === null && !!photo.insights?.faces.length && (!photo.faceIndex || photo.faceIndex.status === 'pending')).length;
  const failures = Object.values(catalog.photos).filter(photo => photo.trashedAt === null && photo.faceIndex?.status === 'error');
  return <section className="people-page">
    <p className="small muted">Groups are matched on this device. Name a person once to index their photos. Correct mistakes from a photo's face list.</p>
    {!!pending && <p role="status">Grouping faces · {pending} photo{pending === 1 ? '' : 's'} remaining</p>}
    {!!failures.length && <button className="button secondary" onClick={() => void Promise.all(failures.map(photo => library.retryFaces(photo.info.id))).catch(error => setError(String(error)))}>Retry matching {failures.length} photos</button>}
    {group ? <>
      <button className="back-link" onClick={() => setSelected(undefined)}><ArrowLeft size={16} />All people</button>
      <div className="person-heading"><FacePortrait {...group.faces[0]!} library={library} /><div><h2>{group.person.name || 'Unnamed person'}</h2><p>{group.photos.length} photos</p></div><button className="button secondary" onClick={() => setNaming(group.person.id)}><Pencil size={16} />{group.person.name ? 'Rename person' : 'Name person'}</button><button className="button secondary" disabled={groups.length < 2} onClick={() => { setTarget(''); setMerging(true); setError(''); }}><Merge size={16} />Merge people</button></div>
      <div className="photo-grid">{group.photos.map(photo => <PhotoTile key={photo.info.id} photo={photo} library={library} selected={false} open={() => open(photo.info.id, group.photos.map(photo => photo.info.id))} toggle={() => open(photo.info.id, group.photos.map(photo => photo.info.id))} />)}</div>
    </> : <div className="people-grid">{groups.filter(group => !query || group.person.name.toLocaleLowerCase().includes(query.toLocaleLowerCase()) || group.photos.some(photo => photo.info.fileName.toLocaleLowerCase().includes(query.toLocaleLowerCase()))).map(group => <button className="person-card" key={group.person.id} onClick={() => setSelected(group.person.id)}><FacePortrait {...group.faces[0]!} library={library} /><strong>{group.person.name || 'Unnamed person'}</strong><span>{group.photos.length} photo{group.photos.length === 1 ? '' : 's'}</span></button>)}{!groups.length && <p>{pending ? 'People will appear as face matching completes.' : 'Photos with detected faces will appear here after local indexing.'}</p>}</div>}
    {naming && <PersonEditor personId={naming} catalog={catalog} library={library} close={() => setNaming(undefined)} />}
    {merging && group && <Modal title="Merge people" close={() => setMerging(false)}><p>Move this person's faces into the selected group. The selected name is kept.</p><label className="field">Keep this person<select value={target} onChange={event => setTarget(event.target.value)}><option value="">Choose a person</option>{groups.filter(other => other.person.id !== group.person.id).map(other => <option key={other.person.id} value={other.person.id}>{other.person.name || 'Unnamed person'} · {other.photos.length} photos</option>)}</select></label>{error && <p role="alert">{error}</p>}<div className="modal-actions"><button className="button secondary" onClick={() => setMerging(false)}>Cancel</button><button className="button primary" disabled={!target} onClick={() => void library.mergePeople(group.person.id, target).then(() => { setSelected(target); setMerging(false); }).catch(error => setError(String(error)))}>Merge groups</button></div></Modal>}
    {!merging && error && <p role="alert">{error}</p>}
  </section>;
}

export function PersonEditor({ personId, photoId, faceId, library, catalog, close }: { personId: string; photoId?: string; faceId?: string; library: BrowserLibrary; catalog: Catalog; close: () => void }) {
  const person = catalog.people?.[personId]; const [name, setName] = useState(person?.name ?? ''); const [target, setTarget] = useState(''); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  async function save(action: () => Promise<void>) { setBusy(true); try { await action(); close(); } catch (error) { setError(error instanceof Error ? error.message : String(error)); } finally { setBusy(false); } }
  return <Modal title="Name this person" close={close}><form onSubmit={event => { event.preventDefault(); void save(() => library.renamePerson(personId, name)); }}><p className="dialog-copy">This name applies to the person's group and appears in local photo search.</p><label className="field">Person name<input autoFocus value={name} maxLength={80} onChange={event => setName(event.target.value)} placeholder="Enter a name" /></label><div className="modal-actions"><button type="button" className="button secondary" onClick={close}>Cancel</button><button className="button primary" disabled={busy || !name.trim()}>Save name</button></div></form>
    {photoId && faceId && <div className="face-correction"><h3>Wrong match?</h3><label className="field">Move face to<select value={target} onChange={event => setTarget(event.target.value)}><option value="">Choose a different person</option>{Object.values(catalog.people ?? {}).filter(other => other.id !== personId).sort((a, b) => a.name.localeCompare(b.name)).map(other => <option key={other.id} value={other.id}>{other.name || 'Unnamed person'}</option>)}</select></label><div className="modal-actions"><button className="button secondary" disabled={busy || !target} onClick={() => void save(() => library.assignFace(photoId, faceId, target))}>Move face</button><button className="button secondary" disabled={busy} onClick={() => void save(() => library.assignFace(photoId, faceId))}>This is someone else</button></div></div>}
    {error && <p role="alert" className="form-error">{error}</p>}
  </Modal>;
}

export function FacePeopleStrip({ photo, library, catalog }: { photo: Photo; library: BrowserLibrary; catalog: Catalog }) {
  const [editing, setEditing] = useState<string>(); const [error, setError] = useState(''); const index = photo.faceIndex;
  const face = index?.faces.find(face => face.id === editing);
  if (!photo.insights?.faces.length) return null;
  return <div className="face-people"><div className="face-people-heading"><strong>People in this photo</strong>{!index || index.status === 'pending' ? <span>Matching locally…</span> : index.error ? <button className="button subtle" onClick={() => void library.retryFaces(photo.info.id).catch(error => setError(String(error)))}>Retry face matching</button> : <span>Tap a face to name or correct it</span>}</div><div className="face-people-list">{index?.faces.map((face, position) => <button key={face.id} className="face-person-chip" aria-label={`Name face ${position + 1}: ${catalog.people?.[face.personId]?.name || 'Unnamed person'}`} onClick={() => setEditing(face.id)}><FacePortrait photo={photo} face={face} library={library} /><span>{catalog.people?.[face.personId]?.name || 'Add name'}</span></button>)}</div>{error && <p role="alert">{error}</p>}{face && <PersonEditor personId={face.personId} photoId={photo.info.id} faceId={face.id} library={library} catalog={catalog} close={() => setEditing(undefined)} />}</div>;
}
