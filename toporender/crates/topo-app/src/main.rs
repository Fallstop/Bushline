//! Desktop viewer: `topo-app <pack file>`.

fn main() -> anyhow::Result<()> {
    let path = std::env::args().nth(1).ok_or_else(|| anyhow::anyhow!("usage: topo-app <pack file>"))?;
    topo_app::run(std::fs::read(&path)?)
}
