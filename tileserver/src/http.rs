use crate::snapshot::Gzip;
pub use crate::snapshot::etag;
use crate::stream::{CHUNK, RangeReader};
use axum::{
    body::Body,
    http::{HeaderMap, Method, Response, StatusCode},
};
use bytes::Bytes;
use std::sync::Arc;
const JSON: &str = "application/json";
pub const IMMUTABLE: &str = "public, max-age=31536000, immutable, no-transform";
pub fn error(code: u16) -> Response<Body> {
    Response::builder()
        .status(code)
        .header("cache-control", "no-store")
        .header("content-length", "0")
        .body(Body::empty())
        .unwrap()
}
pub fn header<'a>(h: &'a HeaderMap, name: &str) -> Option<&'a str> {
    h.get(name).and_then(|v| v.to_str().ok())
}
fn matches(value: &str, etag: &str, weak: bool) -> bool {
    value == "*"
        || value.split(',').any(|v| {
            let v = v.trim();
            let v = if weak {
                v.strip_prefix("W/").unwrap_or(v)
            } else {
                v
            };
            v == etag
        })
}
pub fn precondition(headers: &HeaderMap, etag: &str, cache: &str) -> Option<Response<Body>> {
    if header(headers, "if-match").is_some_and(|v| !matches(v, etag, false)) {
        return Some(error(412));
    }
    if header(headers, "if-none-match").is_some_and(|v| matches(v, etag, true)) {
        return Some(
            Response::builder()
                .status(304)
                .header("etag", etag)
                .header("cache-control", cache)
                .body(Body::from_stream(tokio_util::io::ReaderStream::new(
                    tokio::io::empty(),
                )))
                .unwrap(),
        );
    }
    None
}
pub fn data(
    method: &Method,
    headers: &HeaderMap,
    bytes: Bytes,
    etag: &str,
    mime: &str,
    cache: &str,
    encoding: bool,
) -> Response<Body> {
    if let Some(r) = precondition(headers, etag, cache) {
        return r;
    }
    let mut r = Response::builder()
        .status(200)
        .header("etag", etag)
        .header("cache-control", cache)
        .header("content-type", mime)
        .header("x-content-type-options", "nosniff")
        .header("content-length", bytes.len());
    if encoding {
        r = r.header("content-encoding", "gzip");
    }
    r.body(if method == Method::HEAD {
        Body::empty()
    } else {
        Body::from(bytes)
    })
    .unwrap()
}
/// Whether the request lists gzip with a weight above zero. A zero or malformed weight on
/// any mention of it is a refusal; `*` is not taken as a request for gzip.
pub fn accepts_gzip(headers: &HeaderMap) -> bool {
    let mut accepted = false;
    let codings = headers
        .get_all("accept-encoding")
        .iter()
        .filter_map(|v| v.to_str().ok())
        .flat_map(|v| v.split(','));
    for coding in codings {
        let mut parts = coding.split(';');
        let name = parts.next().unwrap_or_default().trim();
        if !name.eq_ignore_ascii_case("gzip") && !name.eq_ignore_ascii_case("x-gzip") {
            continue;
        }
        for parameter in parts {
            let parameter = parameter.trim();
            if parameter
                .get(..2)
                .is_some_and(|k| k.eq_ignore_ascii_case("q="))
                && !parameter[2..]
                    .trim()
                    .parse::<f32>()
                    .is_ok_and(|q| q > 0.0 && q <= 1.0)
            {
                return false;
            }
        }
        accepted = true;
    }
    accepted
}
/// JSON metadata: as stored, or as `gzip` when the caller found the request accepts it. Each
/// representation has its own strong validator, and caches are told the choice varies.
pub fn json(
    method: &Method,
    headers: &HeaderMap,
    bytes: &Bytes,
    etag: &str,
    gzip: Option<&Gzip>,
    cache: &str,
) -> Response<Body> {
    let mut r = match gzip {
        Some(gzip) => {
            let packed = gzip.bytes.clone();
            data(method, headers, packed, &gzip.etag, JSON, cache, true)
        }
        None => data(method, headers, bytes.clone(), etag, JSON, cache, false),
    };
    if r.status() == 200 || r.status() == 304 {
        r.headers_mut()
            .insert("vary", "accept-encoding".parse().unwrap());
    }
    r
}
// u128 saturation preserves the distinction between malformed and beyond EOF.
fn integer(s: &str) -> Option<u128> {
    if s.is_empty() || !s.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some(s.bytes().fold(0u128, |n, b| {
        n.saturating_mul(10).saturating_add(u128::from(b - b'0'))
    }))
}
pub fn range(value: &str, total: u64) -> Option<Result<(u64, u64), ()>> {
    if value.len() > 128 {
        return None;
    }
    let (a, b) = value.strip_prefix("bytes=")?.split_once('-')?;
    let total = u128::from(total);
    if a.is_empty() {
        let n = integer(b)?;
        return Some(if n == 0 || total == 0 {
            Err(())
        } else {
            Ok((total.saturating_sub(n) as u64, total as u64 - 1))
        });
    }
    let start = integer(a)?;
    let end = if b.is_empty() { u128::MAX } else { integer(b)? };
    if end < start {
        return None;
    }
    Some(if start >= total {
        Err(())
    } else {
        Ok((start as u64, end.min(total - 1) as u64))
    })
}
pub fn object(
    method: &Method,
    headers: &HeaderMap,
    file: Arc<std::fs::File>,
    size: u64,
    hash: &str,
    mime: &str,
) -> Response<Body> {
    let etag = etag(hash);
    if let Some(r) = precondition(headers, &etag, IMMUTABLE) {
        return r;
    }
    let mut selected = None;
    if method == Method::GET && header(headers, "if-range").is_none_or(|v| v == etag) {
        selected = header(headers, "range").and_then(|v| range(v, size));
    }
    if selected == Some(Err(())) {
        let mut r = error(416);
        r.headers_mut()
            .insert("content-range", format!("bytes */{size}").parse().unwrap());
        return r;
    }
    let (start, length) = if let Some(Ok((a, b))) = selected {
        (a, b - a + 1)
    } else {
        (0, size)
    };
    let mut r = Response::builder()
        .status(if selected.is_some() {
            StatusCode::PARTIAL_CONTENT
        } else {
            StatusCode::OK
        })
        .header("etag", etag)
        .header("cache-control", IMMUTABLE)
        .header("content-type", mime)
        .header("accept-ranges", "bytes")
        .header("x-content-type-options", "nosniff")
        .header("content-length", length);
    if selected.is_some() {
        r = r.header(
            "content-range",
            format!("bytes {start}-{}/{size}", start + length - 1),
        );
    }
    if method == Method::HEAD {
        return r.body(Body::empty()).unwrap();
    }
    r.body(Body::from_stream(
        tokio_util::io::ReaderStream::with_capacity(
            RangeReader::new(file, start, length),
            CHUNK.min(length.max(1) as usize),
        ),
    ))
    .unwrap()
}
