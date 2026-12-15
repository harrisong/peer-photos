import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore, type FormEvent, type ReactNode } from 'react';
import { MapPin, ScanFace } from 'lucide-react';
import { Album as AlbumIcon, Archive, ArrowDownToLine, ArrowLeft, ArrowRight, Check, CheckCircle2, ChevronLeft, ChevronRight, CircleHelp, Copy, Download, Ellipsis, FolderDown, FolderPlus, Globe2, HardDrive, ImagePlus, Images, Info, Laptop, Link2, LoaderCircle, LockKeyhole, Menu, Pencil, Plus, Search, ShieldCheck, Smartphone, Star, Trash2, Upload, Users, Wifi, X, ZoomIn, ZoomOut } from 'lucide-react';
import { activeIds, errorMessage, formatBytes, limited, type Album, type Catalog, type Invitation, type Photo, type RelayConfig } from '../core/models';
import { invitationLink, parseInvitation } from '../core/invitations';
import { BrowserLibrary } from '../storage/library';
import type { SyncState } from '../core/sync';
import { AutomaticSync } from '../core/automatic';
import { AddPeople } from './AddPeople';
import { FolderSync } from '../storage/folder-sync';
import { FolderSettings } from './FolderSettings';
import { dateLabel, Empty, Modal, PhotoImage, PhotoTile } from './components';
import { InternetSettings } from './InternetSettings';
import { InsightIndexer } from '../storage/insights';
import { PhotoInsights } from './Insights';
import './insights.css';
import { FacePeopleStrip, PeoplePage } from './People';
import './people.css';
const Places = lazy(() => import('./Places'));

let opening: Promise<BrowserLibrary> | undefined;
type Tab = 'photos' | 'albums' | 'favorites' | 'archive' | 'trash' | 'sync' | 'storage' | 'faces' | 'places' | 'people';
type Notice = { text: string; error?: boolean };
type Dialog = { kind: 'map'; ids: string[] } | { kind: 'delete-everyone'; albumId: string; ids: string[] } | { kind: 'delete-album'; album: Album } | { kind: 'internet' } | { kind: 'join'; link?: string } | { kind: 'create' } | { kind: 'edit'; album: Album } | { kind: 'invite'; albumId: string } | { kind: 'choose'; albumId: string } | { kind: 'add-to-album'; ids: string[] } | { kind: 'delete'; ids: string[] };

export function App() {
  const [library, setLibrary] = useState<BrowserLibrary>(); const [error, setError] = useState('');
  useEffect(() => { opening ??= BrowserLibrary.open(); void opening.then(setLibrary).catch(error => setError(errorMessage(error))); }, []);
  if (error) return <div className="startup"><div className="brand"><BrandMark />PeerPhotos</div><h1>We couldn’t open your library</h1><p>{error}</p><p>Use a current browser over HTTPS or localhost, with site storage enabled.</p><button className="button primary" onClick={() => location.reload()}>Try again</button></div>;
  if (!library) return <div className="startup"><div className="brand"><BrandMark />PeerPhotos</div><LoaderCircle className="spin" /><p>Opening your local library…</p></div>;
  return <LibraryApp library={library} />;
}

function BrandMark() { return <img src={`${import.meta.env.BASE_URL}icon.svg`} width="34" height="34" alt="" aria-hidden="true" />; }

