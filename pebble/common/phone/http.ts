// The phone app ignores XMLHttpRequest.timeout and never reports progress, so each try has its own
// timer. A site the wearer has not allowed yet fails at once with status 0, like having no signal.

const TIMEOUT_MS = 20000;
const RETRY_MS = 1000;

/** `status` is the server's answer, or 0 when there was none. */
export class HttpError extends Error {
  readonly status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

function once(url: string, type: '' | 'arraybuffer', headers: { [name: string]: string }): Promise<XMLHttpRequest> {
  return new Promise((resolve, reject) => {
    const request = new XMLHttpRequest();
    const timer = setTimeout(() => { fail('No answer in time')(); request.abort(); }, TIMEOUT_MS);
    const fail = (why: string) => () => { clearTimeout(timer); reject(new HttpError(why, 0)); };
    request.onload = () => { clearTimeout(timer); resolve(request); };
    request.onerror = request.onabort = fail('No connection');
    request.ontimeout = fail('No answer in time');
    request.open('GET', url);
    request.responseType = type;
    for (const name of Object.keys(headers)) request.setRequestHeader(name, headers[name]);
    request.send();
  });
}

/** One more try when a second could do better: no answer, a failing server, or a body cut short. */
async function twice<T>(attempt: () => Promise<T>): Promise<T> {
  try {
    return await attempt();
  } catch (error) {
    if (error instanceof HttpError && error.status > 0 && error.status < 500) throw error;
    await new Promise<void>((resolve) => { setTimeout(resolve, RETRY_MS); });
    return attempt();
  }
}

/** `value`, in so many milliseconds: for what must not wait longer than that. */
export const after = <T>(ms: number, value: T) => new Promise<T>((resolve) => { setTimeout(() => resolve(value), ms); });

const wrongStatus = (request: XMLHttpRequest) => new HttpError(`The server answered ${request.status}`, request.status);

/** The file, or its bytes `first` to `last` inclusive, and never anything else in their place. */
export function read(url: string, first?: number, last?: number): Promise<Uint8Array> {
  const count = first === undefined || last === undefined ? null : last - first + 1;
  return twice(async () => {
    const request = await once(url, 'arraybuffer', count === null ? {} : { Range: `bytes=${first}-${last}` });
    if (request.status !== (count === null ? 200 : 206)) throw wrongStatus(request);
    const bytes = new Uint8Array(request.response);
    if (count !== null && bytes.length !== count) throw new HttpError(`Got ${bytes.length} bytes of ${count}`, 0);
    return bytes;
  });
}

/** The document and its ETag, or null when it is still the one `etag` names. */
export function jsonSince<T>(url: string, etag: string | null): Promise<{ body: T; etag: string | null } | null> {
  return twice(async () => {
    const request = await once(url, '', etag ? { 'If-None-Match': etag } : {});
    if (etag && request.status === 304) return null;
    if (request.status !== 200) throw wrongStatus(request);
    try {
      return { body: JSON.parse(request.responseText) as T, etag: request.getResponseHeader('ETag') };
    } catch {
      // The page of a network that wants a login, for one.
      throw new HttpError('Not what was asked for', request.status);
    }
  });
}
