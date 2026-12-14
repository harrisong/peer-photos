import { useEffect, useState } from 'react';
import type { BrowserLibrary } from '../storage/library';
import type { Album } from '../core/models';

export function AutoSyncToggle({ album, library }: { album: Album; library: BrowserLibrary }) {
  const enabled = album.autoSync !== false;
  const [checked, setChecked] = useState(enabled); const [saving, setSaving] = useState(false); const [error, setError] = useState('');
  useEffect(() => setChecked(enabled), [enabled]);
  return <><label className="checkbox-field"><input type="checkbox" checked={checked} disabled={saving} onChange={event => {
    const value = event.target.checked; setChecked(value); setSaving(true); setError('');
    void library.setAutoSync(album.state.id, value).catch(error => { setChecked(enabled); setError(error.message); }).finally(() => setSaving(false));
  }} />Sync automatically while open</label>{error && <p role="alert" className="form-error">{error}</p>}</>;
}
