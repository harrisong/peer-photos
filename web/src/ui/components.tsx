import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { Check, ImageOff, Star, X } from 'lucide-react';
import type { Photo } from '../core/models';
import type { BrowserLibrary } from '../storage/library';

export function Modal({ title, children, close, wide = false, className = '', headerActions }: { headerActions?: ReactNode; title: string; children: ReactNode; close: () => void; wide?: boolean; className?: string }) {
  const dialog = useRef<HTMLDialogElement>(null); const id = useId();
  useEffect(() => { const element = dialog.current; element?.showModal(); return () => element?.close(); }, []);
  return <dialog ref={dialog} aria-labelledby={id} className={`modal ${wide ? 'wide' : ''} ${className}`} onCancel={event => { event.preventDefault(); close(); }} onClick={event => {
    if (event.target !== dialog.current) return;
    const bounds = dialog.current.getBoundingClientRect();
    if (event.clientX < bounds.left || event.clientX > bounds.right || event.clientY < bounds.top || event.clientY > bounds.bottom) close();
  }}>
    <div className="modal-heading"><h2 id={id}>{title}</h2>{headerActions}<button className="icon-button" aria-label="Close dialog" onClick={close}><X size={21} /></button></div>
    {children}
  </dialog>;
}

export function PhotoImage({ photo, library, full = false, showFaces = false }: { photo: Photo; library: BrowserLibrary; full?: boolean; showFaces?: boolean }) {
    const [source, setSource] = useState<string>(); const [failed, setFailed] = useState(false);
  const [dimensions, setDimensions] = useState<{ width: number; height: number }>();
  useEffect(() => {
    let current = true; setSource(undefined); setFailed(false);
    void library.uri(photo.info.id, full).then(uri => { if (current) { setSource(uri); if (!uri) setFailed(true); } }).catch(() => { if (current) setFailed(true); });
    return () => { current = false; };
  }, [photo.info.id, library, full]);
  if (failed) return <div className="image-fallback"><ImageOff size={25} /><span>Preview unavailable</span><small>Original can still be downloaded</small></div>;
  if (source && full && photo.info.mimeType.startsWith('video/')) return <video key={photo.info.id} src={source} aria-label={`Play ${photo.info.fileName}`} controls playsInline preload="metadata" onError={() => setFailed(true)} onPointerDown={event => event.stopPropagation()} onDoubleClick={event => event.stopPropagation()} />;
  if (!source) return <div className="image-skeleton" />;
  const image = <img src={source} alt={photo.info.caption || photo.info.fileName} loading={full ? 'eager' : 'lazy'} decoding="async" draggable={false} onError={() => setFailed(true)} onLoad={event => { if (full) setDimensions({ width: event.currentTarget.naturalWidth, height: event.currentTarget.naturalHeight }); }} />;
  return full ? <div className="photo-image-full">{image}{showFaces && dimensions && !!photo.insights?.faces.length && <svg className="face-overlay" viewBox={`0 0 ${dimensions.width} ${dimensions.height}`} preserveAspectRatio="xMidYMid meet" aria-label={`${photo.insights.faces.length} detected face regions`}>{photo.insights.faces.map((face, index) => <rect key={index} x={face.x * dimensions.width} y={face.y * dimensions.height} width={face.width * dimensions.width} height={face.height * dimensions.height} vectorEffect="non-scaling-stroke" />)}</svg>}</div> : image;
}

export function PhotoTile({ anchorId, photo, library, selected, choosing = false, open, toggle }: { anchorId?: string; photo: Photo; library: BrowserLibrary; selected: boolean; choosing?: boolean; open: () => void; toggle: (extend: boolean) => void }) {
  return <div id={anchorId} className={`photo-tile ${selected ? 'selected' : ''}`}>
    <button className="photo-open" onClick={event => choosing || event.shiftKey ? toggle(event.shiftKey) : open()} aria-label={`View ${photo.info.fileName}`}><PhotoImage photo={photo} library={library} /></button>
    <button className={`photo-check ${choosing || selected ? 'shown' : ''}`} aria-label={`Select ${photo.info.fileName}`} aria-pressed={selected} title="Select photo · Shift-click to select a range" onClick={event => toggle(event.shiftKey)}>{selected ? <Check size={15} strokeWidth={3} /> : <span />}</button>
    {photo.favorite && <Star className="photo-favorite" size={17} fill="currentColor" aria-label="Favorite" />}
    {photo.info.mimeType.startsWith('video/') && <span style={{ position: 'absolute', bottom: 8, left: 8, color: 'white', background: '#0009', padding: '2px 6px', borderRadius: 4, pointerEvents: 'none' }}>▶ Video</span>}
  </div>;
}

export function Empty({ icon, title, children, action }: { icon: ReactNode; title: string; children: ReactNode; action?: ReactNode }) {
  return <div className="empty"><div className="empty-art"><span className="orbit one" /><span className="orbit two" /><div className="empty-icon">{icon}</div></div><h2>{title}</h2><p>{children}</p>{action}</div>;
}

export function dateLabel(timestamp: number): string {
  const date = new Date(timestamp); const today = new Date(); const yesterday = new Date(); yesterday.setDate(yesterday.getDate() - 1);
  if (date.toDateString() === today.toDateString()) return 'Today';
  if (date.toDateString() === yesterday.toDateString()) return 'Yesterday';
  return date.toLocaleDateString(undefined, { weekday: 'long', month: 'long', day: 'numeric', ...(date.getFullYear() !== today.getFullYear() ? { year: 'numeric' as const } : {}) });
}
