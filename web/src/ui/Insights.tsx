import type { Photo } from '../core/models';
import { MapPin, ScanFace } from 'lucide-react';

export function PhotoInsights({ photo, map, retry }: { photo: Photo; map: () => void; retry: () => void }) {
  if (photo.info.mimeType.startsWith('video/')) return null;
  const insights = photo.insights;
  return <div className="photo-insights" aria-label="Local image analysis">
    <span><ScanFace size={17} />{!insights ? 'Analyzing on this device…' : insights.error ? 'Face analysis unavailable' : `${insights.faces.length} face${insights.faces.length === 1 ? '' : 's'} detected`}</span>
    {!!photo.semanticTags?.objects.length && <span>Objects: {photo.semanticTags.objects.join(", ")}</span>}
    {photo.semanticTags?.nearbyCity && <span>Near {photo.semanticTags.nearbyCity}</span>}
    {insights?.error && <button className="button subtle" onClick={retry}>Retry analysis</button>}
    {insights?.location ? <button className="button subtle" onClick={map}><MapPin size={17} />{insights.location.latitude.toFixed(5)}, {insights.location.longitude.toFixed(5)} · View map</button> : insights && <span>No GPS metadata</span>}
  </div>;
}
