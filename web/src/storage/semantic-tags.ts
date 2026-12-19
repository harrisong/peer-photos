import type { ObjectDetector } from '@mediapipe/tasks-vision';
import type { GeoPoint, SemanticTags } from '../core/models';

const assets = new URL(`${import.meta.env.BASE_URL}vision/`, location.origin).href;
let detector: Promise<ObjectDetector> | undefined;
let cities: Promise<Map<number, City[]>> | undefined;
type City = GeoPoint & { name: string; country: string };

async function nearbyCity(point: GeoPoint): Promise<string | undefined> {
  cities ??= fetch(assets + 'cities.tsv').then(async response => {
    if (!response.ok) throw new Error('City data unavailable');
    const rows = new Map<number, City[]>();
    for (const line of (await response.text()).trimEnd().split('\n')) {
      const [lat, lon, name, country] = line.split('\t');
      const latitude = Number(lat), longitude = Number(lon), band = Math.floor(latitude);
      if (!name || !country || !Number.isFinite(latitude) || !Number.isFinite(longitude)) continue;
      const bucket = rows.get(band) ?? []; bucket.push({ latitude, longitude, name, country }); rows.set(band, bucket);
    }
    return rows;
  }).catch(error => { cities = undefined; throw error; });
  const bands = await cities, rad = Math.PI / 180;
  let match: City | undefined, nearest = 25000;
  for (let band = Math.floor(point.latitude) - 1; band <= Math.floor(point.latitude) + 1; band++) {
    for (const city of bands.get(band) ?? []) {
      const a = Math.sin((point.latitude - city.latitude) * rad / 2) ** 2 + Math.cos(point.latitude * rad) * Math.cos(city.latitude * rad) * Math.sin((point.longitude - city.longitude) * rad / 2) ** 2;
      const distance = 12742000 * Math.asin(Math.sqrt(Math.min(1, a)));
      if (distance < nearest) { nearest = distance; match = city; }
    }
  }
  return match && `${match.name}, ${new Intl.DisplayNames(undefined, { type: 'region' }).of(match.country) ?? match.country}`;
}

export async function semanticTags(blob: Blob, point?: GeoPoint): Promise<SemanticTags> {
  detector ??= import('@mediapipe/tasks-vision').then(async ({ ObjectDetector, FilesetResolver }) =>
    ObjectDetector.createFromOptions(await FilesetResolver.forVisionTasks(assets.replace(/\/$/, '')), {
      baseOptions: { modelAssetPath: assets + 'objects.tflite', delegate: 'CPU' }, runningMode: 'IMAGE', scoreThreshold: 0.45, maxResults: 12,
    })).catch(error => { detector = undefined; throw error; });
  const model = await detector;
  const bitmap = await createImageBitmap(blob);
  try {
    const labels = model.detect(bitmap).detections.flatMap(detection => detection.categories.map(category => category.categoryName)).filter(name => name && name !== '???');
    return { objects: [...new Set(labels)], nearbyCity: point ? await nearbyCity(point) : undefined };
  } finally { bitmap.close(); }
}
