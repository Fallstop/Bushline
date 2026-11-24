#![allow(dead_code)]
use bushline_tiles::{
    assemble::{LayerConfig, assemble},
    directory::{Entry, encode},
    routes,
    store::Store,
};
use serde_json::json;
use std::{fs, path::Path, sync::Arc, time::Duration};
pub fn source(path: &Path, gzip: bool) {
    use bushline_tiles::coords::tile_id;
    use std::io::Write;
    let mut ids = vec![
        tile_id(11, 0, 0),
        tile_id(12, 0, 0),
        tile_id(12, 1, 0),
        tile_id(13, 2, 0),
    ];
    ids.sort();
    let mut data = Vec::new();
    let mut entries = Vec::new();
    for id in ids {
        let mut bytes = format!("tile-{id}").into_bytes();
        if gzip {
            let mut gz = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
            gz.write_all(&bytes).unwrap();
            bytes = gz.finish().unwrap();
        }
        entries.push(Entry {
            id,
            offset: data.len() as u64,
            length: bytes.len() as u64,
            run: 1,
        });
        data.extend(bytes);
    }
    let root = encode(&entries);
    let meta = br#"{"vector_layers":[{"id":"roads","fields":{}}]}"#;
    let mut h = [0u8; 127];
    h[..8].copy_from_slice(b"PMTiles\x03");
    let fields = [
        127,
        root.len() as u64,
        127 + root.len() as u64,
        meta.len() as u64,
        127 + root.len() as u64 + meta.len() as u64,
        0,
        127 + root.len() as u64 + meta.len() as u64,
        data.len() as u64,
        4,
        4,
        4,
    ];
    for (i, n) in fields.iter().enumerate() {
        h[8 + i * 8..16 + i * 8].copy_from_slice(&n.to_le_bytes());
    }
    h[96] = 1;
    h[97] = 1;
    h[98] = if gzip { 2 } else { 1 };
    h[99] = if gzip { 1 } else { 2 };
    h[100] = 11;
    h[101] = 13;
    h[118] = 11;
    for (at, degrees) in [(102, 170), (106, -45), (110, 175), (114, -40)] {
        h[at..at + 4].copy_from_slice(&(degrees * 10_000_000i32).to_le_bytes());
    }
    let mut f = fs::File::create(path).unwrap();
    f.write_all(&h).unwrap();
    f.write_all(&root).unwrap();
    f.write_all(meta).unwrap();
    f.write_all(&data).unwrap();
}
pub fn config(path: &Path, gzip: bool) -> LayerConfig {
    serde_json::from_value(json!({"id":if gzip{"osm"}else{"png"},"name":"test fixture","input":path,"cellZoom":12,"attribution":"test","sources":[{"id":"test","title":"Test source","licence":"CC-BY-4.0","licenceUrl":"https://creativecommons.org/licenses/by/4.0/","licensors":[],"producers":[]}],"encoding":{},"tileSize":256,"schema":{"name":"test","version":"1"}})).unwrap()
}
pub fn build(dir: &Path, release: &str, retained: &[String]) {
    let src = dir.join("input.pmtiles");
    source(&src, true);
    assemble(
        dir,
        release,
        "2026-11-01T00:00:00Z",
        &[config(&src, true)],
        retained,
    )
    .unwrap();
}
pub struct Server {
    pub url: String,
    pub client: reqwest::Client,
    task: tokio::task::JoinHandle<()>,
}
impl Server {
    pub async fn start(dir: &Path) -> Self {
        Self::serve(Store::new(dir.to_owned())).await
    }
    /// Verifies metadata on every request, for tests that edit published files in place and
    /// cannot wait out the production recheck interval.
    pub async fn strict(dir: &Path) -> Self {
        Self::serve(Store::with_recheck(dir.to_owned(), Duration::ZERO)).await
    }
    async fn serve(store: Store) -> Self {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let url = format!("http://{}", listener.local_addr().unwrap());
        let router = routes::router(Arc::new(store));
        let task = tokio::spawn(async move {
            axum::serve(routes::listener(listener), router)
                .await
                .unwrap();
        });
        Self {
            url,
            client: reqwest::Client::new(),
            task,
        }
    }
    pub async fn get(&self, path: &str) -> reqwest::Response {
        self.client
            .get(format!("{}{path}", self.url))
            .send()
            .await
            .unwrap()
    }
}
impl Drop for Server {
    fn drop(&mut self) {
        self.task.abort();
    }
}
