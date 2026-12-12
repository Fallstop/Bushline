use crate::{
    WouldBlock,
    coords::tile_id,
    hash,
    http::{self, IMMUTABLE},
    snapshot::Packed,
    store::{Metadata, Snapshot, Store},
    valid_hash, valid_id,
};
use axum::{
    Router,
    body::Body,
    extract::State,
    http::{Method, Request, Response},
    serve::{ListenerExt, TapIo},
};
use bytes::Bytes;
use std::{collections::BTreeMap, sync::Arc};
use tokio::net::{TcpListener, TcpStream};

pub fn router(store: Arc<Store>) -> Router {
    Router::new().fallback(handle).with_state(store)
}
/// Accepts connections with Nagle's algorithm off. With it on, HTTP/2 frames of a small
/// response wait for the client's delayed ACK: one request in a hundred took 40 ms.
pub fn listener(listener: TcpListener) -> TapIo<TcpListener, fn(&mut TcpStream)> {
    fn no_delay(stream: &mut TcpStream) {
        let _ = stream.set_nodelay(true);
    }
    listener.tap_io(no_delay as fn(&mut TcpStream))
}
/// A kind of whole file served at `/v1/o/<sha256><suffix>` from its own store directory,
/// if the snapshot lists it. Another kind is another row.
struct Kind {
    suffix: &'static str,
    dir: &'static str,
    mime: &'static str,
    listed: fn(&Snapshot) -> &BTreeMap<String, u64>,
}
const KINDS: &[Kind] = &[
    Kind {
        suffix: ".pmtiles",
        dir: "objects",
        mime: "application/vnd.pmtiles",
        listed: |s| &s.objects,
    },
    Kind {
        suffix: ".geojson.gz",
        dir: crate::datasets::OBJECTS,
        mime: "application/gzip",
        listed: |s| &s.dataset_objects,
    },
    Kind {
        suffix: crate::media::SUFFIX,
        dir: crate::media::OBJECTS,
        mime: "image/avif",
        listed: |s| &s.media_objects,
    },
];
fn kind(name: &str) -> Option<(&'static Kind, &str)> {
    KINDS.iter().find_map(|k| {
        let hash = name.strip_suffix(k.suffix).filter(|h| valid_hash(h))?;
        Some((k, hash))
    })
}
type Asked<'a> = (&'a Method, &'a axum::http::HeaderMap, bool);
fn json(
    bytes: &Bytes,
    etag: &str,
    gzip: &Packed,
    cache: &str,
    (method, headers, block): Asked,
) -> anyhow::Result<Resolved> {
    let gzip = if http::accepts_gzip(headers) {
        gzip.of(bytes, block)?
    } else {
        None
    };
    let r = http::json(method, headers, bytes, etag, gzip, cache);
    Ok(Resolved::Response(r))
}
fn metadata(m: &Metadata, asked: Asked) -> anyhow::Result<Resolved> {
    json(&m.bytes, &m.etag, &m.gzip, IMMUTABLE, asked)
}
async fn handle(State(store): State<Arc<Store>>, request: Request<Body>) -> Response<Body> {
    let started = std::time::Instant::now();
    let method = request.method().clone();
    let path = request.uri().path().to_string();
    let headers = request.headers().clone();
    let response = if method != Method::GET && method != Method::HEAD {
        let mut r = http::error(405);
        r.headers_mut()
            .insert("allow", "GET, HEAD".parse().unwrap());
        r
    } else if request.uri().query().is_some() || path.contains('%') {
        http::error(404)
    } else {
        // Answered here when memory and the page cache hold everything; the blocking pool,
        // a thread hop each way, is for requests that have to wait for disk.
        let resolved = match resolve(&store, &path, &method, &headers, false) {
            Some(r) => Ok(r),
            None => {
                let s = store.clone();
                let p = path.clone();
                let m = method.clone();
                let h = headers.clone();
                tokio::task::spawn_blocking(move || resolve(&s, &p, &m, &h, true).unwrap()).await
            }
        };
        match resolved {
            Ok(Resolved::Response(r)) => r,
            Ok(Resolved::Object(file, size, hash, mime)) => {
                http::object(&method, &headers, file, size, &hash, mime)
            }
            Err(_) => http::error(503),
        }
    };
    tracing::info!(method=%method,path=%path,status=response.status().as_u16(),elapsed_us=started.elapsed().as_micros() as u64,"request");
    response
}
enum Resolved {
    Response(Response<Body>),
    Object(Arc<std::fs::File>, u64, String, &'static str),
}
/// `None` only when `block` is false and the answer needs disk.
fn resolve(
    store: &Store,
    path: &str,
    method: &Method,
    headers: &axum::http::HeaderMap,
    block: bool,
) -> Option<Resolved> {
    match inner(store, path, method, headers, block) {
        Ok(r) => Some(r),
        Err(e) if !block && e.is::<WouldBlock>() => None,
        Err(e) => {
            tracing::warn!(error=%e,"store failure");
            Some(Resolved::Response(http::error(503)))
        }
    }
}
fn inner(
    store: &Store,
    path: &str,
    method: &Method,
    headers: &axum::http::HeaderMap,
    block: bool,
) -> anyhow::Result<Resolved> {
    let err = |n| Ok(Resolved::Response(http::error(n)));
    let parts: Vec<_> = path.split('/').collect();
    let recognized = path == "/healthz"
        || path == "/v1/release"
        || matches!(parts.as_slice(), ["", "v1", "live", _])
        || matches!(parts.as_slice(),["","v1","o",name] if kind(name).is_some())
        || matches!(parts.as_slice(),["","v1","i",digest,page] if valid_hash(digest) && crate::tile_info::number(page).is_some())
        || matches!(parts.as_slice(),["","v1","r",r,"datasets",name] if valid_id(r) && name.strip_suffix(".json").is_some_and(valid_id))
        || matches!(parts.as_slice(),["","v1","r",r,"layers",name] if valid_id(r) && name.strip_suffix(".json").is_some_and(valid_id))
        || matches!(parts.as_slice(),["","v1","r",r,"layers",l,"cells.json"] if valid_id(r) && valid_id(l))
        || matches!(parts.as_slice(),["","v1","r",r,"t",l,_,_,_] if valid_id(r) && valid_id(l));
    if !recognized {
        return err(404);
    }
    let coords = if let ["", "v1", "r", _, "t", _, z, x, y] = parts.as_slice() {
        let parse = |v: &str| {
            if !v.is_empty() && v.bytes().all(|b| b.is_ascii_digit()) {
                v.parse::<u32>().ok()
            } else {
                None
            }
        };
        let (Some(z), Some(x), Some(y)) = (parse(z), parse(x), parse(y)) else {
            return err(404);
        };
        if z > 31 || u64::from(x) >= 1u64 << z || u64::from(y) >= 1u64 << z {
            return err(404);
        }
        Some((z as u8, x, y))
    } else {
        None
    };
    if let ["", "v1", "live", name] = parts.as_slice() {
        // Not part of any release, so served while the store has no current release too.
        return match store.live.get(&store.dir, name, block)? {
            Some(b) => json(
                &b.bytes,
                &b.etag,
                &b.gzip,
                "no-cache",
                (method, headers, block),
            ),
            None => err(404),
        };
    }
    let snap = store.current(block)?;
    if path == "/healthz" {
        return Ok(Resolved::Response(http::data(
            method,
            headers,
            Bytes::from_static(b"{}"),
            &http::etag(&hash(b"{}")),
            "application/json",
            "no-store",
            false,
        )));
    }
    if path == "/v1/release" {
        let asked = (method, headers, block);
        return json(&snap.pointer, &snap.etag, &snap.gzip, "no-cache", asked);
    }
    if let ["", "v1", "i", digest, page] = parts.as_slice() {
        let Some(&size) = snap.objects.get(*digest) else {
            return err(404);
        };
        let archive = store.archive(digest, size, block)?;
        let response = store.tile_info.response(
            &archive,
            digest,
            crate::tile_info::number(page).unwrap(),
            method,
            headers,
            block,
        )?;
        return Ok(Resolved::Response(response));
    }
    if parts[2] == "o" {
        let (kind, h) = kind(parts[3]).unwrap();
        let Some(&size) = (kind.listed)(&snap).get(h) else {
            return err(404);
        };
        return Ok(match store.file(kind.dir, parts[3], size, block)? {
            Some(file) => Resolved::Object(file, size, h.to_owned(), kind.mime),
            None => Resolved::Response(http::error(404)),
        });
    }
    let release = parts[3];
    if parts[4] == "datasets" {
        let id = parts[5].strip_suffix(".json").unwrap();
        return match snap.datasets.get(&(release.to_owned(), id.to_owned())) {
            Some(m) => metadata(m, (method, headers, block)),
            None => err(404),
        };
    }
    let layer = if coords.is_some() {
        parts[5]
    } else if parts.len() == 6 {
        parts[5].strip_suffix(".json").unwrap()
    } else {
        parts[5]
    };
    let Some(l) = snap.layers.get(&(release.to_owned(), layer.to_owned())) else {
        return err(404);
    };
    if let Some((z, x, y)) = coords {
        let v = &l.value;
        let b = &v["bushline"];
        if u64::from(z) < v["minzoom"].as_u64().unwrap()
            || u64::from(z) > v["maxzoom"].as_u64().unwrap()
        {
            return err(404);
        }
        let cz = b["cellZoom"].as_u64().unwrap() as u8;
        let object = if z < cz {
            b.get("overview")
        } else {
            l.cells.get(&(x >> (z - cz), y >> (z - cz)))
        };
        let mut response = if let Some(o) = object {
            if u64::from(z) > o["maxzoom"].as_u64().unwrap() {
                None
            } else {
                let h = o["sha256"].as_str().unwrap();
                store
                    .archive(h, o["bytes"].as_u64().unwrap(), block)?
                    .tile_if(tile_id(z, x, y), block)?
            }
        } else {
            None
        };
        let mime = match b["format"].as_str().unwrap() {
            "avif" => "image/avif",
            "png" => "image/png",
            "webp" => "image/webp",
            _ => "application/vnd.mapbox-vector-tile",
        };
        let empty = response.is_none();
        let bytes = response.take().unwrap_or_default();
        let etag = http::etag(&hash(&bytes));
        let mut r = http::data(
            method,
            headers,
            Bytes::from(bytes),
            &etag,
            mime,
            IMMUTABLE,
            !empty && b["tileCompression"] == "gzip",
        );
        if empty && r.status() == 200 {
            *r.status_mut() = axum::http::StatusCode::NO_CONTENT;
            r.headers_mut().remove("content-length");
            *r.body_mut() =
                Body::from_stream(tokio_util::io::ReaderStream::new(tokio::io::empty()));
        }
        return Ok(Resolved::Response(r));
    }
    metadata(
        if parts.len() == 6 { &l.meta } else { &l.index },
        (method, headers, block),
    )
}
