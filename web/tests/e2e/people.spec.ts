import { test, expect } from '@playwright/test';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

test('faces group automatically, names persist, and wrong matches can be split and merged', async ({ page }) => {
  test.setTimeout(120000);
  const errors: string[] = []; page.on('pageerror', error => errors.push(error.message));
  await page.goto('/');
  await page.locator('#import-photos').setInputFiles([
    { name: 'First-person-photo.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/face-gps.jpg')) },
    { name: 'Second-person-photo.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/face-gps-rotated.jpg')) },
  ]);
  await page.getByRole('button', { name: 'People', exact: true }).click();
  await expect(page.locator('.person-card')).toHaveCount(1, { timeout: 90000 });
  await expect(page.locator('.person-card')).toContainText('2 photos', { timeout: 90000 });
  await page.locator('.person-card').click();
  await page.getByRole('button', { name: 'Name person', exact: true }).click();
  await page.getByRole('dialog', { name: 'Name this person' }).getByLabel('Person name').fill('Casey');
  await page.getByRole('button', { name: 'Save name', exact: true }).click();
  await expect(page.locator('.person-heading')).toContainText('Casey');
  await page.getByRole('button', { name: 'View First-person-photo.jpg' }).click();
  await page.getByRole('button', { name: 'Photo details', exact: true }).click();
  await page.getByRole('button', { name: /^Name face 1: Casey$/ }).click();
  await page.getByRole('button', { name: 'This is someone else' }).click();
  await expect(page.getByRole('button', { name: /^Name face 1: Unnamed person$/ })).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Close dialog' }).click();
  await page.reload(); await page.getByRole('button', { name: 'People', exact: true }).click();
  await expect(page.locator('.person-card')).toHaveCount(2);
  await page.locator('.person-card').filter({ hasText: 'Unnamed person' }).click();
  await page.getByRole('button', { name: 'Merge people', exact: true }).click();
  await page.getByRole('dialog', { name: 'Merge people' }).getByLabel('Keep this person').selectOption({ label: 'Casey · 1 photos' });
  await page.getByRole('button', { name: 'Merge groups' }).click();
  await expect(page.locator('.person-heading')).toContainText('Casey');
  await expect(page.locator('.person-heading')).toContainText('2 photos');
  await page.getByRole('button', { name: 'Photos', exact: true }).click();
  await page.getByRole('textbox', { name: 'Search photos' }).fill('Casey');
  await expect(page.getByRole('button', { name: /^View .*person-photo.jpg$/ })).toHaveCount(2);
  expect(errors).toEqual([]);
});

test('different people stay in separate automatic groups', async ({ page }) => {
  test.setTimeout(120000);
  await page.goto('/');
  await page.locator('#import-photos').setInputFiles([
    { name: 'Person-A.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/face-gps.jpg')) },
    { name: 'Person-B.jpg', mimeType: 'image/jpeg', buffer: readFileSync(resolve('../protocol/fixtures/other-face.jpg')) },
  ]);
  await page.getByRole('button', { name: 'People', exact: true }).click();
  await expect(page.locator('.person-card')).toHaveCount(2, { timeout: 90000 });
  await expect(page.getByText(/Grouping faces ·/)).toHaveCount(0);
  await expect(page.locator('.person-card').filter({ hasText: '1 photo' })).toHaveCount(2);
});
