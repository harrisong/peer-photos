'use strict';

// Only URL fragments carry the capability. No fetch, logging or storage.
const code = new URLSearchParams(location.hash.slice(1)).get('invite');
const status = document.getElementById('status');
try {
  if (!code || code.length > 48000 || !/^[A-Za-z0-9_-]+$/.test(code)) throw new Error('Open the complete invitation link your friend shared.');
  const raw = code.replace(/-/g, '+').replace(/_/g, '/');
  const bytes = Uint8Array.from(atob(raw.padEnd(Math.ceil(raw.length / 4) * 4, '=')), c => c.charCodeAt(0));
  const invitation = JSON.parse(new TextDecoder().decode(bytes));
  if (![1, 2, 3].includes(invitation.version) || typeof invitation.album?.title !== 'string' || !/^[a-f0-9]{64}$/.test(invitation.secret)) throw new Error('This invitation is not valid.');
  document.getElementById('title').textContent = `You’re invited to ${invitation.album.title.slice(0, 120)}.`;
  const link = `peerphotos://join?invite=${code}`;
  const open = document.getElementById('open');
  open.href = link;
  open.hidden = false;
  const copy = document.getElementById('copy');
  copy.hidden = false;
  copy.addEventListener('click', async () => {
    try { await navigator.clipboard.writeText(link); status.textContent = 'Copied. Paste it in PeerPhotos → Albums → Join album.'; }
    catch { status.textContent = 'Copy the URL from your address bar, then paste it in PeerPhotos.'; }
  });
} catch (error) { status.textContent = error.message; }