function LibraryApp({ library }: { library: BrowserLibrary }) {
  const { catalog } = useSyncExternalStore(library.subscribe, library.getSnapshot);
  const [automatic] = useState(() => new AutomaticSync(library));
  const [folders] = useState(() => new FolderSync(library));
  const [insights] = useState(() => new InsightIndexer(library));
  useEffect(() => { insights.start(); return () => insights.stop(); }, [insights]);
  const folderState = useSyncExternalStore(folders.subscribe, folders.getSnapshot);
  useEffect(() => { folders.start(); return () => folders.stop(); }, [folders]);
  const autoStates = useSyncExternalStore(automatic.subscribe, automatic.getSnapshot);
  useEffect(() => { automatic.start(); return () => automatic.stop(); }, [automatic]);
  const [tab, setTab] = useState<Tab>('photos'); const [albumId, setAlbumId] = useState<string>();
  const [syncAlbum, setSyncAlbum] = useState<string>(); const [query, setQuery] = useState('');
  const [selected, setSelected] = useState<Set<string>>(new Set()); const [viewer, setViewer] = useState<string>();
  const [viewerIds, setViewerIds] = useState<string[]>();
  const [dialog, setDialog] = useState<Dialog>(); const [notice, setNotice] = useState<Notice>();
  const openPhoto = useCallback((id: string, ids?: string[]) => { setDialog(undefined); setViewer(id); setViewerIds(ids); }, []);
  const [task, setTask] = useState(''); const [dragging, setDragging] = useState(false); const [navigation, setNavigation] = useState(false);
  const fileInput = useRef<HTMLInputElement>(null); const importAlbum = useRef<string | undefined>(undefined);
  const album = albumId ? catalog.albums[albumId] : undefined;
  const totalBytes = Object.values(catalog.photos).reduce((sum, photo) => sum + photo.info.size, 0);
  const favorites = Object.values(catalog.photos).filter(photo => photo.favorite && photo.trashedAt === null).length;
  const autoActive = Object.values(autoStates).find(state => state.phase === 'syncing' && catalog.albums[state.albumId ?? '']);
  const busy = !!autoActive;
  const shown = useMemo(() => Object.values(catalog.photos).filter(photo => {
    const visible = album ? photo.trashedAt === null && !!album.state.entries[photo.info.id]?.present : tab === 'trash' ? photo.trashedAt !== null : photo.trashedAt === null && (tab === 'favorites' ? photo.favorite : tab === 'archive' ? photo.archived : tab === 'faces' ? !!photo.insights?.faces.length && !photo.archived : !photo.archived);
    const albumNames = Object.values(catalog.albums).filter(album => album.state.entries[photo.info.id]?.present).map(album => album.state.title).join(' ');
    const peopleNames = photo.faceIndex?.faces.map(face => catalog.people?.[face.personId]?.name ?? '').join(' ') ?? '';
    return visible && (!query || `${photo.info.fileName} ${photo.info.caption} ${new Date(photo.info.takenAt).toLocaleDateString(undefined, { dateStyle: 'long' })} ${albumNames} ${peopleNames}`.toLocaleLowerCase().includes(query.toLocaleLowerCase()));
  }).sort((a, b) => b.info.takenAt - a.info.takenAt || a.info.id.localeCompare(b.info.id)), [catalog, album, tab, query]);
  const groups = useMemo(() => {
    const groups = new Map<string, Photo[]>();
    for (const photo of shown) { const day = new Date(photo.info.takenAt).toDateString(); const list = groups.get(day) ?? []; list.push(photo); groups.set(day, list); }
    return groups;
  }, [shown]);
  const gallery = !!album || ['photos', 'favorites', 'archive', 'trash', 'faces'].includes(tab);

  useEffect(() => {
    if (new URLSearchParams(location.hash.slice(1)).has('invite')) {
      const link = location.href; history.replaceState(null, '', location.pathname + location.search); setDialog({ kind: 'join', link });
    }
    const handler = () => { if (new URLSearchParams(location.hash.slice(1)).has('invite')) { const link = location.href; history.replaceState(null, '', location.pathname + location.search); setDialog({ kind: 'join', link }); } };
    window.addEventListener('hashchange', handler); return () => window.removeEventListener('hashchange', handler);
  }, []);
  useEffect(() => { if (!notice || notice.error) return; const timer = setTimeout(() => setNotice(undefined), 6000); return () => clearTimeout(timer); }, [notice]);
  useEffect(() => { setSelected(new Set()); }, [tab, albumId, query]);
  useEffect(() => {
    const visible = new Set(shown.map(photo => photo.info.id));
    setSelected(previous => { const next = new Set([...previous].filter(id => visible.has(id))); return next.size === previous.size ? previous : next; });
  }, [shown]);

  function navigate(next: Tab) { setTab(next); setAlbumId(undefined); setQuery(''); setNavigation(false); }
  function openAlbum(id: string) { setAlbumId(id); setTab('albums'); setQuery(''); setNavigation(false); }
  async function perform(action: () => Promise<unknown>, message?: string) {
    try { await action(); if (message) setNotice({ text: message }); }
    catch (error) { setNotice({ text: errorMessage(error), error: true }); }
  }
  function chooseImport(target = albumId) { importAlbum.current = target; fileInput.current?.click(); }
  async function importFiles(files: File[], target?: string) {
    if (task) return;
    setTask('Reading photos…');
    try {
      const result = await library.importFiles(files, target, setTask);
      setNotice(result.failed.length ? { text: `${result.count} photos saved. ${result.failed[0]}`, error: true } : { text: `${result.count} photo${result.count === 1 ? '' : 's'} saved on this laptop` });
    } catch (error) { setNotice({ text: errorMessage(error), error: true }); }
    finally { setTask(''); }
  }
  async function exportFolder(ids: string[]) {
    if (!ids.length || task) return;
    try { const promise = library.exportFolder(ids, setTask); setTask('Choose a folder…'); const name = await promise; setNotice({ text: `Saved ${ids.length} originals to ${name}` }); }
    catch (error) { if (!(error instanceof DOMException && error.name === 'AbortError')) setNotice({ text: errorMessage(error), error: true }); }
    finally { setTask(''); }
  }
  function toggle(id: string) { setSelected(previous => { const next = new Set(previous); if (next.has(id)) next.delete(id); else next.add(id); return next; }); }
  function startSync(id?: string) { setSyncAlbum(id ?? albumId); navigate('sync'); }
  const title = album?.state.title ?? ({ photos: 'Your photos', albums: 'Shared albums', favorites: 'Favorites', archive: 'Archive', trash: 'Trash', sync: 'Keep your memories close', storage: 'This laptop, your library', faces: 'Photos with faces', places: 'Places in your photos', people: 'People in your photos' } satisfies Record<Tab, string>)[tab];

  return <div className="app-layout">
    <aside className={`sidebar ${navigation ? 'open' : ''}`}>
      <a className="brand" href={import.meta.env.BASE_URL} onClick={event => { event.preventDefault(); navigate('photos'); }}><BrandMark />PeerPhotos<span className="web-label">WEB</span></a>
      <button className="button import-button" disabled={!!task} onClick={() => chooseImport(undefined)}><Plus size={21} />Add photos</button>
      <div className="nav-label">YOUR LIBRARY</div>
      <nav aria-label="Main navigation">
        <NavItem active={tab === 'photos'} icon={<Images />} label="Photos" onClick={() => navigate('photos')} />
        <NavItem active={tab === 'albums'} icon={<AlbumIcon />} label="Albums" count={Object.keys(catalog.albums).length} onClick={() => navigate('albums')} />
        <NavItem active={tab === 'favorites'} icon={<Star />} label="Favorites" count={favorites} onClick={() => navigate('favorites')} />
        <NavItem active={tab === 'faces'} icon={<ScanFace />} label="Faces" onClick={() => navigate('faces')} />
        <NavItem active={tab === 'people'} icon={<Users />} label="People" onClick={() => navigate('people')} />
        <NavItem active={tab === 'places'} icon={<MapPin />} label="Places" onClick={() => navigate('places')} />
        <NavItem active={tab === 'sync'} icon={<Globe2 />} label="Sync devices" trailing={busy && <span className="activity-dot" />} onClick={() => navigate('sync')} />
        <div className="nav-divider" />
        <NavItem active={tab === 'archive'} icon={<Archive />} label="Archive" onClick={() => navigate('archive')} />
        <NavItem active={tab === 'trash'} icon={<Trash2 />} label="Trash" onClick={() => navigate('trash')} />
      </nav>
      <div className="sidebar-bottom">
        <button className={`storage-shortcut ${tab === 'storage' ? 'active' : ''}`} onClick={() => navigate('storage')}><HardDrive size={20} /><span><strong>Stored on this laptop</strong><small>{formatBytes(totalBytes)} · {Object.keys(catalog.photos).length} originals</small></span><ChevronRight size={16} /></button>
        <div className="private-note"><LockKeyhole size={13} /> Yours, without the cloud.</div>
      </div>
    </aside>
    {navigation && <button className="nav-backdrop" aria-label="Close navigation" onClick={() => setNavigation(false)} />}
    <main className="main" onDragOver={event => { if (Array.from(event.dataTransfer.types).includes('Files')) { event.preventDefault(); setDragging(true); } }} onDragLeave={event => { if (!event.currentTarget.contains(event.relatedTarget as Node)) setDragging(false); }} onDrop={event => { event.preventDefault(); setDragging(false); void importFiles(Array.from(event.dataTransfer.files), albumId); }}>
      <header className="topbar">
        <button className="icon-button mobile-menu" aria-label="Open navigation" onClick={() => setNavigation(true)}><Menu /></button>
        <div className="search"><Search size={19} /><input aria-label="Search photos" placeholder="Search your photos, captions, dates, albums" value={query} onChange={event => { setQuery(event.target.value); if (!gallery) { setTab('photos'); setAlbumId(undefined); } }} />{query && <button className="icon-button" aria-label="Clear search" onClick={() => setQuery('')}><X size={17} /></button>}</div>
        <button className="top-join button subtle" onClick={() => setDialog({ kind: 'join' })}><Link2 size={18} />Join album</button>
        <button className="device-avatar" title={catalog.device.name} aria-label="Laptop storage settings" onClick={() => navigate('storage')}>{Array.from(catalog.device.name)[0]?.toLocaleUpperCase()}</button>
      </header>
      {(task || (busy && tab !== 'sync')) && <div className="work-banner" role="status"><LoaderCircle size={15} className="spin" /><span>{task || autoActive?.message}</span>{busy && <button onClick={() => navigate('sync')}>View sync <ArrowRight size={14} /></button>}</div>}
      {folderState.folder && ['permission', 'error'].includes(folderState.phase) && tab !== 'storage' && <div className="work-banner" role="status"><Info size={16} /><span>{folderState.message}</span><button onClick={() => navigate('storage')}>Folder settings</button></div>}
      <section className="content">
        {album && <button className="back-link" onClick={() => { setAlbumId(undefined); setQuery(''); }}><ArrowLeft size={16} />All albums</button>}
        <div className="page-heading"><div><div className="eyebrow">{album ? 'A STORY SHARED' : tab === 'sync' ? 'PHONE MEETS LAPTOP' : tab === 'storage' ? 'LOCAL BY DESIGN' : 'YOUR MEMORIES, TOGETHER'}</div><h1>{query ? 'Search results' : title}</h1><p>{album ? `${shown.length} saved here · ${activeIds(album.state).length} in album${album.state.description ? ` · ${album.state.description}` : ''}` : tab === 'photos' ? 'All the little moments. Right here, on your devices.' : tab === 'albums' ? 'Collect everyone’s perspective, one shared album at a time.' : tab === 'favorites' ? 'The ones worth coming back to.' : tab === 'archive' ? 'A quieter home for photos outside your timeline.' : tab === 'trash' ? 'Photos stay here until you restore or permanently delete them.' : tab === 'sync' ? 'Bring your phone’s photos home. Send your favorites back.' : 'Originals live in your browser profile, ready to view offline.'}</p></div>
          <div className="heading-actions">
            {album ? <><button className="button secondary" onClick={() => setDialog({ kind: 'choose', albumId: album.state.id })}><ImagePlus size={17} />In PeerPhotos</button><button className="button secondary" onClick={() => setDialog({ kind: 'invite', albumId: album.state.id })}><Users size={17} />Add people</button><button className="button primary" onClick={() => startSync(album.state.id)}><Globe2 size={17} />Sync album</button><button className="icon-button" aria-label="Edit album" onClick={() => setDialog({ kind: 'edit', album })}><Pencil size={18} /></button></> : tab === 'albums' ? <button className="button primary" onClick={() => setDialog({ kind: 'create' })}><Plus size={18} />New album</button> : gallery && tab !== 'trash' ? <button className="button primary" disabled={!!task} onClick={() => chooseImport()}><Upload size={17} />Import photos</button> : null}
          </div>
        </div>

        {album && <div className="panel album-status"><p role="status">{!album.trystero && !album.webrtc && !album.relay ? 'Set up internet sharing in Add people' : autoStates[album.state.id]?.message ?? 'Waiting for another device'}</p><button className="button subtle danger" onClick={() => setDialog({ kind: 'delete-album', album })}><Trash2 size={16} />Delete album</button></div>}
        {gallery ? <>
          {selected.size > 0 && <div className="selection-bar"><button className="icon-button" aria-label="Clear selection" onClick={() => setSelected(new Set())}><X size={18} /></button><strong>{selected.size} selected</strong><div className="selection-actions">
            {tab === 'trash' ? <><button className="button subtle" onClick={() => void perform(() => library.changePhotos([...selected], { trashedAt: null }), 'Photos restored')}><Archive size={17} />Restore</button><button className="button subtle danger" onClick={() => setDialog({ kind: 'delete', ids: [...selected] })}><Trash2 size={17} />Delete permanently</button></> : <>
              <button className="button subtle" onClick={() => setDialog({ kind: 'add-to-album', ids: [...selected] })}><FolderPlus size={17} />Add to album</button>
              <button className="icon-button" aria-label="Favorite selected photos" onClick={() => void perform(() => library.changePhotos([...selected], { favorite: true }), 'Added to favorites')}><Star size={18} /></button>
              <button className="icon-button" aria-label="Export selected originals" onClick={() => void exportFolder([...selected])}><FolderDown size={19} /></button>
              {album && <button className="button subtle" onClick={() => void perform(() => library.changeMembership(album.state.id, [...selected], false), 'Removed from album')}>Remove from album</button>}
              {album && <button className="button subtle danger" onClick={() => setDialog({ kind: 'delete-everyone', albumId: album.state.id, ids: [...selected] })}>Delete for everyone</button>}
              <button className="icon-button" aria-label="Move selected photos to trash" onClick={() => void perform(() => library.changePhotos([...selected], { trashedAt: Date.now() }), 'Moved to trash')}><Trash2 size={18} /></button>
            </>}
          </div></div>}
          {shown.length === 0 ? <Empty icon={query ? <Search size={44} /> : album ? <AlbumIcon size={44} /> : tab === 'trash' ? <Trash2 size={44} /> : tab === 'favorites' ? <Star size={44} /> : <Images size={44} />} title={query ? 'No memories found just yet' : album ? 'Every shared story starts somewhere' : tab === 'trash' ? 'Nothing in the trash' : tab === 'favorites' ? 'A place for your favorites' : tab === 'archive' ? 'Your archive is empty' : 'Make yourself at home'} action={!query && tab === 'photos' ? <div className="empty-buttons"><button className="button primary" onClick={() => chooseImport()}><Plus size={18} />Add your first photos</button><button className="button secondary" onClick={() => setDialog({ kind: 'join' })}><Link2 size={17} />Join a shared album</button></div> : album ? <button className="button primary" onClick={() => startSync(album.state.id)}><Globe2 size={17} />Sync with another device</button> : undefined}>
            {query ? 'Try a filename, a date, a caption, or the name of an album.' : album ? 'Add photos from this laptop, or sync with a member who has already saved some. Both apps need to be open.' : tab === 'trash' ? 'Photos you move to trash will appear here. You can restore them anytime before permanent deletion.' : tab === 'favorites' ? 'Tap the star on any photo to keep it close.' : tab === 'archive' ? 'Archive a photo to keep it in your library, outside the main timeline.' : 'Bring over your phone’s photos or add some from your laptop. Your originals stay local. Your albums bring people together.'}
          </Empty> : <div className="timeline">{Array.from(groups, ([day, photos]) => <section className="date-group" key={day}><h2>{dateLabel(photos[0]!.info.takenAt)}<span>{photos.length}</span></h2><div className="photo-grid">{photos.map(photo => <PhotoTile key={photo.info.id} photo={photo} library={library} selected={selected.has(photo.info.id)} choosing={selected.size > 0} open={() => openPhoto(photo.info.id)} toggle={() => toggle(photo.info.id)} />)}</div></section>)}</div>}
          {tab === 'photos' && !query && <div className="library-footer"><ShieldCheck size={16} />{shown.length ? `${shown.length} photos saved locally. ` : ''}No photo uploads to a cloud library.</div>}
        </> : tab === 'albums' ? <>
          <div className="album-intro"><div className="intro-icon"><Users size={25} /></div><div><strong>Same moments. More perspectives.</strong><p>Create an album, share its link, and sync with the people who were there.</p></div><button className="button subtle" onClick={() => setDialog({ kind: 'join' })}>Have an invite? <ArrowRight size={16} /></button></div>
          {Object.values(catalog.albums).length ? <div className="album-grid">{Object.values(catalog.albums).sort((a, b) => b.state.createdAt - a.state.createdAt).map(album => {
            const photos = activeIds(album.state).map(id => catalog.photos[id]).filter((photo): photo is Photo => !!photo && photo.trashedAt === null).sort((a, b) => b.info.takenAt - a.info.takenAt);
            return <button className="album-card" key={album.state.id} onClick={() => openAlbum(album.state.id)}><div className={`album-cover ${photos.length > 1 ? 'mosaic' : ''}`}>{photos.length ? photos.slice(0, 4).map(photo => <div key={photo.info.id}><PhotoImage photo={photo} library={library} /></div>) : <AlbumIcon size={43} />}<span className="cover-badge"><Users size={14} />Shared</span></div><strong>{album.state.title}</strong><span>{photos.length} saved here · {activeIds(album.state).length} in album</span></button>;
          })}<button className="new-album-card" onClick={() => setDialog({ kind: 'create' })}><span><Plus size={30} /></span>Create an album</button></div> : <Empty icon={<AlbumIcon size={44} />} title="Start a story together" action={<button className="button primary" onClick={() => setDialog({ kind: 'create' })}><Plus size={18} />Create an album</button>}>Weekend trips, family traditions, everyday things. There’s an album waiting to happen.</Empty>}
        </> : tab === 'people' ? <PeoplePage library={library} catalog={catalog} query={query} open={openPhoto} /> : tab === 'places' ? <Suspense fallback={<p>Opening map…</p>}><Places photos={shown} open={openPhoto} /></Suspense> : tab === 'sync' ? <SyncPage library={library} catalog={catalog} automatic={automatic} initialAlbumId={syncAlbum} invite={id => setDialog({ kind: 'invite', albumId: id })} join={() => setDialog({ kind: 'join' })} create={() => setDialog({ kind: 'create' })} /> : <div className="settings-stack"><FolderSettings folders={folders} /><section className="panel"><h2>Internet sharing</h2><p>{catalog.internet ? 'Saved connection · Used for new albums' : 'Trystero discovery is ready for new albums'}</p><button className="button secondary" onClick={() => setDialog({ kind: 'internet' })}>{catalog.internet ? 'Edit internet sharing' : 'Set up internet sharing'}</button></section><StoragePage library={library} catalog={catalog} bytes={totalBytes} exportAll={() => void exportFolder(Object.keys(catalog.photos))} perform={perform} /></div>}
      </section>
      {dragging && <div className="drop-overlay"><Upload size={48} /><h2>Drop your photos here</h2><p>{album ? `Add them to ${album.state.title}` : 'Save originals in your laptop library'}</p></div>}
    </main>
    <input ref={fileInput} id="import-photos" type="file" accept="image/jpeg,image/png,image/webp,image/heic,image/heif,image/gif,image/avif,.heic,.heif,video/mp4,video/quicktime,video/webm,video/3gpp,video/x-matroska,video/x-m4v,.mp4,.mov,.webm,.m4v,.3gp,.mkv" multiple hidden onChange={event => { const files = Array.from(event.target.files ?? []); event.target.value = ''; if (files.length) void importFiles(files, importAlbum.current); }} />
    {notice && <div className={`toast ${notice.error ? 'error' : ''}`} role={notice.error ? 'alert' : 'status'}>{notice.error ? <Info size={19} /> : <CheckCircle2 size={19} />}<span>{notice.text}</span><button className="icon-button" aria-label="Dismiss message" onClick={() => setNotice(undefined)}><X size={16} /></button></div>}
    {viewer && shown.some(photo => photo.info.id === viewer) && catalog.photos[viewer] && <PhotoViewer library={library} catalog={catalog} photo={catalog.photos[viewer]!} ids={viewerIds?.filter(id => !!catalog.photos[id] && catalog.photos[id].trashedAt === null) ?? shown.map(photo => photo.info.id)} albumId={albumId} navigate={setViewer} close={() => setViewer(undefined)} perform={perform} add={id => setDialog({ kind: 'add-to-album', ids: [id] })} remove={id => { setViewer(undefined); setDialog({ kind: 'delete', ids: [id] }); }} map={id => { setViewer(undefined); setDialog({ kind: 'map', ids: [id] }); }} purge={id => { if (albumId) { setViewer(undefined); setDialog({ kind: 'delete-everyone', albumId, ids: [id] }); } }} />}
    {dialog?.kind === 'map' && <Modal title="Image GPS location" wide close={() => setDialog(undefined)}><Suspense fallback={<p>Opening map…</p>}><Places photos={dialog.ids.map(id => catalog.photos[id]).filter((photo): photo is Photo => !!photo)} open={openPhoto} /></Suspense></Modal>}
    {dialog?.kind === 'join' && <JoinDialog library={library} initial={dialog.link ?? ''} close={() => setDialog(undefined)} joined={id => { setDialog(undefined); openAlbum(id); setNotice({ text: 'Album joined. Photos sync while your apps are open.' }); }} />}
    {dialog?.kind === 'internet' && <InternetSettings library={library} close={() => setDialog(undefined)} />}
    {dialog?.kind === 'delete-album' && <Modal title={`Delete ${dialog.album.state.title}?`} close={() => setDialog(undefined)}><p className="dialog-copy">Remove this album from this device and stop its sync. Originals stay in your library; other members keep their album.</p><div className="modal-actions"><button className="button secondary" onClick={() => setDialog(undefined)}>Cancel</button><button className="button danger-solid" onClick={() => void perform(async () => { await library.deleteAlbum(dialog.album.state.id); setDialog(undefined); navigate('albums'); }, 'Album deleted. Originals kept in your library.')}>Delete album</button></div></Modal>}
    {(dialog?.kind === 'create' || dialog?.kind === 'edit') && <AlbumDialog album={dialog.kind === 'edit' ? dialog.album : undefined} close={() => setDialog(undefined)} save={async (title, description) => { if (dialog.kind === 'edit') await library.editAlbum(dialog.album.state.id, title, description); else { const id = await library.createAlbum(title); if (description) await library.editAlbum(id, title, description); openAlbum(id); } setDialog(undefined); }} />}
    {dialog?.kind === 'invite' && catalog.albums[dialog.albumId] && <AddPeople album={catalog.albums[dialog.albumId]!} library={library} close={() => setDialog(undefined)} copied={() => setNotice({ text: 'Invitation copied' })} />}
    {dialog?.kind === 'choose' && <ChoosePhotos library={library} photos={Object.values(catalog.photos).filter(photo => photo.trashedAt === null)} close={() => setDialog(undefined)} save={async ids => { await library.changeMembership(dialog.albumId, ids, true); setDialog(undefined); }} />}
    {dialog?.kind === 'add-to-album' && <Modal title="Add to an album" close={() => setDialog(undefined)}><div className="album-options">{Object.values(catalog.albums).map(album => <button key={album.state.id} className="album-option" onClick={() => void perform(async () => { await library.changeMembership(album.state.id, dialog.ids, true); setDialog(undefined); }, 'Added to album')}><AlbumIcon size={20} /><span>{album.state.title}</span><ChevronRight size={18} /></button>)}{!Object.keys(catalog.albums).length && <p className="muted">Create an album in the Albums tab first.</p>}</div></Modal>}
    {dialog?.kind === 'delete' && <Modal title="Delete these originals permanently?" close={() => setDialog(undefined)}><p className="dialog-copy">This removes {dialog.ids.length} original{dialog.ids.length > 1 ? 's' : ''} from this browser’s library. Other members keep their copies. An album may download the photos again on a later sync.</p><div className="modal-actions"><button className="button secondary" onClick={() => setDialog(undefined)}>Cancel</button><button className="button danger-solid" onClick={() => void perform(async () => { await library.deletePhotos(dialog.ids); setSelected(new Set()); setDialog(undefined); }, 'Local originals deleted')}>Delete permanently</button></div></Modal>}
    {dialog?.kind === 'delete-everyone' && <Modal title="Delete for everyone?" close={() => setDialog(undefined)}><p className="dialog-copy">Permanently remove {dialog.ids.length} item{dialog.ids.length > 1 ? 's' : ''} from this shared album. Updated members remove them and unneeded PeerPhotos copies when they reconnect.</p><p className="dialog-copy">Other albums, independently kept copies, gallery originals and exports stay. These originals cannot be re-added to this album. All members need PeerPhotos 0.7.0 or newer.</p><div className="modal-actions"><button className="button secondary" onClick={() => setDialog(undefined)}>Cancel</button><button className="button danger-solid" onClick={() => void perform(async () => { await library.deleteForEveryone(dialog.albumId, dialog.ids); setSelected(new Set()); setDialog(undefined); }, 'Deleted here. The deletion will reach members when they reconnect.')}>Delete for everyone</button></div></Modal>}
  </div>;
}

