import { useEffect, useState } from 'react';
import { invitationLink } from '../core/invitations';
import type { Album } from '../core/models';
import type { BrowserLibrary } from '../storage/library';
import { Modal } from './components';
import { InternetSettings } from './InternetSettings';

export function AddPeople({ album, library, close, copied }: { album: Album; library: BrowserLibrary; close(): void; copied(): void }) {
  const [qr, setQr] = useState(''); const [showQR, setShowQR] = useState(false); const [error, setError] = useState(''); const [setup, setSetup] = useState(false);
  const base = location.protocol === 'https:' ? new URL(import.meta.env.BASE_URL, location.origin).href : 'https://harrisong.github.io/peer-photos/';
  const link = invitationLink(album, base);
  useEffect(() => { let active = true; setQr(''); if (showQR) void import('qrcode').then(module => module.default.toDataURL(link, { width: 900, margin: 4, errorCorrectionLevel: 'M' })).then(value => { if (active) setQr(value); }).catch(() => { if (active) setError('These connection settings are too large for a QR code. Share or copy the link instead.'); }); return () => { active = false; }; }, [link, showQR]);
  if (setup) return <InternetSettings album={album} library={library} close={() => setSetup(false)} />;
  return <Modal title={`Add people · ${album.state.title}`} close={close}>
    <p className="dialog-copy">Send an invitation. They open it and tap Join. Photos sync automatically while your apps are open.</p>
    {album.trystero || album.webrtc || album.relay ? <p className="invite-status">{album.trystero ? 'Trystero discovery included ✓' : album.webrtc?.localOnly ? 'Offline Wi-Fi connection included ✓' : 'Internet connection included ✓'}</p> : <button className="button primary" onClick={() => setSetup(true)}>Set up internet sharing</button>}
    <div className="modal-actions">
      {typeof navigator.share === 'function' && <button className="button primary" onClick={() => { void navigator.share({ title: album.state.title, url: link }).catch(error => { if (error.name !== 'AbortError') setError('Use Copy invitation to share this link.'); }); }}>Share invitation</button>}
      <button className="button primary" onClick={() => { void navigator.clipboard.writeText(link).then(copied).catch(() => setError('Select the link below and copy it.')); }}>Copy invitation</button>
      <button className="button secondary" onClick={() => setShowQR(!showQR)}>{showQR ? 'Hide QR code' : 'Show QR code'}</button>
    </div>
    {showQR && qr && <img src={qr} width="300" height="300" style={{ display: 'block', maxWidth: '100%', height: 'auto', margin: '16px auto' }} alt="Album invitation QR code" />}
    <label className="field">Invitation link<textarea readOnly rows={3} value={link} onFocus={event => event.target.select()} /></label>
    <h3>People &amp; devices</h3><p>{library.device.name} · You</p>
    {Object.entries(album.peers).map(([id, peer]) => <p key={id}>{peer.name}<small className="muted"> · Last synced {new Date(peer.lastSeen).toLocaleString()}</small></p>)}
    <p className="form-note">Anyone with the invitation can join, contribute and invite others.</p>
    {error && <p role="alert" className="form-error">{error}</p>}
    <div className="modal-actions"><button className="button secondary" onClick={() => setSetup(true)}>Edit connection settings</button><button className="button secondary" onClick={close}>Done</button></div>
  </Modal>;
}
