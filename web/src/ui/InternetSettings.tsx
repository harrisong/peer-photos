import { useState, type FormEvent } from 'react';
import { Globe2, LockKeyhole } from 'lucide-react';
import { errorMessage, parseIceServers, trysteroSchema, type Album, type IceServer, type TrysteroConfig } from '../core/models';
import type { BrowserLibrary } from '../storage/library';
import { Modal } from './components';

export function InternetSettings({ album, library, close }: { album?: Album; library: BrowserLibrary; close: () => void }) {
  const profile = album && (album.trystero || album.webrtc || album.relay) ? album : library.catalog.internet;
  const configured = profile?.webrtc;
  const [useDefault, setUseDefault] = useState(true);
  const [mode, setMode] = useState(configured?.localOnly ? 'local' : profile?.trystero || (!configured && !profile?.relay) ? 'trystero' : configured ? 'managed' : 'relay');
  const [strategy, setStrategy] = useState<TrysteroConfig['strategy']>(profile?.trystero?.strategy ?? 'nostr');
  const [trysteroUrls, setTrysteroUrls] = useState(profile?.trystero?.relayUrls.join('\n') ?? '');
  const [key, setKey] = useState(configured?.publishableKey ?? '');
  const [iceMode, setIceMode] = useState(configured?.iceServers.length ? (configured.iceServers.length > 1 ? 'json' : 'fields') : 'auto');
  const [urls, setUrls] = useState(configured?.iceServers.flatMap(server => server.urls).join('\n') ?? '');
  const [username, setUsername] = useState(configured?.iceServers.find(server => server.username)?.username ?? '');
  const [credential, setCredential] = useState(configured?.iceServers.find(server => server.credential)?.credential ?? '');
  const [iceJson, setIceJson] = useState(JSON.stringify(profile?.trystero?.iceServers ?? configured?.iceServers ?? trysteroSchema.parse({}).iceServers, null, 2));
  const [prefix, setPrefix] = useState(configured?.channelPrefix ?? 'peerphotos-');
  const [signaling, setSignaling] = useState(configured?.signalingUrl ?? 'wss://rms.metered.ca/v1');
  const [force, setForce] = useState(profile?.trystero?.forceRelay ?? configured?.forceRelay ?? false);
  const [url, setUrl] = useState(profile?.relay?.url ?? ''); const [token, setToken] = useState(profile?.relay?.accessToken ?? '');
  const [error, setError] = useState(''); const [busy, setBusy] = useState(false);
  async function save(event: FormEvent) {
    event.preventDefault(); setBusy(true); setError('');
    try {
      if (mode === 'trystero') await library.setTrystero(album?.state.id, trysteroSchema.parse({ strategy, relayUrls: trysteroUrls.trim().split(/\s+/).filter(Boolean), iceServers: parseIceServers(iceJson), forceRelay: force, localOnly: profile?.trystero?.localOnly ?? false }), useDefault);
      else if (mode === 'local') await library.setManaged(album?.state.id, { publishableKey: '', signalingUrl: signaling.trim(), localOnly: true, localHostId: configured?.localHostId }, useDefault);
      else if (mode === 'relay') await library.setRelay(album?.state.id, { url: url.trim(), accessToken: token.trim() }, useDefault);
      else {
        const iceServers: IceServer[] = iceMode === 'auto' ? [] : iceMode === 'json' ? parseIceServers(iceJson) : parseIceServers([{ urls: urls.trim().split(/[\s,]+/).filter(Boolean), username: username || undefined, credential: credential || undefined }]);
        await library.setManaged(album?.state.id, { publishableKey: key.trim(), iceServers, channelPrefix: prefix.trim(), signalingUrl: signaling.trim(), forceRelay: force }, useDefault);
      }
      close();
    } catch (error) { setError(errorMessage(error)); } finally { setBusy(false); }
  }
  return <Modal title="Internet connection settings" close={close}><form onSubmit={event => void save(event)}>
    <p className="dialog-copy">Set up once. New albums reuse your saved connection; invited people receive the settings automatically.</p>
    {!album && !library.catalog.internet && Object.values(library.catalog.albums).filter(item => item.trystero || item.webrtc || item.relay).map(item => <button type="button" className="button secondary" key={item.state.id} onClick={() => { void (item.trystero ? library.setTrystero(undefined, item.trystero) : item.webrtc ? library.setManaged(undefined, item.webrtc) : library.setRelay(undefined, item.relay!)).then(close).catch(error => setError(errorMessage(error))); }}>Use connection from {item.state.title}</button>)}
    <label className="field">Connection method<select value={mode} onChange={event => { setMode(event.target.value); if (event.target.value === 'local' && !signaling.startsWith('ws://')) setSignaling(''); if (event.target.value === 'managed' && !signaling.startsWith('wss://')) setSignaling('wss://rms.metered.ca/v1'); }}><option value="trystero">Trystero — automatic peer discovery</option><option value="local">Offline Wi-Fi — local WebRTC</option><option value="managed">Legacy WebRTC — Metered</option><option value="relay">Self-hosted PeerPhotos relay</option></select></label>
    {mode === 'trystero' && <><p className="dialog-copy">Trystero introduces album members through encrypted signaling. Nostr discovery needs no account or API key; originals travel over peer-to-peer WebRTC.</p><label className="field">Discovery relays<select value={strategy} onChange={event => setStrategy(event.target.value as TrysteroConfig['strategy'])}><option value="nostr">Public Nostr relays (automatic)</option><option value="ws-relay">Self-hosted Trystero WebSocket relay</option></select></label><label className="field">Custom relay URLs (optional for Nostr)<textarea rows={2} value={trysteroUrls} onChange={event => setTrysteroUrls(event.target.value)} placeholder="wss://your-relay.example.com" /></label><details className="connection-advanced"><summary>STUN / TURN configuration</summary><label className="field">ICE server JSON<textarea rows={5} maxLength={24000} value={iceJson} onChange={event => setIceJson(event.target.value)} /></label><label className="checkbox-field"><input type="checkbox" checked={force} onChange={event => setForce(event.target.checked)} />Force TURN relay</label><p className="form-note">STUN discovers direct routes. Restrictive networks may need your own TURN URLs, username and credential.</p></details></>}
    {mode === 'trystero' ? null : mode === 'local' ? <><p className="dialog-copy">Start Offline Wi-Fi sharing in the phone app and join its invitation. Or enter its local signaling address below. Keep the host app open on the same Wi-Fi. No internet, STUN or TURN is used.</p><label className="field">Local signaling address<input required type="url" value={signaling} onChange={event => setSignaling(event.target.value)} placeholder="ws://192.168.1.20:48488/v1" /></label><p className="form-note">Open/cache this web app before going offline. Use current Chrome/Edge and allow local-network access.</p></> : mode === 'managed' ? <>
      <p className="dialog-copy"><Globe2 size={16} /> Connect directly when possible, with TURN fallback. No server of your own is required.</p>
      <label className="field">Metered signaling publishable key<input autoComplete="off" required value={key} onChange={event => setKey(event.target.value)} placeholder="pk_live_…" /></label>
      <p className="form-note">Create a Realtime Messaging publishable key. Allow channel pattern <strong>peerphotos-*</strong> and enable Publish, Subscribe, Presence and Send.</p>
      <label className="field">TURN configuration<select value={iceMode} onChange={event => setIceMode(event.target.value)}><option value="auto">Use ICE servers supplied by Metered</option><option value="fields">Enter URLs, username and credential</option><option value="json">Paste provider ICE JSON</option></select></label>
      {iceMode === 'fields' && <><label className="field">TURN / STUN URLs<textarea required rows={3} value={urls} onChange={event => setUrls(event.target.value)} placeholder={'turn:global.relay.metered.ca:80\nturns:global.relay.metered.ca:443?transport=tcp'} /></label><label className="field">TURN username<input value={username} onChange={event => setUsername(event.target.value)} autoComplete="off" /></label><label className="field">TURN credential (password)<input type="password" value={credential} onChange={event => setCredential(event.target.value)} autoComplete="off" /></label></>}
      {iceMode === 'json' && <label className="field">ICE server JSON<textarea rows={5} maxLength={24000} value={iceJson} onChange={event => setIceJson(event.target.value)} placeholder={'[{"urls":["turn:host:3478"],"username":"user","credential":"password"}]'} /></label>}
      <p className="form-note">The signaling key is separate from TURN credentials. If automatic ICE servers aren’t supplied, paste your provider’s urls / username / credential values here.</p>
      <details className="connection-advanced"><summary>Advanced connection options</summary><label className="field">Channel prefix<input value={prefix} onChange={event => setPrefix(event.target.value)} /></label><label className="field">Signaling server<input type="url" value={signaling} onChange={event => setSignaling(event.target.value)} /></label><label className="checkbox-field"><input type="checkbox" checked={force} onChange={event => setForce(event.target.checked)} />Force TURN relay (for testing or restrictive networks)</label></details>
    </> : <><p className="dialog-copy">Use the address and access token from your PeerPhotos relay operator.</p><label className="field">Relay address<input required type="url" value={url} onChange={event => setUrl(event.target.value)} placeholder="wss://relay.example.com/ws" /></label><label className="field">Relay access token<input required type="password" value={token} onChange={event => setToken(event.target.value)} autoComplete="off" /></label></>}
    <p className="form-note"><LockKeyhole size={15} />These settings are shared in album invitations. Share a fresh link after changing them. Provider usage limits apply; originals remain on your devices.</p>
    {album && <label className="checkbox-field"><input type="checkbox" checked={useDefault} onChange={event => setUseDefault(event.target.checked)} />Use this connection for new albums</label>}
    {profile && <button type="button" className="button subtle" onClick={() => { void library.setRelay(album?.state.id, null).then(close).catch(error => setError(errorMessage(error))); }}>{album ? 'Disable internet sharing here' : 'Remove saved default'}</button>}
    {error && <p className="form-error" role="alert">{error}</p>}<div className="modal-actions"><button type="button" className="button secondary" onClick={close}>Cancel</button><button className="button primary" disabled={busy}>Save connection settings</button></div>
  </form></Modal>;
}
