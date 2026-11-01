use axum::{
    body::Body,
    http::{HeaderMap, Method, Response, StatusCode},
};
use std::sync::Arc;
use tokio::io::{AsyncReadExt, AsyncSeekExt};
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
    bytes: Vec<u8>,
    hash: &str,
    mime: &str,
    cache: &str,
    encoding: bool,
) -> Response<Body> {
    let etag = format!("\"sha256-{hash}\"");
    if let Some(r) = precondition(headers, &etag, cache) {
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
pub async fn object(
    method: &Method,
    headers: &HeaderMap,
    file: Arc<std::fs::File>,
    size: u64,
    hash: &str,
) -> Response<Body> {
    let etag = format!("\"sha256-{hash}\"");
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
        .header("content-type", "application/vnd.pmtiles")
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
    // A fresh /proc descriptor has its own cursor; dup/try_clone would share it.
    use std::os::fd::AsRawFd;
    let path = format!("/proc/self/fd/{}", file.as_raw_fd());
    let Ok(mut reader) = tokio::fs::File::open(path).await else {
        return error(503);
    };
    if reader.seek(std::io::SeekFrom::Start(start)).await.is_err() {
        return error(503);
    }
    r.body(Body::from_stream(tokio_util::io::ReaderStream::new(
        reader.take(length),
    )))
    .unwrap()
}
