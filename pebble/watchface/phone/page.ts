import { answerPage } from '../../common/phone/page.ts';
import type { Store } from '../../common/phone/store.ts';

/** In the order of struct Settings in src/c/face.h. */
const FIELDS = ['layout', 'level', 'line', 'often'];
const USUAL = [3, 2, 0, 10];  // as in main.c

/** The settings as the watch takes them, or nothing before the wearer has chosen any. */
export const chosen = (store: Store) => Uint8Array.from(store.get<number[]>('settings') ?? []);

/** Serves the settings page (config/index.html). `changed` is called at each choice. */
export function openPage(store: Store, changed: () => void): void {
  answerPage({
    load: () => {
      const values = store.get<number[]>('settings') ?? USUAL, settings: { [field: string]: number } = {};
      FIELDS.forEach((field, i) => { settings[field] = values[i]; });
      return settings;
    },
    save: ({ settings }: { settings: { [field: string]: number } }) => {
      if (!store.set('settings', FIELDS.map((field) => settings[field]))) throw new Error('Not saved. The phone has no room left.');
      changed();
    },
  });
}
