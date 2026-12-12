mod common;
use bushline_tiles::{archive::Archive, hash, http::IMMUTABLE, store::Store};
use common::*;
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;

fn long(bytes: &[u8]) -> u64 {
    u64::from_le_bytes(bytes[..8].try_into().unwrap())
}

#[tokio::test]
async fn every_index_record_is_addressed_verifiable_and_immutable() {
    let dir = tempfile::tempdir().unwrap();
    build(dir.path(), "r1", &[]);
    let s = Server::start(dir.path()).await;
    let store = Store::new(dir.path().into());
    let snapshot = store.snapshot().unwrap();
    let mut matches = 0;
    for digest in snapshot.objects.keys() {
        let path = store.object_path(digest);
        let archive = Archive::open(&path).unwrap();
        let data = std::fs::read(&path).unwrap();
        let ids: BTreeSet<u64> = archive
            .entries()
            .unwrap()
            .into_iter()
            .flat_map(|e| e.id..e.id + e.run)
            .map(|id| id / 64)
            .chain([0])
            .collect();
        for page in ids {
            let endpoint = format!("/v1/i/{digest}/{page}");
            let r = s.get(&endpoint).await;
            assert_eq!(r.status(), 200);
            assert_eq!(r.headers()["cache-control"], IMMUTABLE);
            assert!(!r.headers().contains_key("content-encoding"));
            assert_eq!(
                r.headers()["content-type"],
                "application/vnd.bushline.tile-info"
            );
            let etag = r.headers()["etag"].clone();
            let bytes = r.bytes().await.unwrap();
            assert_eq!(etag, format!("\"sha256-{}\"", hash(&bytes)));
            assert_eq!(&bytes[..4], b"BTI1");
            assert_eq!(&bytes[4..68], digest.as_bytes());
            assert_eq!(long(&bytes[68..]), page);
            let mask = long(&bytes[76..]);
            let mut pos = 84;
            for i in 0..64 {
                let expected = archive.tile(page * 64 + i).unwrap();
                assert_eq!(expected.is_some(), (mask >> i) & 1 == 1);
                let Some(expected) = expected else {
                    continue;
                };
                let start = long(&bytes[pos..]) as usize;
                let n = u32::from_le_bytes(bytes[pos + 8..pos + 12].try_into().unwrap()) as usize;
                assert_eq!(&data[start..start + n], expected);
                assert_eq!(
                    &bytes[pos + 12..pos + 44],
                    Sha256::digest(&expected).as_slice()
                );
                pos += 44;
                matches += 1;
            }
            assert_eq!(bytes.len(), pos);
            let url = format!("{}{}", s.url, endpoint);
            let head = s.client.head(&url).send().await.unwrap();
            assert_eq!(head.headers()["etag"], etag);
            assert_eq!(head.headers()["content-length"], bytes.len().to_string());
            assert!(head.bytes().await.unwrap().is_empty());
            assert_eq!(
                s.client
                    .get(&url)
                    .header("if-none-match", etag)
                    .send()
                    .await
                    .unwrap()
                    .status(),
                304
            );
            assert_eq!(
                s.client
                    .get(&url)
                    .header("if-match", "invalid")
                    .send()
                    .await
                    .unwrap()
                    .status(),
                412
            );
        }
        for invalid in [
            "+0",
            "01",
            "-1",
            "a",
            "281474976710656",
            "0?x=1",
            "0/",
            "%30",
            "",
        ] {
            assert_eq!(
                s.get(&format!("/v1/i/{digest}/{invalid}")).await.status(),
                404
            );
        }
    }
    assert_eq!(matches, 4);
    let missing = s.get(&format!("/v1/i/{}/0", "f".repeat(64))).await;
    assert_eq!(missing.status(), 404);
    assert_eq!(missing.headers()["cache-control"], "no-store");
}
