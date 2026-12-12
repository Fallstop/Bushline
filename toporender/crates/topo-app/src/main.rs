//! Desktop viewer: `topo-app <pack file>`.

#[cfg(not(target_arch = "wasm32"))]
fn main() -> anyhow::Result<()> {
    let path = std::env::args().nth(1).ok_or_else(|| anyhow::anyhow!("usage: topo-app <pack file>"))?;
    topo_app::run_file(std::fs::File::open(&path)?)
}

#[cfg(target_arch = "wasm32")]
fn main() {}
