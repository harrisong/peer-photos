import { useState, useSyncExternalStore } from 'react';
import { FolderDown } from 'lucide-react';
import type { FolderSync } from '../storage/folder-sync';

export function FolderSettings({ folders }: { folders: FolderSync }) {
  const state = useSyncExternalStore(folders.subscribe, folders.getSnapshot);
  const [error, setError] = useState(''); const [choosing, setChoosing] = useState(false);
  function perform(action: () => Promise<void>) { setError(''); setChoosing(true); void action().catch(error => { if (error.name !== 'AbortError') setError(error.message); }).finally(() => setChoosing(false)); }
  return <section className="panel">
    <h2><FolderDown size={22} />Save originals to a folder</h2>
    <p>Automatically save imported and received photos as normal files on this computer. Choose Pictures or any folder you prefer.</p>
    {state.folder && <p><strong>Destination: {state.folder}</strong></p>}
    <p role="status">{state.message}</p>
    {state.supported ? <div className="panel-actions">
      <button className="button primary" disabled={choosing} onClick={() => perform(() => folders.choose())}>{state.folder ? 'Change folder' : 'Choose Pictures or another folder'}</button>
      {state.folder && state.phase === 'permission' && <button className="button primary" disabled={choosing} onClick={() => perform(() => folders.allow())}>Allow folder access</button>}
      {state.folder && <><button className="button secondary" disabled={choosing || state.phase === 'saving'} onClick={() => perform(() => folders.recheck())}>Save all originals now</button><button className="button subtle" disabled={choosing} onClick={() => perform(() => folders.disconnect())}>Stop saving to folder</button></>}
    </div> : <p>Use Chrome or Edge for automatic folder saving. In this browser, use Download original in the photo viewer.</p>}
    <p className="small muted">Choose and authorize the destination once. Your browser may ask you to allow access again after reopening. Existing edits and files are preserved; removing photos in PeerPhotos does not delete folder copies.</p>
    {error && <p role="alert" className="form-error">{error}</p>}
  </section>;
}
