// What a phone gives its script, faked: localStorage, XMLHttpRequest and quick timers.

type Headers = Record<string, string>;
export interface Answer { status: number; body?: Uint8Array | string; headers?: Headers }
/** Null is no connection; 'silence' never answers. */
export type Server = (url: string, headers: Headers) => Answer | null | 'silence';

export const kept = new Map<string, string>();
export const asked: { url: string; headers: Headers }[] = [];
export let writes = 0;
let full = false;
let server: Server = () => null;

export function serve(next: Server): void {
  server = next;
  asked.length = 0;
}

export function forget(): void {
  kept.clear();
  writes = 0;
  full = false;
}

/** The phone's storage takes nothing more until `forget`. */
export function fill(): void { full = true; }

const host = globalThis as any;
Object.defineProperty(host, 'localStorage', { configurable: true, value: {
  getItem: (key: string) => kept.get(key) ?? null,
  setItem: (key: string, text: string) => {
    if (full) throw new Error('QuotaExceededError');
    writes++;
    kept.set(key, text);
  },
  removeItem: (key: string) => { kept.delete(key); },
} });

host.XMLHttpRequest = class {
  responseType = '';
  status = 0;
  response: unknown = null;
  responseText: string | null = null;
  onload?: () => void;
  onerror?: () => void;
  onabort?: () => void;
  private url = '';
  private headers: Headers = {};
  private answered: Headers = {};
  open(_method: string, url: string) { this.url = url; }
  setRequestHeader(name: string, value: string) { this.headers[name] = value; }
  getResponseHeader(name: string) { return this.answered[name.toLowerCase()] ?? null; }
  abort() { this.onabort?.(); }
  send() {
    asked.push({ url: this.url, headers: this.headers });
    const answer = server(this.url, this.headers);
    if (answer === 'silence') return;
    Promise.resolve().then(() => {
      if (!answer) return this.onerror?.();
      this.status = answer.status;
      this.answered = answer.headers ?? {};
      const body = answer.body ?? '';
      if (this.responseType !== 'arraybuffer') this.responseText = body as string;
      else this.response = typeof body === 'string' ? new ArrayBuffer(0) : body.slice().buffer;
      this.onload?.();
    });
  }
};

/** A second passes in a millisecond. */
const realTimeout = host.setTimeout;
if (realTimeout) host.setTimeout = (run: () => void, ms: number) => realTimeout(run, ms / 1000);
