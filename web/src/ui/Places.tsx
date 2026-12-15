import { useEffect, useRef } from 'react';
import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import type { Photo } from '../core/models';
import { validLocation } from '../storage/insights';

export default function Places({ photos, open }: { photos: Photo[]; open: (id: string) => void }) {
  const element = useRef<HTMLDivElement>(null);
  const located = photos.filter(photo => validLocation(photo.insights?.location));
  const signature = located.map(photo => `${photo.info.id}:${photo.insights!.location!.latitude}:${photo.insights!.location!.longitude}`).join('|');
  useEffect(() => {
    if (!element.current || !located.length) return;
    const map = L.map(element.current, { scrollWheelZoom: true, attributionControl: true });
    L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png', { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> contributors' }).addTo(map);
    const points: L.LatLngTuple[] = [];
    for (const photo of located) {
      const location = photo.insights!.location!; const point: L.LatLngTuple = [location.latitude, location.longitude]; points.push(point);
      const content = document.createElement('div'); const title = document.createElement('strong'); title.textContent = photo.info.fileName;
      const coordinates = document.createElement('p'); coordinates.textContent = `${location.latitude.toFixed(6)}, ${location.longitude.toFixed(6)}${location.altitude === undefined ? '' : ` · ${Math.round(location.altitude)} m`}`;
      const button = document.createElement('button'); button.textContent = 'Open photo'; button.className = 'button secondary'; button.onclick = () => open(photo.info.id);
      content.append(title, coordinates, button);
      L.circleMarker(point, { radius: 8, color: '#263bbd', fillColor: '#8294ef', fillOpacity: 0.9, weight: 2 }).bindPopup(content).addTo(map);
    }
    if (points.length === 1) map.setView(points[0]!, 13); else map.fitBounds(L.latLngBounds(points), { padding: [30, 30], maxZoom: 15 });
    const resize = new ResizeObserver(() => map.invalidateSize()); resize.observe(element.current);
    return () => { resize.disconnect(); map.remove(); };
  }, [signature, open]);
  if (!located.length) return <div className="panel"><h2>No GPS-tagged photos yet</h2><p>Photos with embedded latitude and longitude will appear here after local metadata indexing. Some gallery apps remove GPS tags when sharing files.</p></div>;
  return <section className="places"><p className="small muted">{located.length} photo{located.length === 1 ? '' : 's'} with embedded GPS coordinates. Map tiles load when online.</p><div className="photo-map" ref={element} aria-label="Photo locations map" /><div className="place-list">{located.map(photo => <button key={photo.info.id} className="button secondary" onClick={() => open(photo.info.id)}>{photo.info.fileName}<small>{photo.insights!.location!.latitude.toFixed(5)}, {photo.insights!.location!.longitude.toFixed(5)}</small></button>)}</div></section>;
}
