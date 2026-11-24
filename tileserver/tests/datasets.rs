mod common;
use bushline_tiles::{
    assemble::assemble_with, datasets::DatasetConfig, gc::gc, hash, http::IMMUTABLE, store::Store,
};
use common::*;
use serde_json::{Value, json};
use std::{fs, io::Read, path::Path, time::Duration};

const TRACKS: &str = r#"{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:A","geometry":{"type":"LineString","coordinates":[[172.5,-41.0],[172.6,-41.1]]},"properties":{"assetId":"A","name":"A track"}}]}"#;
const HUTS: &str = r#"{"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H","geometry":{"type":"Point","coordinates":[172.5,-41.0]},"properties":{"assetId":"H"}},{"type":"Feature","id":"doc:I","geometry":{"type":"Point","coordinates":[172.6,-41.0]},"properties":{"assetId":"I"}}]}"#;

fn config(dir: &Path, tracks: &str) -> Value {
    fs::write(dir.join("tracks.geojson"), tracks).unwrap();
    fs::write(dir.join("huts.geojson"), HUTS).unwrap();
    json!({"id":"doc","name":"DOC test","snapshotDate":"2026-11-03","attribution":"© Crown copyright, DOC, CC BY 4.0",
        "sources":[{"id":"doc-tracks","title":"DOC Tracks","licensors":["DOC"],"producers":[],"licence":"CC-BY-4.0",
            "licenceUrl":"https://creativecommons.org/licenses/by/4.0/","acquiredAt":"2026-11-03T06:11:03Z"}],
        "files":[{"id":"tracks","path":dir.join("tracks.geojson")},{"id":"huts","path":dir.join("huts.geojson")}]})
}

fn publish(
    store: &Path,
    release: &str,
    datasets: &[Value],
    retained: &[String],
) -> anyhow::Result<()> {
    let src = store.join("input.pmtiles");
    source(&src, true);
    let datasets: Vec<DatasetConfig> = datasets
        .iter()
        .map(|d| serde_json::from_value(d.clone()).unwrap())
        .collect();
    assemble_with(
        store,
        release,
        "2026-11-03T00:00:00Z",
        &[common::config(&src, true)],
        &datasets,
        retained,
    )
}

fn json_file(path: &Path) -> Value {
    serde_json::from_slice(&fs::read(path).unwrap()).unwrap()
}

async fn gzip(s: &Server, path: &str) -> reqwest::Response {
    let request = s.client.get(format!("{}{path}", s.url));
    request
        .header("accept-encoding", "gzip")
        .send()
        .await
        .unwrap()
}
fn gunzip(bytes: &[u8]) -> Vec<u8> {
    let mut out = Vec::new();
    flate2::read::GzDecoder::new(bytes)
        .read_to_end(&mut out)
        .unwrap();
    out
}