function NavItem({ active, icon, label, count, trailing, onClick }: { active: boolean; icon: ReactNode; label: string; count?: number; trailing?: ReactNode; onClick: () => void }) { return <button className={`nav-item ${active ? 'active' : ''}`} onClick={onClick} aria-current={active ? 'page' : undefined}>{icon}<span>{label}</span>{!!count && <small>{count}</small>}{trailing}</button>; }

function JoinDialog({ library, initial, close, joined }: { library: BrowserLibrary; initial: string; close: () => void; joined: (id: string) => void }) {
  const [link, setLink] = useState(initial); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  let invitation: Invitation | undefined; try { invitation = parseInvitation(link); } catch { /* Preview only after a valid invitation. */ }
  async function submit(event: FormEvent) { event.preventDefault(); setBusy(true); try { joined(await library.join(parseInvitation(link))); } catch (error) { setError(errorMessage(error)); } finally { setBusy(false); } }
  return <Modal title="Join a shared album" close={close}><form onSubmit={submit}>
    <p className="dialog-copy">Join with one tap. Connection settings are included, and photos sync while your apps are open.</p>
    <label className="field">Album invitation<textarea autoFocus value={link} onChange={event => { setLink(event.target.value); setError(''); }} placeholder="Paste an album invitation" rows={3} required /></label>
    {invitation && <div className="invite-preview"><AlbumIcon size={26} /><div><strong>{invitation.album.title}</strong><small>{invitation.webrtc || invitation.relay ? 'Internet connection included' : 'Internet connection setup needed'}</small></div></div>}
    <p className="form-note"><LockKeyhole size={15} />Anyone with this link can join and contribute.</p>{error && <p className="form-error" role="alert">{error}</p>}
    <div className="modal-actions"><button type="button" className="button secondary" onClick={close}>Cancel</button><button className="button primary" disabled={busy || !invitation}>{busy && <LoaderCircle size={17} className="spin" />}Join album</button></div>
    {invitation && <a className="mobile-app-link" href={invitationLink({ state: invitation.album, secret: invitation.secret, relay: invitation.relay, webrtc: invitation.webrtc, trystero: invitation.trystero, peers: {} })}>Open this invitation in the phone app <ArrowRight size={14} /></a>}
  </form></Modal>;
}

