// One compressed, hash-verified national walking network. An IndexedDB Blob allows a
// worker to read small slices without expanding the network or cloning 17 MB per leg.
import { packName } from './catalog.ts';

export interface Pointer { url: string; bytes: number; sha256: string }
export interface Network extends Pointer { file: Blob }

export async function networkPointer(signal?: AbortSignal): Promise<Pointer> {
  const reply = await fetch('/topo/network.json', { signal, cache: 'no-cache' });
  if (!reply.ok) throw new Error('Can’t reach the walking network.');
  const { url, bytes, sha256 } = await reply.json();
  if (typeof url !== 'string' || !/^\/topo\/[\w.-]+\.tnk$/.test(url) || !Number.isSafeInteger(bytes) ||
      bytes < 12 || bytes > 512 * 1024 * 1024 || !/^[a-f0-9]{64}$/.test(sha256)) throw new Error('Invalid walking network information.');
  return { url, bytes, sha256 };
}

async function database(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const request = indexedDB.open('bushline-network',1);
    request.onupgradeneeded = () => request.result.createObjectStore('keep');
    request.onerror = () => reject(request.error);
    request.onsuccess = () => resolve(request.result);
  });
}

export async function keptNetwork(includeDamaged = false): Promise<Network | undefined> {
  const db = await database();
  try {
    const held = await new Promise<Network | undefined>((resolve,reject) => {
      const get = db.transaction('keep').objectStore('keep').get('active');
      get.onsuccess = () => resolve(get.result);
      get.onerror = () => reject(get.error);
    });
    if (held && (includeDamaged || held.file.size === held.bytes)) return held;
  } finally { db.close(); }
}

export async function keepNetwork(pointer?: Pointer, signal?: AbortSignal) {
  let value: Network | undefined;
  if (pointer) {
    const res = await fetch(pointer.url, { cache: 'no-store', signal });
    if (res.status !== 200) throw new Error('Couldn’t download the walking network.');
    const file = await res.blob();
    if (file.size !== pointer.bytes) throw new Error('The network download was incomplete.');
    const digest = new Uint8Array(await crypto.subtle.digest('SHA-256',await file.arrayBuffer()));
    const sha = Array.from(digest, b => b.toString(16).padStart(2,'0')).join('');
    if (sha !== pointer.sha256) throw new Error('The network download failed verification.');
    value = { ...pointer, file };
  }
  signal?.throwIfAborted();
  const db = await database();
  try {
    await new Promise<void>((resolve,reject) => {
      const tx = db.transaction('keep','readwrite');
      tx.onabort = () => reject(tx.error);
      tx.oncomplete = () => resolve();
      const store = tx.objectStore('keep');
      if (value) store.put(value,'active');
      else store.delete('active');
    });
  } finally { db.close(); }
  if (value && 'caches' in globalThis) await caches.delete(packName(value.url)).catch(() => {});
}
