// All a script may use beyond ES2015: the hosts share no DOM, fetch, TextDecoder or crypto.

interface XMLHttpRequest {
  responseType: '' | 'arraybuffer';
  readonly status: number;
  readonly response: ArrayBuffer;
  readonly responseText: string;
  onload: (() => void) | null;
  onerror: (() => void) | null;
  onabort: (() => void) | null;
  ontimeout: (() => void) | null;
  open(method: 'GET', url: string): void;
  setRequestHeader(name: string, value: string): void;
  getResponseHeader(name: string): string | null;
  send(): void;
  abort(): void;
}
declare const XMLHttpRequest: { new (): XMLHttpRequest };

declare const localStorage: {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
};

declare function atob(base64: string): string;
declare function btoa(latin1: string): string;
declare function setTimeout(run: () => void, ms: number): number;
declare function clearTimeout(id: number): void;

interface Position {
  coords: { latitude: number; longitude: number; accuracy: number; altitude?: number | null; heading?: number | null; speed?: number | null };
}
declare const navigator: {
  geolocation: {
    getCurrentPosition(take: (p: Position) => void, fail: (e: { message?: string }) => void, options: { maximumAge: number; timeout: number }): void;
    /** `frequency` is the phone app's own: milliseconds between fixes. */
    watchPosition(take: (p: Position) => void, fail: (e: { message?: string }) => void, options: { enableHighAccuracy: boolean; frequency: number }): number;
    clearWatch(id: number): void;
  };
};

interface PebbleEvents {
  ready: object;
  appmessage: { payload: { [key: string]: any } };
  showConfiguration: object;
  webviewclosed: { response?: string };
  /** From the settings page's Pebble.sendMessage. */
  configmessage: { data: any; respond(answer: unknown): void };
}
declare const Pebble: {
  addEventListener<K extends keyof PebbleEvents>(name: K, take: (event: PebbleEvents[K]) => void): void;
  sendAppMessage(message: { [key: string]: unknown }, done?: () => void, failed?: () => void): void;
  openURL(url: string): void;
  insertTimelinePin?(pin: object): void;
  deleteTimelinePin?(id: string): void;
};
declare const console: { log(...what: unknown[]): void };
/** The Bushline server, set when the script is bundled. */
declare const ORIGIN: string;