function AlbumDialog({ album, close, save }: { album?: Album; close: () => void; save: (title: string, description: string) => Promise<void> }) {
  const [title, setTitle] = useState(album?.state.title ?? ''); const [description, setDescription] = useState(album?.state.description ?? ''); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  return <Modal title={album ? 'Edit album' : 'Create a shared album'} close={close}><form onSubmit={event => { event.preventDefault(); setBusy(true); void save(title, description).catch(error => { setError(errorMessage(error)); setBusy(false); }); }}><p className="dialog-copy">Give your shared story a name. You can invite others and add photos whenever you’re ready.</p><label className="field">Album name<input autoFocus required maxLength={120} value={title} placeholder="A weekend to remember" onChange={event => setTitle(event.target.value)} /></label><label className="field">Description <span className="optional">Optional</span><textarea maxLength={1000} value={description} placeholder="The people, the place, the little things." onChange={event => setDescription(event.target.value)} rows={3} /></label>{error && <p className="form-error" role="alert">{error}</p>}<div className="modal-actions"><button type="button" className="button secondary" onClick={close}>Cancel</button><button className="button primary" disabled={busy || !title.trim()}>{album ? 'Save changes' : 'Create album'}</button></div></form></Modal>;
}

function ChoosePhotos({ library, photos, close, save }: { library: BrowserLibrary; photos: Photo[]; close: () => void; save: (ids: string[]) => Promise<void> }) {
  const [selected, setSelected] = useState(new Set<string>()); const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  function toggle(id: string) { setSelected(previous => { const next = new Set(previous); if (next.has(id)) next.delete(id); else next.add(id); return next; }); }
  return <Modal title="Add photos from your library" wide close={close}><p className="dialog-copy">{selected.size} selected</p><div className="choose-grid photo-grid">{photos.sort((a, b) => b.info.takenAt - a.info.takenAt).map(photo => <PhotoTile key={photo.info.id} photo={photo} library={library} selected={selected.has(photo.info.id)} choosing toggle={() => toggle(photo.info.id)} open={() => toggle(photo.info.id)} />)}</div>{!photos.length && <p className="dialog-copy">Import a few photos first, then add them to this album.</p>}{error && <p className="form-error">{error}</p>}<div className="modal-actions"><button className="button secondary" onClick={close}>Cancel</button><button className="button primary" disabled={!selected.size || busy} onClick={() => { setBusy(true); void save([...selected]).catch(error => { setError(errorMessage(error)); setBusy(false); }); }}>Add {selected.size || ''} photos</button></div></Modal>;
}

