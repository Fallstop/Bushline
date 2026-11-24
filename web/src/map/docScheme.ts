/** The URL scheme the DOC layers' sources load by: `doc-json://<the id of a blob: URL>` (see maplibre.worker.ts). */
export const DOC_SCHEME = 'doc-json';

/** A blob: URL as a URL MapLibre's worker fetches itself. */
export const docUrl = (blobUrl: string) => `${DOC_SCHEME}://${blobUrl.slice(blobUrl.lastIndexOf('/') + 1)}`;
