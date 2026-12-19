import { expect, test } from 'vitest';
import { cameraFilenameDate } from '../../src/storage/capture-date';

test('metadata-free Pixel burst photos retain their subsecond capture order', () => {
  const second = Date.UTC(2024, 0, 15, 9, 0, 0);
  expect(cameraFilenameDate('PXL_20240115_090000012.jpg')).toBe(second + 12);
  expect(cameraFilenameDate('PXL_20240115_090000987.MP.jpg')).toBe(second + 987);
  expect(cameraFilenameDate('PXL_20240115_090000.jpg')).toBe(second);
});