#[tokio::test]
async fn descriptors_and_objects_follow_the_archive_contract() {
    let dir = tempfile::tempdir().unwrap();
    let inputs = tempfile::tempdir().unwrap();
    publish(dir.path(), "r1", &[config(inputs.path(), TRACKS)], &[]).unwrap();
    let s = Server::start(dir.path()).await;
    let pointer: Value = s.get("/v1/release").await.json().await.unwrap();
    let record = &pointer["datasets"][0];
    assert_eq!(record["url"], "/v1/r/r1/datasets/doc.json");
    let r = s.get("/v1/r/r1/datasets/doc.json").await;
    assert_eq!(r.status(), 200);
    assert_eq!(r.headers()["cache-control"], IMMUTABLE);
    assert_eq!(r.headers()["content-type"], "application/json");
    let etag = r.headers()["etag"].to_str().unwrap().to_owned();
    let bytes = r.bytes().await.unwrap();
    assert_eq!(
        (hash(&bytes), bytes.len() as u64),
        (
            record["sha256"].as_str().unwrap().to_owned(),
            record["bytes"].as_u64().unwrap()
        )
    );
    let not_modified = s
        .client
        .get(format!("{}/v1/r/r1/datasets/doc.json", s.url))
        .header("If-None-Match", &etag)
        .send()
        .await
        .unwrap();
    assert_eq!(not_modified.status(), 304);
    // The descriptor is JSON and negotiates gzip; the gzip object it lists never does.
    let packed = gzip(&s, "/v1/r/r1/datasets/doc.json").await;
    assert_eq!(packed.headers()["content-encoding"], "gzip");
    assert_eq!(packed.headers()["vary"], "accept-encoding");
    assert_eq!(gunzip(&packed.bytes().await.unwrap()), bytes);
    let d: Value = serde_json::from_slice(&bytes).unwrap();
    let object = gzip(&s, d["files"][0]["url"].as_str().unwrap()).await;
    assert_eq!(object.status(), 200);
    assert!(object.headers().get("content-encoding").is_none());
    assert!(object.headers().get("vary").is_none());
    assert!(
        d.get("release").is_none(),
        "descriptors must not name their release"
    );
    assert_eq!(
        d["files"]
            .as_array()
            .unwrap()
            .iter()
            .map(|f| f["features"].as_u64().unwrap())
            .collect::<Vec<_>>(),
        [1, 2]
    );
    let file = &d["files"][0];
    let url = file["url"].as_str().unwrap();
    let r = s.get(url).await;
    assert_eq!(r.status(), 200);
    assert_eq!(r.headers()["content-type"], "application/gzip");
    assert_eq!(r.headers()["accept-ranges"], "bytes");
    assert_eq!(r.headers()["cache-control"], IMMUTABLE);
    assert!(!r.headers().contains_key("content-encoding"));
    let tag = r.headers()["etag"].to_str().unwrap().to_owned();
    assert_eq!(
        tag,
        format!("\"sha256-{}\"", file["sha256"].as_str().unwrap())
    );
    let object = r.bytes().await.unwrap();
    assert_eq!(object.len() as u64, file["bytes"].as_u64().unwrap());
    let content = gunzip(&object);
    assert_eq!(content, TRACKS.as_bytes());
    assert_eq!(hash(&content), file["content"]["sha256"].as_str().unwrap());
    let partial = s
        .client
        .get(format!("{}{url}", s.url))
        .header("Range", "bytes=10-")
        .header("If-Range", &tag)
        .send()
        .await
        .unwrap();
    assert_eq!(partial.status(), 206);
    assert_eq!(partial.bytes().await.unwrap(), object[10..]);
    let stale = s
        .client
        .get(format!("{}{url}", s.url))
        .header("Range", "bytes=10-")
        .header("If-Range", "\"sha256-other\"")
        .send()
        .await
        .unwrap();
    assert_eq!(stale.status(), 200);
    let beyond = s
        .client
        .get(format!("{}{url}", s.url))
        .header("Range", format!("bytes={}-", object.len()))
        .send()
        .await
        .unwrap();
    assert_eq!(beyond.status(), 416);
    assert_eq!(
        s.client
            .head(format!("{}{url}", s.url))
            .send()
            .await
            .unwrap()
            .headers()["content-length"],
        object.len().to_string()
    );
    assert_eq!(
        s.get(&format!("/v1/o/{}.geojson.gz", "0".repeat(64)))
            .await
            .status(),
        404
    );
    assert_eq!(
        s.get(&format!(
            "/v1/o/{}.pmtiles",
            file["sha256"].as_str().unwrap()
        ))
        .await
        .status(),
        404,
        "a dataset object is not an archive"
    );
    assert_eq!(s.get("/v1/r/r1/datasets/other.json").await.status(), 404);
    assert_eq!(s.get("/v1/r/nope/datasets/doc.json").await.status(), 404);
}

#[test]
fn unchanged_data_keeps_its_descriptor_and_releases_without_datasets_omit_the_key() {
    let dir = tempfile::tempdir().unwrap();
    let inputs = tempfile::tempdir().unwrap();
    let doc = config(inputs.path(), TRACKS);
    publish(dir.path(), "r1", &[], &[]).unwrap();
    assert!(
        json_file(&dir.path().join("current.json"))
            .get("datasets")
            .is_none()
    );
    publish(dir.path(), "r2", std::slice::from_ref(&doc), &["r1".into()]).unwrap();
    publish(dir.path(), "r3", &[doc], &["r2".into()]).unwrap();
    let r2 = json_file(&dir.path().join("releases/r2/release.json"));
    let r3 = json_file(&dir.path().join("current.json"));
    assert_eq!(r2["datasets"][0]["sha256"], r3["datasets"][0]["sha256"]);
    let snap = Store::new(dir.path().to_owned()).snapshot().unwrap();
    assert!(snap.datasets.contains_key(&("r2".into(), "doc".into())));
    assert_eq!(snap.dataset_objects.len(), 2);
}

