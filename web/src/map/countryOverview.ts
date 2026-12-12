import type { LayerJson } from '../lib/api';

// The same eight compact Protomaps tiles as Android, built by tooling/maps/country_overview.py.
// Vite gives each its own content address. A close-up first view never requests these files.
const tiles = import.meta.glob<string>('../../../androidApp/src/main/assets/overview/*/*/*.pbf',
  { eager: true, query: '?url&no-inline', import: 'default' });
const archive = 'fd8930ce62776210b336e95ae210e6194d57112e00b304619f7b4f4bfe7ae251';

/** Use the bundled overview only when it matches the current archive. */
export function countryOverview(layer: LayerJson | undefined) {
  if (layer?.bushline.overview?.sha256 !== archive) return undefined;
  const aliases = new Map<string, string>();
  for (const [file, path] of Object.entries(tiles)) {
    const [z, x, y] = file.slice(0, -4).split('/').slice(-3);
    for (const template of layer.tiles) {
      const request = template.replace('{z}', z).replace('{x}', x).replace('{y}', y);
      aliases.set(location.origin + request, new URL(path, location.href).href);
    }
  }
  return (url: string) => ({ url: aliases.get(url) ?? url });
}
