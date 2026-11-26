mod common;
use bushline_tiles::{hash, live::LIMIT};
use common::*;
use std::{fs, io::Read, path::Path};

const PATH: &str = "/v1/live/doc-alerts.json";

/// The refresh job's write: a whole new file renamed over the old one.
fn publish(dir: &Path, bytes: &[u8]) {
    let live = dir.join("live");
    fs::create_dir_all(&live).unwrap();
    fs::write(live.join(".tmp"), bytes).unwrap();
    fs::rename(live.join(".tmp"), live.join("doc-alerts.json")).unwrap();
}
fn body(checked: &str) -> Vec<u8> {
    let feature = r#"{"type":"Feature","id":"doc:HUT-A","geometry":null,"properties":{"kind":"hut","name":"Hut A","alerts":[{"heading":"Bridge out","blocks":[["p","Use the ford."]]}]}}"#;
    format!(
        r#"{{"schemaVersion":1,"dataset":"doc-guide","checkedAt":"{checked}","features":[{}]}}"#,
        vec![feature; 20].join(",")
    )
    .into_bytes()
}
async fn ask(s: &Server, gzip: bool, etag: Option<&str>) -> reqwest::Response {
    let mut r = s.client.get(format!("{}{PATH}", s.url));
    if gzip {
        r = r.header("accept-encoding", "gzip");
    }
    if let Some(etag) = etag {
        r = r.header("if-none-match", etag);
    }
    r.send().await.unwrap()
}

#[tokio::test]
async fn live_alerts_change_without_a_release() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let absent = s.get(PATH).await;
    assert_eq!(absent.status(), 404);
    assert_eq!(absent.headers()["cache-control"], "no-store");

    let first = body("2026-11-27T16:05:12Z");
    publish(dir.path(), &first);
    let r = ask(&s, false, None).await;
    assert_eq!(r.status(), 200);
    assert_eq!(r.headers()["cache-control"], "no-cache");
    assert_eq!(r.headers()["content-type"], "application/json");
    assert_eq!(r.headers()["vary"], "accept-encoding");
    let etag = r.headers()["etag"].to_str().unwrap().to_owned();
    assert_eq!(etag, format!("\"sha256-{}\"", hash(&first)));
    assert_eq!(r.bytes().await.unwrap(), first);
    let not_modified = ask(&s, false, Some(&etag)).await;
    assert_eq!(not_modified.status(), 304);
    assert_eq!(not_modified.headers()["cache-control"], "no-cache");

    let packed = ask(&s, true, None).await;
    assert_eq!(packed.headers()["content-encoding"], "gzip");
    let gzip_etag = packed.headers()["etag"].to_str().unwrap().to_owned();
    assert_ne!(gzip_etag, etag, "each representation has its own validator");
    let mut plain = Vec::new();
    flate2::read::GzDecoder::new(&packed.bytes().await.unwrap()[..])
        .read_to_end(&mut plain)
        .unwrap();
    assert_eq!(plain, first);
    assert_eq!(ask(&s, true, Some(&gzip_etag)).await.status(), 304);
    let head = s
        .client
        .head(format!("{}{PATH}", s.url))
        .send()
        .await
        .unwrap();
    assert_eq!(
        head.headers()["content-length"],
        first.len().to_string().as_str()
    );
    assert!(head.bytes().await.unwrap().is_empty());

    // The next request after a rename sees the new file; the old validator no longer matches.
    let second = body("2026-11-28T16:05:12Z");
    publish(dir.path(), &second);
    let r = ask(&s, false, Some(&etag)).await;
    assert_eq!(r.status(), 200);
    assert_eq!(r.bytes().await.unwrap(), second);

    for other in [
        "/v1/live/other.json",
        "/v1/live/doc-alerts.json/x",
        "/v1/live/",
    ] {
        assert_eq!(s.get(other).await.status(), 404, "{other}");
    }
    fs::remove_file(dir.path().join("live/doc-alerts.json")).unwrap();
    assert_eq!(s.get(PATH).await.status(), 404);
}

#[tokio::test]
async fn invalid_or_oversized_live_files_fail_closed() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let mut oversized = body("2026-11-27T16:05:12Z");
    oversized.resize(LIMIT + 1, b' ');
    for bad in [
        b"not json".to_vec(),
        b"[1]".to_vec(),
        br#"{"schemaVersion":2,"dataset":"doc-guide"}"#.to_vec(),
        br#"{"schemaVersion":1,"dataset":"doc"}"#.to_vec(),
        oversized,
    ] {
        publish(dir.path(), &bad);
        for _ in 0..2 {
            let r = s.get(PATH).await;
            assert_eq!(r.status(), 503);
            assert_eq!(r.headers()["cache-control"], "no-store");
            assert!(r.bytes().await.unwrap().is_empty());
        }
    }
    publish(dir.path(), &body("2026-11-27T16:05:12Z"));
    assert_eq!(s.get(PATH).await.status(), 200);
    fs::remove_file(dir.path().join("live/doc-alerts.json")).unwrap();
    fs::create_dir(dir.path().join("live/doc-alerts.json")).unwrap();
    assert_eq!(s.get(PATH).await.status(), 503);
    fs::remove_dir(dir.path().join("live/doc-alerts.json")).unwrap();
    fs::write(
        dir.path().join("elsewhere.json"),
        body("2026-11-27T16:05:12Z"),
    )
    .unwrap();
    std::os::unix::fs::symlink(
        dir.path().join("elsewhere.json"),
        dir.path().join("live/doc-alerts.json"),
    )
    .unwrap();
    assert_eq!(s.get(PATH).await.status(), 503, "links are not followed");
}

#[tokio::test]
async fn live_alerts_are_served_without_a_current_release() {
    let dir = tempfile::tempdir().unwrap();
    let s = Server::start(dir.path()).await;
    assert_eq!(s.get("/v1/release").await.status(), 503);
    publish(dir.path(), &body("2026-11-27T16:05:12Z"));
    assert_eq!(s.get(PATH).await.status(), 200);
}