function SyncPage({ library, catalog, automatic, initialAlbumId, invite, join, create }: { library: BrowserLibrary; catalog: Catalog; automatic: AutomaticSync; initialAlbumId?: string; invite: (id: string) => void; join: () => void; create: () => void }) {
  const autoStates = useSyncExternalStore(automatic.subscribe, automatic.getSnapshot);
  const albums = Object.values(catalog.albums).sort((a, b) => a.state.title.localeCompare(b.state.title));
  const [selected, setSelected] = useState(initialAlbumId ?? albums[0]?.state.id ?? '');
  const album = catalog.albums[selected] ?? albums[0];
  const state: SyncState = (album && autoStates[album.state.id]) || { phase: 'idle', message: 'Waiting for another device', sent: 0, received: 0, bytesSent: 0, bytesReceived: 0 };
  const [editing, setEditing] = useState(false);
  const busy = state.phase === 'syncing';
  useEffect(() => { setEditing(false); }, [album?.state.id]);
  return <div className="sync-layout"><div className="sync-main-card"><div className="device-connection"><div><Smartphone size={37} /><span>Your phone</span></div><span className={`connection-line ${busy ? 'moving' : ''}`}><LockKeyhole size={17} /></span><div className="laptop-device"><Laptop size={44} /><span>This laptop</span></div></div><h2>Same memories. Every device.</h2><p className="sync-intro">Save a complete copy of your shared album on this laptop. Transfers are encrypted, and only missing originals are sent.</p>
    {!album ? <div className="sync-get-started"><p>Create or join a shared album to get started.</p><button className="button primary" onClick={join}><Link2 size={17} />Join an album</button><button className="button secondary" onClick={create}><Plus size={17} />Create an album</button></div> : <>
      <label className="field">Album to synchronize<select value={album.state.id} disabled={busy} onChange={event => setSelected(event.target.value)}>{albums.map(album => <option key={album.state.id} value={album.state.id}>{album.state.title}</option>)}</select></label>
      <div className="relay-summary"><Globe2 size={21} /><div><strong>{album.trystero ? 'Trystero · automatic peer discovery' : album.webrtc?.localOnly ? 'Offline Wi-Fi · local WebRTC' : album.webrtc ? 'Legacy WebRTC · Metered' : album.relay ? new URL(album.relay.url).hostname : 'Set up sharing'}</strong><small>{album.trystero ? 'Encrypted discovery · peer-to-peer originals' : album.webrtc?.localOnly ? 'Direct local transfer · no internet services' : album.webrtc ? 'Automatic direct connection with TURN fallback' : album.relay ? 'Self-hosted relay · end-to-end encrypted media' : 'Choose Trystero or offline Wi-Fi.'}</small></div><button className="button subtle" disabled={busy} onClick={() => setEditing(true)}>{album.trystero || album.relay || album.webrtc ? 'Edit' : 'Set up'}</button></div>
      {editing && <InternetSettings album={album} library={library} close={() => setEditing(false)} />}
      <div className={`sync-status ${state.phase === 'error' ? 'failed' : state.phase === 'complete' ? 'complete' : ''}`} role="status">{busy ? <LoaderCircle size={23} className="spin" /> : state.phase === 'complete' ? <CheckCircle2 size={23} /> : state.phase === 'error' ? <Info size={23} /> : <ShieldCheck size={23} />}<div><strong>{state.message}</strong><span>{state.sent} sent · {state.received} received{state.bytesReceived + state.bytesSent > 0 ? ` · ${formatBytes(state.bytesReceived + state.bytesSent)} transferred` : ''}</span></div></div>
      <div className="sync-controls"><button className={`button ${busy ? 'secondary' : 'primary'}`} disabled={!album.trystero && !album.relay && !album.webrtc} onClick={() => busy ? automatic.cancel(album.state.id) : automatic.retry(album.state.id)}>{busy ? <><X size={17} />Cancel sync</> : <><Globe2 size={18} />Sync now</>}</button><button className="button secondary" onClick={() => invite(album.state.id)}><Link2 size={17} />Share invitation</button></div>
    </>}
  </div><aside className="sync-guide"><div className="guide-heading"><CircleHelp size={20} /><h3>Sharing made simple</h3></div><ol><li><strong>Set up once</strong><p>Save your internet connection in Storage. New albums reuse it.</p></li><li><strong>Add people</strong><p>Share the album invitation or show its QR code. Friends tap Join.</p></li><li><strong>Keep the apps open</strong><p>Albums sync automatically as members become available. No switch or extra step is needed.</p></li></ol><div className="guide-note"><LockKeyhole size={19} /><p>WebRTC connects directly when possible. TURN forwards encrypted data when needed. Provider usage limits apply.</p></div></aside></div>;
}

