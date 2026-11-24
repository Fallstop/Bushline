mod common;
use bushline_tiles::{
    assemble::assemble_with, datasets::DatasetConfig, gc::gc, hash, http::IMMUTABLE, store::Store,
};
use common::*;
use serde_json::{Value, json};
use std::{fs, path::Path, time::Duration};

/// Enough of an AVIF for the server, which checks the file type box and never decodes.
fn avif(tag: &str) -> Vec<u8> {
    [b"\0\0\0\x1cftypavif\0\0\0\0avifmif1miaf", tag.as_bytes()].concat()
}

fn put(dir: &Path, bytes: &[u8]) -> String {
    let h = hash(bytes);
    fs::create_dir_all(dir).unwrap();
    fs::write(dir.join(format!("{h}.avif")), bytes).unwrap();
    h
}

/// A one-hut dataset whose feature links `linked`, with `dir/media` as its media directory.
fn config(dir: &Path, linked: &[&str]) -> Value {
    let photos: Vec<Value> = linked
        .iter()
        .map(|h| json!({"url": format!("/v1/o/{h}.avif")}))
        .collect();
    let huts = json!({"type":"FeatureCollection","features":[{"type":"Feature","id":"doc:H",
        "geometry":{"type":"Point","coordinates":[172.5,-41.0]},"properties":{"photos":photos}}]});
    fs::write(dir.join("huts.geojson"), huts.to_string()).unwrap();
    json!({"id":"doc-guide","name":"Guide test","snapshotDate":"2026-11-24","attribution":"© Crown copyright, DOC, CC BY 4.0",
        "sources":[{"id":"doc-web","title":"DOC website","licensors":["DOC"],"producers":[],"licence":"CC-BY-4.0",
            "licenceUrl":"https://creativecommons.org/licenses/by/4.0/"}],
        "files":[{"id":"huts","path":dir.join("huts.geojson")}],"media":{"dir":dir.join("media")}})
}

fn publish(store: &Path, release: &str, dataset: &Value) -> anyhow::Result<()> {
    let src = store.join("input.pmtiles");
    source(&src, true);
    assemble_with(
        store,
        release,
        "2026-11-24T00:00:00Z",
        &[common::config(&src, true)],
        &[serde_json::from_value::<DatasetConfig>(dataset.clone()).unwrap()],
        &[],
    )
}

fn json_file(path: &Path) -> Value {
    serde_json::from_slice(&fs::read(path).unwrap()).unwrap()
}

#[tokio::test]
async fn media_objects_follow_the_archive_contract() {
    let (dir, inputs) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let (a, b) = (avif("a"), avif("bb"));
    let (ha, hb) = (
        put(&inputs.path().join("media"), &a),
        put(&inputs.path().join("media"), &b),
    );
    publish(dir.path(), "r1", &config(inputs.path(), &[&ha, &hb])).unwrap();
    let d = json_file(&dir.path().join("releases/r1/datasets/doc-guide.json"));
    assert_eq!(d["media"]["format"], "avif");
    assert_eq!(d["media"]["objects"], 2);
    assert_eq!(d["media"]["bytes"], (a.len() + b.len()) as u64);
    let index = fs::read(dir.path().join("releases/r1/datasets/doc-guide.media.json")).unwrap();
    assert_eq!(d["media"]["index"]["sha256"], hash(&index));

    let s = Server::start(dir.path()).await;
    let url = format!("/v1/o/{ha}.avif");
    let r = s.get(&url).await;
    assert_eq!(r.status(), 200);
    assert_eq!(r.headers()["content-type"], "image/avif");
    assert_eq!(r.headers()["accept-ranges"], "bytes");
    assert_eq!(r.headers()["cache-control"], IMMUTABLE);
    assert_eq!(
        r.headers()["etag"].to_str().unwrap(),
        format!("\"sha256-{ha}\"")
    );
    assert_eq!(r.bytes().await.unwrap(), a);
    let partial = s
        .client
        .get(format!("{}{url}", s.url))
        .header("Range", "bytes=4-")
        .send()
        .await
        .unwrap();
    assert_eq!(partial.status(), 206);
    assert_eq!(partial.bytes().await.unwrap(), a[4..]);
    let missing = format!("/v1/o/{}.avif", "0".repeat(64));
    assert_eq!(s.get(&missing).await.status(), 404);
    assert_eq!(
        s.get(&format!("/v1/o/{ha}.pmtiles")).await.status(),
        404,
        "a media object is not an archive"
    );
}

