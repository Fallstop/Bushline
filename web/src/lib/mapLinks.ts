import { parseCoordinates, type LngLat } from './geo.ts';

// Only share the named point or public feature. The current camera may be
// following the sender, and a saved place can also have private notes.
function locationHash(at: LngLat, zoom: number) {
  return `#map=${zoom}/${at[1].toFixed(6)}/${at[0].toFixed(6)}`;
}

function label(value: string | null) {
  return value?.replace(/[\u0000-\u001f\u007f\u202a-\u202e\u2066-\u2069]/g, ' ').trim().slice(0, 160).replace(/[\ud800-\udbff]$/, '') || undefined;
}

export function pinLink(at: LngLat, name?: string) {
  const params = new URLSearchParams({ pin: '1' });
  const title = label(name ?? null);
  if (title) params.set('label', title);
  return locationHash(at, 14) + '&' + params;
}

export function docLink(id: string, at: LngLat, line: boolean) {
  return locationHash(at, line ? 10 : 14) + '&doc=' + encodeURIComponent(id);
}

export type MapLink = { kind: 'doc'; id: string } | { kind: 'pin'; at: LngLat; name?: string };

/** Also accept DOC links shared before the switch to fragments. */
export function mapLink(url: URL): MapLink | undefined {
  const hash = new URLSearchParams(url.hash.slice(1));
  const id = hash.get('doc') ?? url.searchParams.get('doc');
  if (id && /^doc(?:-walk)?:[a-z0-9_.-]{1,128}$/i.test(id)) return {kind: 'doc', id};
  if (hash.get('pin') !== '1') return;
  const camera = hash.get('map')?.split('/');
  if (!camera || camera.length < 3 || camera.slice(0, 3).some(v => !/^-?\d+(?:\.\d+)?$/.test(v))) return;
  const [zoom, lat, lng] = camera.map(Number);
  if (zoom < 0 || zoom > 24 || Math.abs(lat) > 85.051129 || Math.abs(lng) > 180) return;
  return {kind: 'pin', at: [lng, lat], name: label(hash.get('label'))};
}

/** A search paste is data. A named point or feature can be resolved without visiting its URL.
 * Android also shares a card with the name, coordinates, optional NZTM and a matching map link. */
export function pastedLocation(text: string): MapLink | undefined {
  if (text.length > 8192) return;
  const raw = text.trim();
  if (/[\r\n]/.test(raw)) {
    const lines = raw.split(/[\r\n]+/).map(s => s.trim()).filter(Boolean);
    if (lines.length < 2 || lines.length > 4) return;
    const link = pastedLocation(lines.at(-1)!);
    if (link?.kind === 'pin' && !link.name && lines.length >= 3) {
      const position = parseCoordinates(lines[1]);
      if (position?.[0] === link.at[0] && position[1] === link.at[1])
        return { ...link, name:label(lines[0]) };
    }
    return link;
  }
  if (raw.length > 4096 || !/^(?:https?:\/\/|geo:)/i.test(raw)) return;
  let url: URL;
  try { url = new URL(raw); } catch { return; }
  if (url.username || url.password || /%(?![\da-f]{2})/i.test(raw)) return;
  if (url.protocol === 'geo:') {
    const query = url.searchParams.get('q');
    if (query) {
      const at = parseCoordinates(query.split('(')[0]);
      if (at) return { kind:'pin', at, name:label(query.match(/\((.*)\)$/s)?.[1] ?? null) };
      return;
    }
  } else {
    const params = new URLSearchParams(url.hash.slice(1));
    if (params.has('pin') || params.has('doc') || url.searchParams.has('doc')) return mapLink(url);
  }
  const at = parseCoordinates(raw);
  if (at) return {kind:'pin',at};
}
