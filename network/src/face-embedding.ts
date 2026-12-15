import * as faceapi from '@vladmandic/face-api/dist/face-api.esm.js';
// The package bundles TFJS but omits these runtime methods from its generated types.
const tf = faceapi.tf as unknown as { setBackend(name: string): Promise<boolean>; ready(): Promise<void> };

export const FACE_MODEL = 'faceapi-128-v1';
let loading: Promise<void> | undefined;
let queue = Promise.resolve();

async function loadModels(base: string): Promise<void> {
  const url = new URL(base, location.href);
  if (url.origin !== location.origin) throw new Error('Face models must be bundled with PeerPhotos');
  loading ??= (async () => {
    try { if (!await tf.setBackend('webgl')) await tf.setBackend('cpu'); }
    catch { await tf.setBackend('cpu'); }
    await tf.ready();
    await Promise.all([faceapi.nets.faceLandmark68TinyNet.loadFromUri(url.href), faceapi.nets.faceRecognitionNet.loadFromUri(url.href)]);
  })().catch(error => { loading = undefined; throw error; });
  return loading;
}

/** A 128-float descriptor of one local face crop. No identity or demographic prediction. */
export function describeFace(crop: Blob, modelBase: string): Promise<string> {
  const task = queue.then(async () => {
    await loadModels(modelBase);
    const bitmap = await createImageBitmap(crop);
    try {
      if (bitmap.width < 24 || bitmap.height < 24 || bitmap.width > 256 || bitmap.height > 256) throw new Error('Invalid face crop dimensions');
      const canvas = document.createElement('canvas'); canvas.width = bitmap.width; canvas.height = bitmap.height;
      const context = canvas.getContext('2d'); if (!context) throw new Error('Face matching requires image decoding');
      context.drawImage(bitmap, 0, 0);
      const landmarks = await faceapi.nets.faceLandmark68TinyNet.detectLandmarks(canvas);
      if (Array.isArray(landmarks)) throw new Error('Expected one face crop');
      const aligned = await faceapi.extractFaces(canvas, [landmarks.align(null, { useDlibAlignment: true })]);
      if (!aligned[0]) throw new Error('Could not align this face');
      const descriptor = await faceapi.nets.faceRecognitionNet.computeFaceDescriptor(aligned[0]);
      if (!(descriptor instanceof Float32Array) || descriptor.length !== 128 || !descriptor.every(value => Number.isFinite(value) && Math.abs(value) <= 2)) throw new Error('Invalid face descriptor');
      const bytes = new Uint8Array(512); const view = new DataView(bytes.buffer);
      descriptor.forEach((value, index) => view.setFloat32(index * 4, value, true));
      return btoa(String.fromCharCode(...bytes));
    } finally { bitmap.close(); }
  });
  queue = task.then(() => {}, () => {});
  return task;
}
