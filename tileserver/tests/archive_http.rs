mod common;
use bushline_tiles::{hash, http::IMMUTABLE, writer::atomic};
use common::*;
use serde_json::Value;
use std::fs;

async fn setup() -> (tempfile::TempDir, Server, String, Vec<u8>) {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let bytes: Vec<_> = (0..100003)
        .map(|i| ((i * 31 + (i >> 8)) % 256) as u8)
        .collect();
    let h = hash(&bytes);
    fs::write(
        dir.path().join("objects").join(format!("{h}.pmtiles")),
        &bytes,
    )
    .unwrap();
    let lp = dir.path().join("releases/r1/layers/osm.json");
    let mut l: Value = serde_json::from_slice(&fs::read(&lp).unwrap()).unwrap();
    l["bushline"]["overview"]["sha256"] = h.clone().into();
    l["bushline"]["overview"]["bytes"] = bytes.len().into();
    let lb = serde_json::to_vec(&l).unwrap();
    fs::write(lp, &lb).unwrap();
    let pp = dir.path().join("current.json");
    let mut p: Value = serde_json::from_slice(&fs::read(&pp).unwrap()).unwrap();
    p["layers"][0]["sha256"] = hash(&lb).into();
    p["layers"][0]["bytes"] = lb.len().into();
    let pb = serde_json::to_vec(&p).unwrap();
    fs::write(dir.path().join("releases/r1/release.json"), &pb).unwrap();
    atomic(&pp, &pb).unwrap();
    let server = Server::start(dir.path()).await;
    (dir, server, format!("/v1/o/{h}.pmtiles"), bytes)
}
#[tokio::test]
async fn archive_worker_cases() {
    let (_dir, s, path, bytes) = setup().await;
    let etag = format!("\"sha256-{}\"", hash(&bytes));
    let r = s.get(&path).await;
    assert_eq!(r.status(), 200);
    assert_eq!(r.headers()["etag"], etag);
    assert_eq!(r.headers()["content-length"], bytes.len().to_string());
    assert_eq!(r.headers()["accept-ranges"], "bytes");
    assert_eq!(r.headers()["content-type"], "application/vnd.pmtiles");
    assert_eq!(r.headers()["cache-control"], IMMUTABLE);
    assert_eq!(r.headers()["x-content-type-options"], "nosniff");
    assert!(!r.headers().contains_key("content-encoding"));
    assert_eq!(r.bytes().await.unwrap(), bytes);
    for (range, a, b) in [
        ("bytes=113-1024", 113, 1025),
        ("bytes=100000-", 100000, 100003),
        ("bytes=-3", 100000, 100003),
        ("bytes=100000-999999", 100000, 100003),
        ("bytes=-999999", 0, 100003),
        ("bytes=0-0", 0, 1),
    ] {
        let r = s
            .client
            .get(format!("{}{path}", s.url))
            .header("Range", range)
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 206, "{range}");
        assert_eq!(
            r.headers()["content-range"],
            format!("bytes {a}-{}/{}", b - 1, bytes.len())
        );
        assert_eq!(r.headers()["content-length"], (b - a).to_string());
        assert_eq!(r.bytes().await.unwrap(), bytes[a..b]);
    }
    for range in [
        "bytes=100003-",
        "bytes=99999999999999999999999-",
        "bytes=-0",
    ] {
        let r = s
            .client
            .get(format!("{}{path}", s.url))
            .header("range", range)
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 416);
        assert_eq!(r.headers()["content-range"], "bytes */100003");
        assert_eq!(r.headers()["cache-control"], "no-store");
        assert!(r.bytes().await.unwrap().is_empty());
    }
    for range in [
        "bytes=0-1,3-5",
        "bytes=nope",
        "items=0-1",
        "bytes=5-2",
        "bytes=-",
        &format!("bytes={}-", "1".repeat(129)),
    ] {
        let r = s
            .client
            .get(format!("{}{path}", s.url))
            .header("range", range)
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 200, "{range}");
        assert!(!r.headers().contains_key("content-range"));
        assert_eq!(r.bytes().await.unwrap(), bytes);
    }
    for validator in [
        "\"different\"".to_string(),
        format!("W/{etag}"),
        "Wed, 21 Oct 2037 07:28:00 GMT".to_string(),
        "bad".to_string(),
    ] {
        let r = s
            .client
            .get(format!("{}{path}", s.url))
            .header("range", "bytes=9999999-")
            .header("if-range", validator)
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 200);
        assert_eq!(r.bytes().await.unwrap(), bytes);
    }
    let r = s
        .client
        .get(format!("{}{path}", s.url))
        .header("range", "bytes=7-")
        .header("if-range", &etag)
        .send()
        .await
        .unwrap();
    assert_eq!(r.status(), 206);
    assert_eq!(r.bytes().await.unwrap(), bytes[7..]);
    for method in [reqwest::Method::GET, reqwest::Method::HEAD] {
        let r = s
            .client
            .request(method.clone(), format!("{}{path}", s.url))
            .header("if-none-match", format!("\"other\", W/{etag}"))
            .header("range", "bytes=9999999-")
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 304);
        assert!(!r.headers().contains_key("content-length"));
        assert_eq!(r.headers()["etag"], etag);
        assert_eq!(r.headers()["cache-control"], IMMUTABLE);
        assert!(r.bytes().await.unwrap().is_empty());
        let r = s
            .client
            .request(method, format!("{}{path}", s.url))
            .header("if-match", format!("W/{etag}"))
            .header("if-none-match", "*")
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 412);
        assert_eq!(r.headers()["cache-control"], "no-store");
    }
    for (name, value, code) in [
        ("if-none-match", "*", 304),
        ("if-match", "*", 200),
        ("if-match", etag.as_str(), 200),
        ("if-modified-since", "Wed, 21 Oct 2037 07:28:00 GMT", 200),
        ("if-unmodified-since", "Wed, 21 Oct 2037 07:28:00 GMT", 200),
    ] {
        assert_eq!(
            s.client
                .get(format!("{}{path}", s.url))
                .header(name, value)
                .send()
                .await
                .unwrap()
                .status(),
            code
        );
    }
    let r = s
        .client
        .head(format!("{}{path}", s.url))
        .header("range", "bytes=1-3")
        .header("if-range", "bad")
        .send()
        .await
        .unwrap();
    assert_eq!(r.status(), 200);
    assert_eq!(r.headers()["content-length"], bytes.len().to_string());
    assert!(!r.headers().contains_key("content-range"));
    assert!(r.bytes().await.unwrap().is_empty());
    let mut rebuilt = Vec::new();
    for start in (0..bytes.len()).step_by(16381) {
        let end = (start + 16380).min(bytes.len() - 1);
        let r = s
            .client
            .get(format!("{}{path}", s.url))
            .header("range", format!("bytes={start}-{end}"))
            .header("if-range", &etag)
            .send()
            .await
            .unwrap();
        assert_eq!(r.status(), 206);
        rebuilt.extend(r.bytes().await.unwrap());
    }
    assert_eq!(hash(&rebuilt), hash(&bytes));
}
#[tokio::test]
async fn errors_and_empty() {
    let (dir, s, path, _) = setup().await;
    for path in [
        format!("/v1/o/{}.pmtiles", "c".repeat(64)),
        "/objects/".into(),
        format!("{path}?url=https://example.com"),
        "/v1/o/%2fsecret".into(),
        "/v1/r/unknown/layers/osm.json".into(),
        "/v1/o/../current.json".into(),
        format!("/v1/o/{}.pmtiles", "A".repeat(64)),
    ] {
        assert_eq!(s.get(&path).await.status(), 404, "{path}");
    }
    let r = s
        .client
        .put(format!("{}{path}", s.url))
        .send()
        .await
        .unwrap();
    assert_eq!(r.status(), 405);
    assert_eq!(r.headers()["allow"], "GET, HEAD");
    let object = dir
        .path()
        .join("objects")
        .join(path.rsplit('/').next().unwrap());
    fs::write(&object, "short").unwrap();
    assert_eq!(s.get(&path).await.status(), 503);
    fs::remove_file(object).unwrap();
    assert_eq!(s.get(&path).await.status(), 404);
    // Empty objects are legal for the archive HTTP transport, independently of PMTiles parsing.
    let h = hash(&[]);
    fs::write(dir.path().join("objects").join(format!("{h}.pmtiles")), []).unwrap();
    drop(s);
    let lp = dir.path().join("releases/r1/layers/osm.json");
    let mut l: Value = serde_json::from_slice(&fs::read(&lp).unwrap()).unwrap();
    l["bushline"]["overview"]["sha256"] = h.clone().into();
    l["bushline"]["overview"]["bytes"] = 0.into();
    let lb = serde_json::to_vec(&l).unwrap();
    fs::write(lp, &lb).unwrap();
    let pp = dir.path().join("current.json");
    let mut p: Value = serde_json::from_slice(&fs::read(&pp).unwrap()).unwrap();
    p["layers"][0]["sha256"] = hash(&lb).into();
    p["layers"][0]["bytes"] = lb.len().into();
    let pb = serde_json::to_vec(&p).unwrap();
    fs::write(dir.path().join("releases/r1/release.json"), &pb).unwrap();
    atomic(&pp, &pb).unwrap();
    let s = Server::start(dir.path()).await;
    let path = format!("/v1/o/{h}.pmtiles");
    let r = s.get(&path).await;
    assert_eq!(r.status(), 200);
    assert!(r.bytes().await.unwrap().is_empty());
    assert_eq!(
        s.client
            .get(format!("{}{path}", s.url))
            .header("range", "bytes=0-")
            .send()
            .await
            .unwrap()
            .status(),
        416
    );
}
