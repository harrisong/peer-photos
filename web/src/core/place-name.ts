import type { GeoPoint } from './models';

export function nearestPlace(point: GeoPoint, names: Record<string, string>) {
  let key = `${point.latitude.toFixed(6)},${point.longitude.toFixed(6)}`;
  let nearest = 5000;
  const radians = Math.PI / 180;
  for (const candidate of Object.keys(names).sort()) {
    const [lat, lng] = candidate.split(',').map(Number);
    if (!Number.isFinite(lat) || !Number.isFinite(lng)) continue;
    const a = Math.sin((lat! - point.latitude) * radians / 2) ** 2 + Math.cos(lat! * radians) * Math.cos(point.latitude * radians) * Math.sin((lng! - point.longitude) * radians / 2) ** 2;
    const distance = 6371000 * 2 * Math.asin(Math.sqrt(Math.min(1, a)));
    if (distance <= nearest) { nearest = distance; key = candidate; }
  }
  return { key, name: names[key] };
}
