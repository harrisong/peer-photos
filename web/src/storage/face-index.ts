import * as exifr from 'exifr';
import type { BrowserLibrary } from './library';
import type { FaceBox, Photo } from '../core/models';
import { FACE_MODEL } from '../core/people';

// Read encoded dimensions before resizing, so EXIF-rotated native imports and
// browser imports use the same upright geometry without trusting wire dimensions.
function encodedSize(bytes: Uint8Array): { width: number; height: number } | undefined {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  if (bytes.length >= 24 && bytes[0] === 137 && bytes[1] === 80 && bytes[2] === 78 && bytes[3] === 71) return { width: view.getUint32(16), height: view.getUint32(20) };
  if (bytes[0] !== 255 || bytes[1] !== 216) return;
  let offset = 2;
  while (offset + 4 < bytes.length) {
    if (bytes[offset] !== 255) return;
    while (bytes[offset] === 255) offset++;
    const marker = bytes[offset++]!;
    if (marker === 217 || marker === 218 || offset + 2 > bytes.length) return;
    const length = view.getUint16(offset); if (length < 2 || offset + length > bytes.length) return;
    if ([192, 193, 194, 195, 197, 198, 199, 201, 202, 203, 205, 206, 207].includes(marker) && length >= 8) return { height: view.getUint16(offset + 3), width: view.getUint16(offset + 5) };
    offset += length;
  }
}
async function uprightImage(blob: Blob, photo: Photo): Promise<ImageBitmap> {
  const encoded = encodedSize(new Uint8Array(await blob.slice(0, 1024 * 1024).arrayBuffer()));
  const orientation = await exifr.orientation(blob).catch(() => 1);
  const rotated = encoded && [5, 6, 7, 8].includes(orientation ?? 1);
  const width = encoded ? rotated ? encoded.height : encoded.width : photo.info.width;
  const height = encoded ? rotated ? encoded.width : encoded.height : photo.info.height;
  if (width < 1 || height < 1) throw new Error('Invalid image dimensions');
  const scale = Math.min(1, 2000 / Math.max(width, height));
  return createImageBitmap(blob, { imageOrientation: 'from-image', resizeWidth: Math.max(1, Math.round(width * scale)), resizeHeight: Math.max(1, Math.round(height * scale)) });
}
export async function faceCrop(image: ImageBitmap, box: FaceBox): Promise<Blob | undefined> {
  const x = Math.max(0, Math.floor((box.x - box.width * 0.1) * image.width));
  const y = Math.max(0, Math.floor((box.y - box.height * 0.1) * image.height));
  const right = Math.min(image.width, Math.floor((box.x + box.width * 1.1) * image.width));
  const bottom = Math.min(image.height, Math.floor((box.y + box.height * 1.1) * image.height));
  if (right - x < 24 || bottom - y < 24) return;
  const scale = Math.min(1, 192 / Math.max(right - x, bottom - y));
  const canvas = document.createElement('canvas'); canvas.width = Math.max(24, Math.round((right - x) * scale)); canvas.height = Math.max(24, Math.round((bottom - y) * scale));
  canvas.getContext('2d')!.drawImage(image, x, y, right - x, bottom - y, 0, 0, canvas.width, canvas.height);
  return (await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, 'image/jpeg', 0.9))) ?? undefined;
}
export async function indexFaces(library: BrowserLibrary, photoId: string, active: () => boolean): Promise<void> {
  await library.prepareFaces(photoId);
  const photo = library.catalog.photos[photoId]; const index = photo?.faceIndex;
  if (!photo || !index || index.model !== FACE_MODEL || index.status !== 'pending') return;
  const descriptors: Record<string, string | null> = {}; let failure: string | undefined; let image: ImageBitmap | undefined;
  try {
    const bytes = await library.readPhoto(photoId);
    image = await uprightImage(new Blob([Uint8Array.from(bytes)], { type: photo.info.mimeType }), photo);
    const { describeFace } = await import('../../../network/src/face-embedding');
    const base = new URL(`${import.meta.env.BASE_URL}face-models/`, location.origin).href;
    for (const face of index.faces) {
      if (!active()) return;
      if (face.embedding) continue;
      const crop = await faceCrop(image, face.box);
      descriptors[face.id] = crop ? await describeFace(crop, base) : null;
      await new Promise(resolve => setTimeout(resolve, 20));
    }
  } catch { failure = 'Face matching unavailable. Retry when the app model is ready.'; }
  finally { image?.close(); }
  if (active()) await library.applyFaceEmbeddings(photoId, index.generation, descriptors, failure);
}