function StoragePage({ library, catalog, bytes, exportAll, perform }: { library: BrowserLibrary; catalog: Catalog; bytes: number; exportAll: () => void; perform: (action: () => Promise<unknown>, message?: string) => Promise<void> }) {
  const [name, setName] = useState(catalog.device.name); const [persistent, setPersistent] = useState<boolean>(); const [quota, setQuota] = useState(0); const [persistenceMessage, setPersistenceMessage] = useState('');
  useEffect(() => { void navigator.storage?.persisted?.().then(setPersistent); void navigator.storage?.estimate?.().then(estimate => setQuota(estimate.quota ?? 0)); }, [bytes]);
  return <div className="storage-layout"><section className="panel"><div className="panel-icon"><HardDrive size={28} /></div><h2>Your originals live here</h2><div className="storage-number">{formatBytes(bytes)}</div><p>{Object.keys(catalog.photos).length} original photos in this browser profile</p><div className="capacity-track"><span style={{ width: `${quota ? Math.max(2, Math.min(100, bytes / quota * 100)) : 2}%` }} /></div><p className="small muted">{quota ? `Up to ${formatBytes(quota)} currently reported by your browser. ` : ''}Available space is managed by the browser and operating system.</p><button className="button primary" disabled={!Object.keys(catalog.photos).length} onClick={exportAll}><FolderDown size={18} />Export originals to a folder</button><p className="small muted">Folder export works in Chrome and Edge. Individual photo downloads work in other browsers too.</p></section><div className="storage-details"><section className="panel"><h2><Laptop size={22} />Your laptop’s name</h2><p>This is how other album members see this copy of PeerPhotos.</p><form onSubmit={event => { event.preventDefault(); void perform(() => library.renameDevice(name), 'Laptop name updated'); }}><label className="field">Device name<input maxLength={80} value={name} onChange={event => setName(event.target.value)} /></label><button className="button secondary">Save name</button></form></section><section className="panel"><h2><ShieldCheck size={22} />Keep your local library</h2><p>Photos stay available after closing or reloading the app. Clearing this site’s data, deleting this browser profile, or using private browsing can remove your library.</p><div className="persistence"><span className={`status-dot ${persistent ? 'green' : ''}`} />{persistent === true ? 'Persistent storage granted' : 'Browser-managed storage'}</div><button className="button secondary" disabled={persistent === true} onClick={() => void perform(async () => { const granted = await navigator.storage?.persist?.(); setPersistent(!!granted); setPersistenceMessage(granted ? 'Your browser granted persistent storage.' : 'Your browser did not grant persistent storage. Export originals to keep another copy.'); })}><ShieldCheck size={17} />{persistent ? 'Storage protection active' : 'Request storage protection'}</button>{persistenceMessage && <p className="small" role="status">{persistenceMessage}</p>}<p className="small muted">Persistent storage reduces automatic eviction. It cannot prevent deliberate site-data deletion. Export gives you ordinary files outside this browser.</p></section><div className="local-promise"><LockKeyhole size={19} /><div><strong>Local files. Shared memories.</strong><p>No accounts, analytics, or cloud photo storage. Your shared-album keys and local originals stay in this site’s browser storage.</p></div></div></div></div>;
}

