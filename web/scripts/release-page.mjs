// Fills dist/download.html with the newest release on GitHub. Runs on every deploy, and .github/workflows/deploy-web.yml
// deploys again when a release is published, changed or withdrawn. A failure stops the deploy: the page that is live stays.
import { readFile, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';

const REPOSITORY = 'Fallstop/Bushline';
const text = (s) => s.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

/** The page for one release, as GitHub's API describes it. */
export function fill(page, release) {
  const tag = release.tag_name.match(/^v(\d+\.\d+\.\d+)-build\.(\d+)$/);
  const apks = release.assets.filter((a) => a.name.endsWith('.apk'));
  // The updater in the app needs the checksum, so a release without one is not to go out.
  const sha = /^sha256:[0-9a-f]{64}$/.test(apks[0]?.digest);
  if (!tag || apks.length !== 1 || !sha || !apks[0].browser_download_url.startsWith(`https://github.com/${REPOSITORY}/releases/download/`))
    throw new Error(`${release.tag_name} is not a release of the app with one APK and its checksum`);
  const values = {
    __APK_URL__: text(apks[0].browser_download_url),
    __APK_SIZE__: `${Math.round(apks[0].size / 1e6)} MB`,
    __APP_VERSION__: `${tag[1]} (${tag[2]})`,
    __APP_PAGE__: text(release.html_url),
  };
  return page.replace(/__AP[KP]_[A-Z]+__/g, (name) => values[name] ?? name);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const token = process.env.GITHUB_TOKEN;
  const res = await fetch(`https://api.github.com/repos/${REPOSITORY}/releases/latest`, {
    headers: { Accept: 'application/vnd.github+json', ...(token && { Authorization: `Bearer ${token}` }) },
  });
  if (!res.ok) throw new Error(`GitHub's latest release: HTTP ${res.status}`);
  const release = await res.json();
  const file = new URL('../dist/download.html', import.meta.url);
  await writeFile(file, fill(await readFile(file, 'utf8'), release));
  console.log(`download page: ${release.tag_name}`);
}
