import * as exifr from 'exifr';

function validTimestamp(value: number): number | undefined {
  return Number.isSafeInteger(value) && value >= 0 && value <= 8_640_000_000_000_000 ? value : undefined;
}

// Camera-generated names are useful for exports that strip EXIF. Do not infer
// dates from arbitrary numbers in a user-supplied title.
export function cameraFilenameDate(name: string): number | undefined {
  const match = /^(IMG|VID|PXL|Screenshot)[_-](\d{4})-?(\d{2})-?(\d{2})[_-](\d{2})[.-]?(\d{2})[.-]?(\d{2})(\d{3})?(?=[._-]|$)/i.exec(name);
  if (!match) return;
  const [year, month, day, hour, minute, second] = match.slice(2).map(Number) as [number, number, number, number, number, number];
  const utc = match[1]!.toUpperCase() === 'PXL';
  const millis = Number(match[8] ?? 0);
  const date = utc ? new Date(Date.UTC(year, month - 1, day, hour, minute, second, millis)) : new Date(year, month - 1, day, hour, minute, second, millis);
  if (year < 1970 || month < 1 || month > 12 || day !== (utc ? date.getUTCDate() : date.getDate()) || hour > 23 || minute > 59 || second > 59) return;
  return date.getTime();
}

// ISO base media files store the movie creation time in seconds since 1904.
// Read box headers only: on phones the movie header often comes after the video payload.
async function movieDate(blob: Blob): Promise<number | undefined> {
  let offset = 0, end = blob.size, insideMovie = false;
  for (let boxes = 0; boxes < 2048 && offset + 8 <= end; boxes++) {
    const header = new DataView(await blob.slice(offset, Math.min(offset + 32, end)).arrayBuffer());
    const type = header.getUint32(4);
    let size = header.getUint32(0), payload = 8;
    if (size === 1) {
      if (header.byteLength < 16) return;
      size = Number(header.getBigUint64(8)); payload = 16;
    } else if (size === 0) size = end - offset;
    if (!Number.isSafeInteger(size) || size < payload || size > end - offset) return;
    if (!insideMovie && type === 0x6d6f6f76) { // moov
      insideMovie = true; end = offset + size; offset += payload; continue;
    }
    if (insideMovie && type === 0x6d766864 && size >= payload + 8) { // mvhd
      const version = header.getUint8(payload);
      if (version > 1 || (version === 1 && size < payload + 12)) return;
      const seconds = version === 1 ? Number(header.getBigUint64(payload + 4)) : header.getUint32(payload + 4);
      return validTimestamp((seconds - 2_082_844_800) * 1000);
    }
    offset += size;
  }
}

export async function embeddedDate(blob: Blob, mime: string): Promise<number | undefined> {
  if (['video/mp4', 'video/quicktime', 'video/3gpp', 'video/x-m4v'].includes(mime)) return movieDate(blob);
  if (!mime.startsWith('image/')) return;
  const tags = await exifr.parse(blob, { pick: ['DateTimeOriginal', 'CreateDate'] }).catch(() => null);
  return imageDate(tags);
}

export function imageDate(tags: Record<string, unknown> | null): number | undefined {
  for (const value of [tags?.DateTimeOriginal, tags?.CreateDate]) {
    if (value instanceof Date) {
      const date = validTimestamp(value.getTime());
      if (date !== undefined) return date;
    }
  }
}
