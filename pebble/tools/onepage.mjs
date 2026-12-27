import { readFileSync } from 'node:fs';
import { join } from 'node:path';

/** A project's settings page with its styles, scripts and pictures in it: the phone app takes one file. */
export function onePage(project) {
  const beside = (file, as) => readFileSync(join(project, 'config', file), as);
  return beside('index.html', 'utf8')
    .replace(/<link rel="stylesheet" href="(.+?)">/g, (_, file) => `<style>\n${beside(file, 'utf8')}</style>`)
    .replace(/<script src="(.+?)">/g, (_, file) => `<script>\n${beside(file, 'utf8')}`)
    .replace(/pictures\/[\w-]+\.webp/g, (file) => `data:image/webp;base64,${beside(file, 'base64')}`);
}
