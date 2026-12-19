import * as exifr from 'exifr';
import type { FaceDetector } from '@mediapipe/tasks-vision';
import type { FaceBox, GeoPoint, MediaInsights, Photo } from '../core/models';
import type { BrowserLibrary } from './library';
import { indexFaces } from './face-index';
import { semanticTags } from './semantic-tags';
import { FACE_MODEL } from '../core/people';

export function validLocation(value: unknown): value is GeoPoint {
  if (!value || typeof value !== 'object') return false;
  const point = value as GeoPoint;
  return Number.isFinite(point.latitude) && Number.isFinite(point.longitude) && Math.abs(point.latitude) <= 90 && Math.abs(point.longitude) <= 180 && (point.altitude === undefined || Number.isFinite(point.altitude));
}
export function validFace(box: FaceBox): boolean { return [box.x, box.y, box.width, box.height].every(Number.isFinite) && box.x >= 0 && box.y >= 0 && box.width > 0 && box.height > 0 && box.x + box.width <= 1.000001 && box.y + box.height <= 1.000001; }
let detector: Promise<FaceDetector> | undefined;
async function faceDetector(): Promise<FaceDetector> {
  detector ??= import('@mediapipe/tasks-vision').then(async ({ FaceDetector, FilesetResolver }) => {
    const base = new URL(`${import.meta.env.BASE_URL}vision/`, location.origin).href;
    return FaceDetector.createFromOptions(await FilesetResolver.forVisionTasks(base.replace(/\/$/, '')), { baseOptions: { modelAssetPath: base + 'face_detector.tflite', delegate: 'CPU' }, runningMode: 'IMAGE', minDetectionConfidence: 0.6 });
  }).catch(error => { detector = undefined; throw error; });
  return detector;
}
export async function analyzeImage(blob: Blob, photo: Photo): Promise<MediaInsights> {
  let location: GeoPoint | undefined;
  try {
    const gps = await exifr.gps(blob);
    if (validLocation(gps)) {
      const metadata = await exifr.parse(blob, { pick: ['GPSAltitude', 'GPSAltitudeRef'], translateValues: false }).catch(() => null);
      location = { latitude: gps.latitude, longitude: gps.longitude };
      if (typeof metadata?.GPSAltitude === 'number' && Number.isFinite(metadata.GPSAltitude)) location.altitude = metadata.GPSAltitude * (metadata.GPSAltitudeRef === 1 ? -1 : 1);
    }
  } catch { /* GPS is optional; never infer it from another photo or device location. */ }
  let image: ImageBitmap | undefined;
  try {
    const scale = Math.min(1, 1200 / Math.max(photo.info.width, photo.info.height));
    image = await createImageBitmap(blob, { imageOrientation: 'from-image', resizeWidth: Math.max(1, Math.round(photo.info.width * scale)), resizeHeight: Math.max(1, Math.round(photo.info.height * scale)) });
    const results = (await faceDetector()).detect(image);
    const faces = results.detections.slice(0, 32).flatMap(detection => {
      const box = detection.boundingBox; if (!box) return [];
      const x = Math.max(0, box.originX / image!.width); const y = Math.max(0, box.originY / image!.height);
      const face = { x, y, width: Math.min(1, (box.originX + box.width) / image!.width) - x, height: Math.min(1, (box.originY + box.height) / image!.height) - y };
      return validFace(face) ? [face] : [];
    });
    return { version: 1, location, faces };
  } catch { return { version: 1, location, faces: [], error: 'Face detection could not analyze this image. Retry when the app model is available.' }; }
  finally { image?.close(); }
}

/** Serial local indexing; a deletion or a concurrent tab cannot recreate a catalog item. */
export class InsightIndexer {
  private active = false; private running = false; private unsubscribe?: () => void;
  private failed = new Set<string>();
  constructor(private library: BrowserLibrary) {}
  start(): void { if (this.active) return; this.active = true; this.unsubscribe = this.library.subscribe(this.schedule); this.schedule(); }
  stop(): void { this.active = false; this.unsubscribe?.(); }
  private schedule = (): void => { if (this.active && !this.running) void this.drain(); };
  private async drain(): Promise<void> {
    this.running = true;
    try {
      while (this.active) {
        const pending = Object.values(this.library.catalog.photos).filter(photo => photo.trashedAt === null && !photo.info.mimeType.startsWith('video/') && !this.failed.has(photo.info.id));
        // Make dates, GPS, and face results available before backfilling visual tags.
        const photo = pending.find(item => !item.insights) ?? pending.find(item => item.insights?.faces.length &&
          (!item.faceIndex || (item.faceIndex.model === FACE_MODEL && item.faceIndex.status === 'pending'))) ?? pending.find(item => !item.semanticTags);
        if (!photo) break;
        await new Promise(resolve => setTimeout(resolve, 30));
        if (!this.active) break;
        try {
          if (!photo.insights) {
            const bytes = await this.library.readPhoto(photo.info.id);
            const insights = await analyzeImage(new Blob([Uint8Array.from(bytes)], { type: photo.info.mimeType }), photo);
            if (this.active) await this.library.saveInsights(photo.info.id, insights);
            continue;
          }
          const facePhoto = this.library.catalog.photos[photo.info.id];
          if (this.active && facePhoto?.insights?.faces.length && (!facePhoto.faceIndex || (facePhoto.faceIndex.model === FACE_MODEL && facePhoto.faceIndex.status === 'pending'))) {
            await indexFaces(this.library, photo.info.id, () => this.active); continue;
          }
          const indexed = this.library.catalog.photos[photo.info.id];
          if (this.active && indexed && !indexed.semanticTags && indexed.trashedAt === null) {
            const blob = await this.library.imageForTagging(photo.info.id);
            if (!blob) throw new Error('Missing image');
            const tags = await semanticTags(blob, indexed.insights?.location);
            if (this.active) await this.library.saveSemanticTags(photo.info.id, tags);
          }
        } catch { this.failed.add(photo.info.id); }
      }
    } finally { this.running = false; }
  }
}