#[test]
fn media_must_match_what_the_dataset_links() {
    let fresh = || {
        let (store, inputs) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
        let h = put(&inputs.path().join("media"), &avif("a"));
        (store, inputs, h)
    };
    let rejected = |name: &str, store: &Path, c: &Value| {
        assert!(publish(store, "r1", c).is_err(), "{name}");
        assert!(
            !store.join("current.json").exists(),
            "{name}: nothing published"
        );
    };

    let (store, inputs, h) = fresh();
    let dangling = hash(b"absent");
    rejected(
        "dangling link",
        store.path(),
        &config(inputs.path(), &[&h, &dangling]),
    );

    let (store, inputs, h) = fresh();
    put(&inputs.path().join("media"), &avif("unlinked"));
    rejected(
        "unlinked object",
        store.path(),
        &config(inputs.path(), &[&h]),
    );

    let (store, inputs, h) = fresh();
    let stray = "1".repeat(64);
    fs::write(
        inputs.path().join("media").join(format!("{stray}.avif")),
        avif("x"),
    )
    .unwrap();
    rejected(
        "name is not the hash",
        store.path(),
        &config(inputs.path(), &[&h, &stray]),
    );

    let (store, inputs, h) = fresh();
    let jpeg = put(
        &inputs.path().join("media"),
        b"\xff\xd8\xff\xe0 not an avif at all",
    );
    rejected(
        "not AVIF",
        store.path(),
        &config(inputs.path(), &[&h, &jpeg]),
    );

    let (store, inputs, h) = fresh();
    fs::write(inputs.path().join("media/notes.txt"), b"x").unwrap();
    rejected(
        "unexpected file",
        store.path(),
        &config(inputs.path(), &[&h]),
    );

    let (store, inputs, h) = fresh();
    let mut c = config(inputs.path(), &[&h]);
    c.as_object_mut().unwrap().remove("media");
    rejected("links without a media directory", store.path(), &c);

    let (store, inputs, h) = fresh();
    let mut c = config(inputs.path(), &[&h]);
    c["id"] = json!("doc-guide.media");
    rejected("an ID that names another's media index", store.path(), &c);
}

#[tokio::test]
async fn a_tampered_media_index_fails_closed() {
    let (dir, inputs) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let h = put(&inputs.path().join("media"), &avif("a"));
    publish(dir.path(), "r1", &config(inputs.path(), &[&h])).unwrap();
    let s = Server::strict(dir.path()).await;
    assert_eq!(s.get(&format!("/v1/o/{h}.avif")).await.status(), 200);
    fs::write(
        dir.path().join("releases/r1/datasets/doc-guide.media.json"),
        b"[]",
    )
    .unwrap();
    assert_eq!(s.get("/v1/release").await.status(), 503);
}

#[test]
fn gc_keeps_linked_media_and_removes_strays() {
    let (dir, inputs) = (tempfile::tempdir().unwrap(), tempfile::tempdir().unwrap());
    let h = put(&inputs.path().join("media"), &avif("a"));
    publish(dir.path(), "r1", &config(inputs.path(), &[&h])).unwrap();
    let stray = dir
        .path()
        .join("media-objects")
        .join(format!("{}.avif", "0".repeat(64)));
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
    let snap = Store::new(dir.path().to_owned()).snapshot().unwrap();
    assert_eq!(snap.media_objects.len(), 1);
    assert!(
        dir.path()
            .join("media-objects")
            .join(format!("{h}.avif"))
            .exists()
    );
}