#[test]
fn invalid_dataset_inputs_are_rejected() {
    let dup = TRACKS.replace("]}", "")
        + r#",{"type":"Feature","id":"doc:A","geometry":null,"properties":{}}]}"#;
    let contents = [
        ("duplicate feature id", dup.as_str()),
        ("not a FeatureCollection", r#"{"type":"Feature"}"#),
        ("not JSON", "{"),
        (
            "feature without id",
            r#"{"type":"FeatureCollection","features":[{"type":"Feature","properties":{}}]}"#,
        ),
    ];
    let fields = [
        ("bad date", json!({"snapshotDate":"2026-13-01"})),
        ("no sources", json!({"sources":[]})),
        (
            "http licence",
            json!({"sources":[{"id":"x","title":"x","licensors":[],"producers":[],"licence":"CC-BY-4.0","licenceUrl":"http://x"}]}),
        ),
        ("bad id", json!({"id":"DOC"})),
        ("blank attribution", json!({"attribution":"  "})),
        ("no files", json!({"files":[]})),
    ];
    let held = std::cell::RefCell::new(Vec::new());
    let fresh = || {
        let d = tempfile::tempdir().unwrap();
        let p = d.path().to_owned();
        held.borrow_mut().push(d);
        p
    };
    let mut cases = Vec::new();
    for (name, text) in contents {
        cases.push((name, config(&fresh(), text)));
    }
    for (name, patch) in fields {
        let mut c = config(&fresh(), TRACKS);
        for (k, v) in patch.as_object().unwrap() {
            c[k] = v.clone();
        }
        cases.push((name, c));
    }
    let mut twice = config(&fresh(), TRACKS);
    twice["files"][1]["id"] = "tracks".into();
    cases.push(("duplicate file id", twice));
    for (name, c) in cases {
        let store = tempfile::tempdir().unwrap();
        assert!(publish(store.path(), "r1", &[c], &[]).is_err(), "{name}");
        assert!(
            !store.path().join("current.json").exists(),
            "{name}: nothing published"
        );
    }
    let doc = config(&fresh(), TRACKS);
    assert!(
        publish(
            tempfile::tempdir().unwrap().path(),
            "r1",
            &[doc.clone(), doc],
            &[]
        )
        .is_err()
    );
    let unknown = json!({"id":"doc","name":"x","snapshotDate":"2026-11-03","attribution":"x","sources":[],"files":[],"extra":1});
    assert!(serde_json::from_value::<DatasetConfig>(unknown).is_err());
}

#[tokio::test]
async fn tampered_or_missing_dataset_data_fails_closed() {
    let dir = tempfile::tempdir().unwrap();
    let inputs = tempfile::tempdir().unwrap();
    publish(dir.path(), "r1", &[config(inputs.path(), TRACKS)], &[]).unwrap();
    let s = Server::strict(dir.path()).await;
    let d = json_file(&dir.path().join("releases/r1/datasets/doc.json"));
    let object = dir.path().join("dataset-objects").join(format!(
        "{}.geojson.gz",
        d["files"][1]["sha256"].as_str().unwrap()
    ));
    fs::rename(&object, object.with_extension("moved")).unwrap();
    assert_eq!(
        s.get(d["files"][1]["url"].as_str().unwrap()).await.status(),
        404
    );
    let path = dir.path().join("releases/r1/datasets/doc.json");
    let mut bytes = fs::read(&path).unwrap();
    bytes[0] = b' ';
    fs::write(&path, bytes).unwrap();
    assert_eq!(s.get("/v1/release").await.status(), 503);
    assert_eq!(s.get("/healthz").await.status(), 503);
}

#[test]
fn gc_keeps_referenced_dataset_objects() {
    let dir = tempfile::tempdir().unwrap();
    let inputs = tempfile::tempdir().unwrap();
    publish(dir.path(), "r1", &[config(inputs.path(), TRACKS)], &[]).unwrap();
    let stray = dir
        .path()
        .join("dataset-objects")
        .join(format!("{}.geojson.gz", "0".repeat(64)));
    fs::write(&stray, b"stray").unwrap();
    let old = std::time::SystemTime::now() - Duration::from_secs(3600);
    fs::File::options()
        .write(true)
        .open(dir.path().join("current.json"))
        .unwrap()
        .set_modified(old)
        .unwrap();
    assert_eq!(gc(dir.path(), true).unwrap(), (1, 5));
    assert!(!stray.exists());
    assert_eq!(
        fs::read_dir(dir.path().join("dataset-objects"))
            .unwrap()
            .count(),
        2
    );
    Store::new(dir.path().to_owned()).snapshot().unwrap();
}
