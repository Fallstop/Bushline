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
#[tokio::test]
async fn json_metadata_negotiates_gzip() {
    use std::io::Read;
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let ask = |path: &str, accept: Option<&str>, etag: Option<String>| {
        let mut r = s.client.get(format!("{}{path}", s.url));
        if let Some(accept) = accept {
            r = r.header("accept-encoding", accept);
        }
        if let Some(etag) = etag {
            r = r.header("if-none-match", etag);
        }
        async move { r.send().await.unwrap() }
    };
    for path in [
        "/v1/release",
        "/v1/r/r1/layers/osm.json",
        "/v1/r/r1/layers/osm/cells.json",
    ] {
        let plain = ask(path, None, None).await;
        assert!(plain.headers().get("content-encoding").is_none(), "{path}");
        assert_eq!(plain.headers()["vary"], "accept-encoding");
        let plain_etag = plain.headers()["etag"].to_str().unwrap().to_owned();
        let stored = plain.bytes().await.unwrap();
        assert_eq!(
            plain_etag,
            format!("\"sha256-{}\"", bushline_tiles::hash(&stored))
        );
        // Refusals and other codings get the stored bytes, like a client that sends nothing.
        let refusals = [
            "identity",
            "gzip;q=0",
            "br, gzip; q=0.0",
            "deflate",
            "*",
            "gzip, gzip;q=0",
            "gzip;q=abc",
            "gzip; q =0",
            "gzip;q=2",
        ];
        for accept in refusals {
            let r = ask(path, Some(accept), None).await;
            assert!(
                r.headers().get("content-encoding").is_none(),
                "{path} {accept}"
            );
            assert_eq!(r.bytes().await.unwrap(), stored);
        }
        for accept in ["gzip", "br, GZIP;q=0.5", "x-gzip", "deflate,gzip"] {
            let r = ask(path, Some(accept), None).await;
            assert_eq!(r.status(), 200);
            assert_eq!(r.headers()["content-encoding"], "gzip", "{path} {accept}");
            assert_eq!(r.headers()["vary"], "accept-encoding");
            assert_eq!(r.headers()["content-type"], "application/json");
            let etag = r.headers()["etag"].to_str().unwrap().to_owned();
            let length = r.headers()["content-length"].to_str().unwrap().to_owned();
            let packed = r.bytes().await.unwrap();
            assert!(packed.len() < stored.len());
            assert_eq!(length, packed.len().to_string());
            // Each representation is validated by the hash of its own bytes.
            assert_eq!(
                etag,
                format!("\"sha256-{}\"", bushline_tiles::hash(&packed))
            );
            assert_ne!(etag, plain_etag);
            let mut decoded = Vec::new();
            flate2::read::GzDecoder::new(&packed[..])
                .read_to_end(&mut decoded)
                .unwrap();
            assert_eq!(decoded, stored);
            let fresh = ask(path, Some(accept), Some(etag.clone())).await;
            assert_eq!(fresh.status(), 304);
            assert_eq!(fresh.headers()["vary"], "accept-encoding");
            // A validator from the other representation is not this one's.
            assert_eq!(
                ask(path, Some(accept), Some(plain_etag.clone()))
                    .await
                    .status(),
                200
            );
            assert_eq!(ask(path, None, Some(etag.clone())).await.status(), 200);
            let request = |method: reqwest::Method| {
                s.client
                    .request(method, format!("{}{path}", s.url))
                    .header("accept-encoding", accept)
            };
            let head = request(reqwest::Method::HEAD).send().await.unwrap();
            assert_eq!(head.headers()["content-encoding"], "gzip");
            assert_eq!(head.headers()["content-length"], length.as_str());
            assert_eq!(head.headers()["etag"], etag.as_str());
            assert!(head.bytes().await.unwrap().is_empty());
            let other = request(reqwest::Method::GET)
                .header("if-match", plain_etag.clone())
                .send()
                .await
                .unwrap();
            assert_eq!(other.status(), 412);
            assert!(other.headers().get("vary").is_none());
        }
    }
    let missing = ask("/v1/r/r1/layers/none.json", Some("gzip"), None).await;
    assert_eq!(missing.status(), 404);
    assert!(missing.headers().get("vary").is_none());
    // Tiles and archives are never negotiated.
    let tile = ask("/v1/r/r1/t/osm/12/0/0", Some("identity"), None).await;
    assert_eq!(tile.headers()["content-encoding"], "gzip");
    assert!(tile.headers().get("vary").is_none());
}
