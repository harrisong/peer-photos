import { useEffect, useMemo, useRef, useState } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import type { Photo } from '../core/models';
import { validLocation } from '../storage/insights';

import { Modal, PhotoImage } from './components';
import type { BrowserLibrary } from '../storage/library';

function nearestName(anchor: L.LatLng, names: Record<string, string>) {
  let key = `${anchor.lat.toFixed(6)},${anchor.lng.toFixed(6)}`;
  let nearest = 5000;
  for (const candidate of Object.keys(names).sort()) {
    const [lat, lng] = candidate.split(',').map(Number);
    if (!Number.isFinite(lat) || !Number.isFinite(lng)) continue;
    const distance = anchor.distanceTo(L.latLng(lat!, lng!));
    if (distance <= nearest) { nearest = distance; key = candidate; }
  }
  return { key, name: names[key] };
}

export function PlaceGroups({ photos, library, open, create }: {
  photos: Photo[]; library: BrowserLibrary; open: (id: string, ids: string[]) => void; create: (ids: string[]) => void;
}) {
  const [selected, setSelected] = useState<string>();
  const [editing, setEditing] = useState(false); const [name, setName] = useState(''); const [error, setError] = useState('');
  const names = library.catalog.placeNames ?? {};
  const groups = useMemo(() => {
    const groups: { anchor: L.LatLng; photos: Photo[] }[] = [];
    for (const photo of photos) {
      const point = photo.insights?.location;
      if (!point || !validLocation(point)) continue;
      const location = L.latLng(point.latitude, point.longitude);
      const group = groups.find(group => group.anchor.distanceTo(location) <= 5000);
      if (group) group.photos.push(photo);
      else groups.push({ anchor: location, photos: [photo] });
    }
    return groups;
  }, [photos]);
  const place = groups.find(group => group.photos[0]!.info.id === selected);
  if (place) {
    const ids = place.photos.map(photo => photo.info.id);
    const location = nearestName(place.anchor, names);
    return <section><h2>{location.name || `${place.anchor.lat.toFixed(3)}, ${place.anchor.lng.toFixed(3)}`}</h2><div className="heading-actions">
      <button className="button secondary" onClick={() => setSelected(undefined)}>All places</button>
      <button className="button secondary" onClick={() => { setName(location.name ?? ''); setError(''); setEditing(true); }}>{location.name ? 'Rename place' : 'Name place'}</button>
      <button className="button primary" onClick={() => create(ids)}>Create album</button></div>
      <Places photos={place.photos} names={names} open={id => open(id, ids)} />
      {editing && <Modal title="Name place" close={() => setEditing(false)}><form onSubmit={event => {
        event.preventDefault(); void library.namePlace(location.key, name).then(() => setEditing(false)).catch(err => setError(String(err)));
      }}><label className="field">Place name<input autoFocus maxLength={120} value={name} onChange={event => setName(event.target.value)} /></label>
      <p className="form-note">{location.key.replace(',', ', ')} · Leave blank to remove the local name.</p>{error && <p role="alert">{error}</p>}
      <div className="modal-actions"><button type="button" className="button secondary" onClick={() => setEditing(false)}>Cancel</button><button className="button primary">Save name</button></div></form></Modal>}
    </section>;
  }
  if (!groups.length) return <p>No photos with a location yet.</p>;
  return <div className="album-grid">{groups.map(({ photos, anchor }) => {
    const cover = photos[0]!;
    return <button className="album-card" key={cover.info.id} onClick={() => setSelected(cover.info.id)}>
      <div className="album-cover"><PhotoImage photo={cover} library={library} /></div>
      <strong>{nearestName(anchor, names).name || `${anchor.lat.toFixed(3)}, ${anchor.lng.toFixed(3)}`}</strong><span>{new Date(cover.info.takenAt).toLocaleDateString()} · {photos.length} photos</span>
    </button>;
  })}</div>;
}

