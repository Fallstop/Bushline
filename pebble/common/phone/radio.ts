import { ASK, PROTOCOL, TELL } from './messages.ts';
import { Reader, Writer } from './bytes.ts';

const TRIES = 4;
const RETRY_MS = 400;
const BODY_MOST = 1900;  // what any watch and phone app can take, until the watch says more

type Take = (body: Reader) => void;

/** Messages to and from the watch: one at a time, in order, each tried again if the watch was busy. */
export class Radio {
  /** The longest body the watch takes. It says so in each of its messages. */
  most = BODY_MOST;
  private last: Promise<unknown> = Promise.resolve();
  private readonly greeting: () => Uint8Array;
  private readonly takes: { [type: number]: Take };

  /** `greeting` is what the watch is told whenever it or this script starts, after the version. */
  constructor(greeting: () => Uint8Array, takes: { [type: number]: Take }) {
    this.greeting = greeting;
    this.takes = takes;
    Pebble.addEventListener('ready', () => this.greet());
    Pebble.addEventListener('appmessage', (event) => {
      const { Type, Room, Body } = event.payload;
      const body = new Reader(Uint8Array.from(Body ?? []));
      this.most = Room;
      if (Type === ASK.hello) this.greet();
      else this.takes[Type]?.(body);
    });
  }

  greet(): void { this.send(TELL.ready, new Writer().u8(PROTOCOL).put(this.greeting()).done()); }

  /** Whether the watch took it. */
  send(type: number, body: Uint8Array): Promise<boolean> {
    const sent = this.last.then(() => attempt({ Type: type, Body: Array.from(body) }, TRIES));
    this.last = sent;
    return sent;
  }
}

function attempt(message: { Type: number; Body: number[] }, tries: number): Promise<boolean> {
  return new Promise((resolve) => {
    Pebble.sendAppMessage(message, () => resolve(true), () => {
      if (tries <= 1) return resolve(false);
      setTimeout(() => { attempt(message, tries - 1).then(resolve); }, RETRY_MS * (TRIES - tries + 1));
    });
  });
}
