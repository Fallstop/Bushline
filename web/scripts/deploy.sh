#!/bin/sh
# Builds the site and deploys it to Cloudflare Workers. Reads from the
# environment, else from the repository's ignored .env (CI sets them from
# secrets and authenticates wrangler with CLOUDFLARE_API_TOKEN):
#   BUSHLINE_API_ORIGIN  the tile server the Worker proxies /v1 and /topo to
#   BUSHLINE_WEB_DOMAIN  the custom domain the site is served on
#   BUSHLINE_TOPO  "rust" for the Rust version of the vector Topo renderer (optional)
#   BUSHLINE_CF_ACCOUNT_ID  the Cloudflare account that holds the domain (optional
#                           when the login has only one account)
set -eu
here="$(cd "$(dirname "$0")/.." && pwd)"
env_file="$here/../.env"
get() {
  eval "v=\${$1:-}"
  [ -n "$v" ] || [ ! -f "$env_file" ] || v="$(sed -n "s/^$1=//p" "$env_file" | tail -n1)"
  printf '%s' "$v"
}
origin="$(get BUSHLINE_API_ORIGIN)"
domain="$(get BUSHLINE_WEB_DOMAIN)"
[ -n "$origin" ] && [ -n "$domain" ] || { echo "Set BUSHLINE_API_ORIGIN and BUSHLINE_WEB_DOMAIN in the environment or $env_file" >&2; exit 1; }
account="$(get BUSHLINE_CF_ACCOUNT_ID)"
[ -n "$account" ] && export CLOUDFLARE_ACCOUNT_ID="$account"
cd "$here"
BUSHLINE_TOPO="$(get BUSHLINE_TOPO)"
export BUSHLINE_TOPO="${BUSHLINE_TOPO:-blood}"
sh scripts/build-topo.sh
pnpm build
node scripts/precompress.mjs
# The deploy config adds the domain to the committed one; it stays out of git.
node -e '
const fs = require("fs");
const src = fs.readFileSync("wrangler.jsonc", "utf8").replace(/^\s*\/\/.*$/gm, "");
const c = JSON.parse(src);
c.routes = [{ pattern: process.argv[1], custom_domain: true }];
c.vars = { ORIGIN: process.argv[2] };
fs.writeFileSync("wrangler.deploy.jsonc", JSON.stringify(c, null, 2));
' "$domain" "$origin"
pnpm exec wrangler deploy -c wrangler.deploy.jsonc
