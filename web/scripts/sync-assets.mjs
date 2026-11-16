// Copies the Android app's bundled map glyphs into public/, so both apps draw
// the same type from the same files.
import { cpSync, existsSync } from 'node:fs';
const from = new URL('../../androidApp/src/main/assets/glyphs/', import.meta.url);
const to = new URL('../public/glyphs/', import.meta.url);
if (!existsSync(from)) throw new Error(`missing ${from.pathname}`);
cpSync(from, to, { recursive: true });
