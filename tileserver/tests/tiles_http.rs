mod common;
use bushline_tiles::{archive::Archive, coords::tile_id, http::IMMUTABLE};
use common::*;
use std::fs;
#[tokio::test]
async fn tiles_metadata_and_validation() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let input = Archive::open(&dir.path().join("input.pmtiles")).unwrap();
    for (z, x, y) in [(11, 0, 0), (12, 0, 0), (12, 1, 0), (13, 2, 0)] {
        let path = format!("/v1/r/r1/t/osm/{z}/{x}/{y}");
        let r = s
            .client
            .get(format!("{}{path}", s.url))
            .header("range", "bytes=0-0")
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 200);
        assert_eq!(
            r.headers()["content-type"],
            "application/vnd.mapbox-vector-tile"
        );
        assert_eq!(r.headers()["content-encoding"], "gzip");
        assert_eq!(r.headers()["cache-control"], IMMUTABLE);
        let n = r.headers()["content-length"].clone();
        let etag = r.headers()["etag"].clone();
        assert_eq!(
            r.bytes().await.unwrap(),
            input.tile(tile_id(z, x, y)).unwrap().unwrap()
        );
        let h = s
            .client
            .head(format!("{}{path}", s.url))
            .send()
            .await
            .unwrap();
        assert_eq!(h.headers()["content-length"], n);
        assert!(h.bytes().await.unwrap().is_empty());
        assert_eq!(
            s.client
                .get(format!("{}{path}", s.url))
                .header("if-none-match", etag)
                .send()
                .await
                .unwrap()
                .status(),
            304
        );
    }
    for path in [
        "/v1/r/r1/t/osm/13/0/0",
        "/v1/r/r1/t/osm/12/2/0",
        "/v1/r/r1/t/osm/13/3/0",
    ] {
        let r = s.get(path).await;
        assert_eq!(r.status(), 204);
        assert!(!r.headers().contains_key("content-length"));
        assert!(r.bytes().await.unwrap().is_empty());
    }
    for path in [
        "/v1/r/r1/t/osm/10/0/0",
        "/v1/r/r1/t/osm/14/0/0",
        "/v1/r/r1/t/osm/32/0/0",
        "/v1/r/r1/t/osm/12/4096/0",
        "/v1/r/r1/t/osm/12/0/4096",
        "/v1/r/r1/t/osm/-1/0/0",
        "/v1/r/r1/t/osm/+12/0/0",
        "/v1/r/R1/layers/osm.json",
        "/v1/r/r1/t/no/12/0/0",
        "/v1/release?",
        "/v1/%72elease",
    ] {
        assert_eq!(s.get(path).await.status(), 404, "{path}");
    }
    for path in [
        "/v1/release",
        "/v1/r/r1/layers/osm.json",
        "/v1/r/r1/layers/osm/cells.json",
    ] {
        let r = s.get(path).await;
        assert_eq!(r.status(), 200);
        let headers = r.headers().clone();
        assert_eq!(headers["content-type"], "application/json");
        assert_eq!(
            headers["cache-control"],
            if path == "/v1/release" {
                "no-cache"
            } else {
                IMMUTABLE
            }
        );
        let bytes = r.bytes().await.unwrap();
        assert_eq!(
            headers["etag"],
            format!("\"sha256-{}\"", bushline_tiles::hash(&bytes))
        );
        let r = s
            .client
            .head(format!("{}{path}", s.url))
            .header("range", "bytes=1-2")
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 200);
        assert_eq!(r.headers()["content-length"], bytes.len().to_string());
        assert!(r.bytes().await.unwrap().is_empty());
        assert_eq!(
            s.client
                .get(format!("{}{path}", s.url))
                .header("if-none-match", headers["etag"].clone())
                .send()
                .await
                .unwrap()
                .status(),
            304
        );
        assert_eq!(
            s.client
                .get(format!("{}{path}", s.url))
                .header("if-match", "bad")
                .send()
                .await
                .unwrap()
                .status(),
            412
        );
    }
    assert_eq!(s.get("/healthz").await.status(), 200);
}
#[tokio::test]
async fn pointer_swap_retention_and_failure() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let old = s.get("/v1/release").await.bytes().await.unwrap();
    build(dir.path(), "r2", &["r1".into()]);
    assert_eq!(s.get("/v1/r/r1/layers/osm.json").await.status(), 200);
    let new = s.get("/v1/release").await.bytes().await.unwrap();
    assert_ne!(old, new);
    let task = tokio::spawn({
        let url = s.url.clone();
        let client = s.client.clone();
        let old = old.clone();
        let new = new.clone();
        async move {
            for _ in 0..100 {
                let b = client
                    .get(format!("{url}/v1/release"))
                    .send()
                    .await
                    .unwrap()
                    .bytes()
                    .await
                    .unwrap();
                assert!(b == old || b == new);
            }
        }
    });
    for n in 0..30 {
        bushline_tiles::writer::atomic(
            &dir.path().join("current.json"),
            if n % 2 == 0 { &old } else { &new },
        )
        .unwrap();
        tokio::task::yield_now().await;
    }
    task.await.unwrap();
    build(dir.path(), "r3", &[]);
    assert_eq!(s.get("/v1/r/r1/layers/osm.json").await.status(), 404);
    assert_eq!(s.get("/v1/r/r2/t/osm/12/0/0").await.status(), 404);
    let strict = Server::strict(dir.path()).await;
    assert_eq!(strict.get("/v1/r/r3/layers/osm.json").await.status(), 200);
    fs::write(dir.path().join("releases/r3/layers/osm.json"), "{}").unwrap();
    assert_eq!(strict.get("/v1/r/r3/layers/osm.json").await.status(), 503);
    for bytes in [b"{}".to_vec(), vec![b' '; 256 * 1024 + 1]] {
        fs::write(dir.path().join("current.json"), bytes).unwrap();
        assert_eq!(s.get("/v1/release").await.status(), 503);
        assert_eq!(s.get("/v1/r/r3/t/osm/12/0/0").await.status(), 503);
    }
    fs::remove_file(dir.path().join("current.json")).unwrap();
    assert_eq!(s.get("/healthz").await.status(), 503);
    assert_eq!(s.get("/not-a-route").await.status(), 404);
}
#[tokio::test]
async fn h2c() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let client = reqwest::Client::builder()
        .http2_prior_knowledge()
        .build()
        .unwrap();
    let r = client
        .get(format!("{}/v1/release", s.url))
        .send()
        .await
        .unwrap();
    assert_eq!(r.version(), reqwest::Version::HTTP_2);
    assert_eq!(r.status(), 200);
}