export default function Places({ photos, open, names }: { photos: Photo[]; names: Record<string, string>; open: (id: string) => void }) {
  const element = useRef<HTMLDivElement>(null);
  const mapRef = useRef<L.Map | undefined>(undefined); const markersRef = useRef<L.LayerGroup | undefined>(undefined);
  const fitRef = useRef<() => void>(() => {}); const initiallyFitted = useRef(false);
  const [tileError, setTileError] = useState(false);
  const located = photos.filter(photo => validLocation(photo.insights?.location));
  const hasLocations = located.length > 0;
  const signature = located.map(photo => `${photo.info.id}:${photo.insights!.location!.latitude}:${photo.insights!.location!.longitude}`).join('|');
  useEffect(() => {
    if (!element.current || !hasLocations) return;
    const map = L.map(element.current, { scrollWheelZoom: true, attributionControl: true });
    mapRef.current = map; markersRef.current = L.layerGroup().addTo(map); initiallyFitted.current = false;
    // OSM requires a real Referer. Override the page's privacy policy for tiles
    // only, sending the origin rather than invitation fragments or query data.
    const tiles = L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', {
      maxZoom: 19, referrerPolicy: 'origin', updateWhenIdle: true, keepBuffer: 1,
      attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors',
    }).addTo(map);
    tiles.on('tileerror', () => setTileError(true)); tiles.on('tileload', () => setTileError(false));
    const resize = new ResizeObserver(() => map.invalidateSize()); resize.observe(element.current);
    return () => { resize.disconnect(); map.remove(); mapRef.current = undefined; markersRef.current = undefined; };
  }, [hasLocations]);
  useEffect(() => {
    const map = mapRef.current; const markers = markersRef.current;
    if (!map || !markers || !located.length) return;
    markers.clearLayers();
    const points: L.LatLngTuple[] = [];
    for (const photo of located) {
      const location = photo.insights!.location!; const point: L.LatLngTuple = [location.latitude, location.longitude]; points.push(point);
      const content = document.createElement('div'); const title = document.createElement('strong'); title.textContent = nearestName(L.latLng(point), names).name ?? photo.info.fileName;
      const coordinates = document.createElement('p'); coordinates.textContent = `${location.latitude.toFixed(6)}, ${location.longitude.toFixed(6)}${location.altitude === undefined ? '' : ` · ${Math.round(location.altitude)} m`}`;
      const button = document.createElement('button'); button.textContent = 'Open photo'; button.className = 'button secondary'; button.onclick = () => open(photo.info.id);
      content.append(title, coordinates, button);
      L.circleMarker(point, { radius: 8, color: '#263bbd', fillColor: '#8294ef', fillOpacity: 0.9, weight: 2 }).bindPopup(content).addTo(markers);
    }
    fitRef.current = () => { if (points.length === 1) map.setView(points[0]!, 13); else map.fitBounds(L.latLngBounds(points), { padding: [30, 30], maxZoom: 15 }); };
    // New background GPS results update markers without scanning new viewports.
    if (!initiallyFitted.current) { initiallyFitted.current = true; fitRef.current(); }
  }, [signature, open, hasLocations, names]);
  if (!located.length) return <div className="panel"><h2>No GPS-tagged photos yet</h2><p>Photos with embedded latitude and longitude will appear here after local metadata indexing. Some gallery apps remove GPS tags when sharing files.</p></div>;
  return <section className="places"><button className="button secondary" onClick={() => fitRef.current()}>Show all locations</button>{tileError && <p role="status" className="small">Map tiles are unavailable. Your photo coordinates are still listed below.</p>}<div className="photo-map" ref={element} aria-label="Photo locations map" /><div className="place-list">{located.map(photo => <button key={photo.info.id} className="button secondary" onClick={() => open(photo.info.id)}>{photo.info.fileName}<small>{photo.insights!.location!.latitude.toFixed(5)}, {photo.insights!.location!.longitude.toFixed(5)}</small></button>)}</div></section>;
}
