//! Checks that two servers answer a request list identically: status, headers and body.
//! Run a new build beside the deployed one, over the same store, before swapping it in.
//! Name deliberate header additions with `--allow-added`.
use anyhow::{Result, ensure};
use clap::Parser;
use reqwest::{Client, Method, header::HeaderMap};
use std::{collections::BTreeMap, io::Read, path::PathBuf};

#[derive(Parser)]
struct Args {
    /// Reference origin, for example the deployed server.
    expected: String,
    /// Origin under test.
    actual: String,
    #[arg(long)]
    urls: PathBuf,
    /// Compare only the first N paths of the list.
    #[arg(long)]
    limit: Option<usize>,
    /// Response headers that may differ, comma separated.
    #[arg(long, default_value = "date")]
    ignore: String,
    /// Response headers the server under test may add, comma separated.
    #[arg(long, default_value = "")]
    allow_added: String,
}
struct Answer {
    status: u16,
    headers: BTreeMap<String, Vec<u8>>,
    body: bytes::Bytes,
}
async fn ask(
    client: &Client,
    origin: &str,
    path: &str,
    method: &Method,
    request: &HeaderMap,
    ignore: &[&str],
) -> Result<Answer> {
    let r = client
        .request(method.clone(), format!("{origin}{path}"))
        .headers(request.clone())
        .send()
        .await?;
    let headers = r
        .headers()
        .iter()
        .filter(|(k, _)| !ignore.contains(&k.as_str()))
        .map(|(k, v)| (k.to_string(), v.as_bytes().to_vec()))
        .collect();
    Ok(Answer {
        status: r.status().as_u16(),
        headers,
        body: r.bytes().await?,
    })
}
#[tokio::main]
async fn main() -> Result<()> {
    let args = Args::parse();
    let ignore: Vec<&str> = args.ignore.split(',').collect();
    let added: Vec<&str> = args.allow_added.split(',').collect();
    let list = std::fs::read_to_string(&args.urls)?;
    let paths: Vec<&str> = list
        .lines()
        .filter(|l| l.starts_with('/'))
        .take(args.limit.unwrap_or(usize::MAX))
        .collect();
    ensure!(!paths.is_empty(), "empty request list");
    let client = Client::new();
    let (mut compared, mut different) = (0usize, 0usize);
    for (i, path) in paths.iter().enumerate() {
        let plain = HeaderMap::new();
        let first = ask(&client, &args.expected, path, &Method::GET, &plain, &ignore).await?;
        let mut variants = vec![(Method::GET, plain.clone(), "GET")];
        // Every request is replayed plainly; a spread of them also as HEAD, as a
        // revalidation that should match, as one that should not, and as byte ranges.
        if i % 7 == 0 {
            variants.push((Method::HEAD, plain.clone(), "HEAD"));
            let mut matching = HeaderMap::new();
            if let Some(etag) = first.headers.get("etag") {
                matching.insert("if-none-match", etag.as_slice().try_into()?);
                variants.push((Method::GET, matching, "If-None-Match"));
            }
            let mut stale = HeaderMap::new();
            stale.insert("if-none-match", "\"sha256-0\"".parse()?);
            variants.push((Method::GET, stale, "stale If-None-Match"));
            for range in ["bytes=0-126", "bytes=-1000", "bytes=5000-", "bytes=1-0"] {
                let mut ranged = HeaderMap::new();
                ranged.insert("range", range.parse()?);
                variants.push((Method::GET, ranged, range));
            }
            let mut gzip = HeaderMap::new();
            gzip.insert("accept-encoding", "gzip".parse()?);
            variants.push((Method::GET, gzip, "Accept-Encoding: gzip"));
        }
        for (method, request, name) in variants {
            let mut a = ask(&client, &args.expected, path, &method, &request, &ignore).await?;
            let mut b = ask(&client, &args.actual, path, &method, &request, &ignore).await?;
            b.headers
                .retain(|k, _| a.headers.contains_key(k) || !added.contains(&k.as_str()));
            // A server that newly negotiates gzip for a body is compared on the decoded bytes.
            let packed = |x: &Answer| {
                x.headers
                    .get("content-encoding")
                    .is_some_and(|v| v == b"gzip")
            };
            if packed(&b) && !packed(&a) {
                let mut decoded = Vec::new();
                flate2::read::GzDecoder::new(&b.body[..]).read_to_end(&mut decoded)?;
                b.body = decoded.into();
                for side in [&mut a, &mut b] {
                    for header in ["content-encoding", "content-length", "etag"] {
                        side.headers.remove(header);
                    }
                }
            }
            compared += 1;
            if a.status != b.status || a.headers != b.headers || a.body != b.body {
                different += 1;
                if different <= 20 {
                    let text = |h: &BTreeMap<String, Vec<u8>>| {
                        h.iter()
                            .map(|(k, v)| format!("{k}: {}", String::from_utf8_lossy(v)))
                            .collect::<Vec<_>>()
                            .join(" | ")
                    };
                    eprintln!(
                        "DIFFERENT {name} {path}\n  expected {} {} bytes  {}\n  actual   {} {} bytes  {}",
                        a.status,
                        a.body.len(),
                        text(&a.headers),
                        b.status,
                        b.body.len(),
                        text(&b.headers)
                    );
                }
            }
        }
    }
    println!(
        "{compared} responses compared over {} paths, {different} different",
        paths.len()
    );
    ensure!(different == 0, "responses differ");
    Ok(())
}