function PhotoViewer({ library, catalog, photo, ids, albumId, navigate, close, perform, add, remove, purge, map }: { library: BrowserLibrary; catalog: Catalog; photo: Photo; ids: string[]; albumId?: string; navigate: (id: string) => void; close: () => void; perform: (action: () => Promise<unknown>, message?: string) => Promise<void>; add: (id: string) => void; remove: (id: string) => void; purge: (id: string) => void; map: (id: string) => void }) {
  const [details, setDetails] = useState(false); const [caption, setCaption] = useState(photo.info.caption); const [zoom, setZoom] = useState(1); const [pan, setPan] = useState({ x: 0, y: 0 });
  const drag = useRef<{ x: number; y: number } | undefined>(undefined); const index = ids.indexOf(photo.info.id);
  useEffect(() => { setCaption(photo.info.caption); setZoom(1); setPan({ x: 0, y: 0 }); }, [photo.info.id, photo.info.caption]);
  useEffect(() => {
    const handler = (event: KeyboardEvent) => {
      if ((event.target as HTMLElement).matches('input,textarea,select')) return;
      if (event.key === 'ArrowLeft' && index > 0) navigate(ids[index - 1]!);
      if (event.key === 'ArrowRight' && index < ids.length - 1) navigate(ids[index + 1]!);
    };
    document.addEventListener('keydown', handler); return () => document.removeEventListener('keydown', handler);
  }, [index, ids, navigate]);
  return <Modal title={photo.info.fileName} close={close} wide className="viewer">
    <div className="viewer-toolbar"><span>{new Date(photo.info.takenAt).toLocaleDateString(undefined, { dateStyle: 'long' })}</span><div>
      <button className={`icon-button ${photo.favorite ? 'starred' : ''}`} aria-label={photo.favorite ? 'Remove favorite' : 'Favorite photo'} onClick={() => void perform(() => library.changePhotos([photo.info.id], { favorite: !photo.favorite }))}><Star size={20} fill={photo.favorite ? 'currentColor' : 'none'} /></button>
      <button className="icon-button" aria-label="Download original" onClick={() => void perform(() => library.download(photo.info.id))}><Download size={21} /></button>
      <button className="icon-button" aria-label="Add photo to album" onClick={() => add(photo.info.id)}><FolderPlus size={21} /></button>
      <button className={`icon-button ${details ? 'active' : ''}`} aria-label="Photo details" onClick={() => setDetails(!details)}><Info size={21} /></button>
    </div></div>
    <PhotoInsights photo={photo} map={() => map(photo.info.id)} retry={() => void perform(() => library.resetInsights(photo.info.id))} />
    <FacePeopleStrip photo={photo} library={library} catalog={catalog} />
    <div className="viewer-body"><div className="viewer-image-area">
      <div className={`zoom-area ${zoom > 1 ? 'zoomed' : ''}`} onDoubleClick={() => { setZoom(zoom > 1 ? 1 : 2); setPan({ x: 0, y: 0 }); }} onPointerDown={event => { if (zoom <= 1 || event.button !== 0) return; event.currentTarget.setPointerCapture(event.pointerId); drag.current = { x: event.clientX - pan.x, y: event.clientY - pan.y }; }} onPointerMove={event => { if (!drag.current) return; const rect = event.currentTarget.getBoundingClientRect(); setPan({ x: Math.max(-rect.width * (zoom - 1) / 2, Math.min(rect.width * (zoom - 1) / 2, event.clientX - drag.current.x)), y: Math.max(-rect.height * (zoom - 1) / 2, Math.min(rect.height * (zoom - 1) / 2, event.clientY - drag.current.y)) }); }} onPointerUp={() => { drag.current = undefined; }} onPointerCancel={() => { drag.current = undefined; }}>
        <div className="zoom-image" style={{ transform: `translate(${pan.x}px, ${pan.y}px) scale(${zoom})` }}><PhotoImage photo={photo} library={library} full /></div>
      </div>
      {index > 0 && <button className="viewer-prev" aria-label="Previous photo" onClick={() => navigate(ids[index - 1]!)}><ChevronLeft /></button>}{index < ids.length - 1 && <button className="viewer-next" aria-label="Next photo" onClick={() => navigate(ids[index + 1]!)}><ChevronRight /></button>}
      <div className="zoom-controls"><button aria-label="Zoom out" disabled={zoom <= 1} onClick={() => { setZoom(Math.max(1, zoom - 0.5)); setPan({ x: 0, y: 0 }); }}><ZoomOut size={18} /></button><button onClick={() => { setZoom(1); setPan({ x: 0, y: 0 }); }}>{Math.round(zoom * 100)}%</button><button aria-label="Zoom in" disabled={zoom >= 5} onClick={() => setZoom(Math.min(5, zoom + 0.5))}><ZoomIn size={18} /></button></div>
    </div>{details && <aside className="photo-details"><h3>Photo details</h3><dl><dt>Original</dt><dd>{photo.info.fileName}</dd><dt>Dimensions</dt><dd>{photo.info.width} × {photo.info.height}</dd><dt>File size</dt><dd>{formatBytes(photo.info.size)}</dd><dt>Captured</dt><dd>{new Date(photo.info.takenAt).toLocaleString()}</dd></dl><form onSubmit={event => { event.preventDefault(); void perform(() => library.caption(photo.info.id, caption), 'Caption saved'); }}><label className="field">Caption <span className="optional">Local</span><textarea maxLength={1000} rows={3} value={caption} onChange={event => setCaption(limited(event.target.value, 1000))} placeholder="A little more about this moment" /></label><button className="button secondary small-button">Save caption</button></form><h4>Copies last seen</h4><div className="copy-row"><Laptop size={17} /><span>This laptop<small>Original saved here</small></span></div>{Object.entries(photo.copies).map(([id, copy]) => <div className="copy-row" key={id}><Smartphone size={17} /><span>{copy.name}<small>{new Date(copy.lastSeen).toLocaleDateString()}</small></span></div>)}<p className="small muted">Other copy counts reflect the last sync, not live availability.</p></aside>}</div>
    <div className="viewer-footer"><span><ShieldCheck size={16} />{Object.keys(photo.copies).length ? `${Object.keys(photo.copies).length + 1} copies seen at last sync` : 'Only on this laptop'}</span><div>
      {albumId && <><button className="button subtle" onClick={() => void perform(async () => { await library.changeMembership(albumId, [photo.info.id], false); close(); }, 'Removed from album')}>Remove from album</button><button className="button subtle danger" onClick={() => purge(photo.info.id)}>Delete for everyone</button></>}
      <button className="button subtle" onClick={() => void perform(async () => { await library.changePhotos([photo.info.id], { archived: !photo.archived }); close(); })}><Archive size={16} />{photo.archived ? 'Unarchive' : 'Archive'}</button>
      {photo.trashedAt !== null ? <><button className="button subtle" onClick={() => void perform(async () => { await library.changePhotos([photo.info.id], { trashedAt: null }); close(); }, 'Photo restored')}>Restore</button><button className="button subtle danger" onClick={() => remove(photo.info.id)}>Delete permanently</button></> : <button className="icon-button" aria-label="Move photo to trash" onClick={() => void perform(async () => { await library.changePhotos([photo.info.id], { trashedAt: Date.now() }); close(); }, 'Moved to trash')}><Trash2 size={18} /></button>}
    </div></div>
  </Modal>;
}
