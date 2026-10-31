declare namespace Cloudflare {
  interface Env { MAPS: R2Bucket }
  interface GlobalProps { mainModule: typeof import('./index') }
}
