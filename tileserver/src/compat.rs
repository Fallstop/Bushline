//! Rules the Android parser (`shared/.../tileapi/Metadata.kt`) enforces on published metadata.
//! Assembly checks them so a release can never publish metadata every client rejects.
use anyhow::{Result, ensure};
use serde_json::Value;
use std::collections::HashSet;

const MAX_ZOOM: u64 = 26;

pub fn check_layer(layer: &Value) -> Result<()> {
    let b = &layer["bushline"];
    let zoom = |v: &Value| v.as_u64().is_some_and(|z| z <= MAX_ZOOM);
    ensure!(
        zoom(&layer["minzoom"]) && zoom(&layer["maxzoom"]) && zoom(&b["cellZoom"]),
        "zooms must be within 0-{MAX_ZOOM}"
    );
    if let Some(o) = b.get("overview") {
        ensure!(
            zoom(&o["minzoom"]) && zoom(&o["maxzoom"]),
            "overview zooms out of range"
        );
    }
    ensure!(layer["name"].is_string(), "name must be a string");
    ensure!(
        b["tileSize"]
            .as_u64()
            .is_some_and(|n| (1..=i32::MAX as u64).contains(&n)),
        "tileSize must be within 1..=2147483647"
    );
    ensure!(depth(layer) <= 64, "layer JSON nests deeper than 64 levels");
    ensure!(
        layer["attribution"].is_string(),
        "attribution must be a string"
    );
    if b["kind"] == "vector" {
        ensure!(
            layer["vector_layers"]
                .as_array()
                .is_some_and(|a| !a.is_empty()),
            "vector layers need vector_layers"
        );
        ensure!(
            text(&b["schema"]["name"]) && text(&b["schema"]["version"]),
            "vector layers need schema name and version"
        );
    }
    let bounds: Vec<f64> = layer["bounds"]
        .as_array()
        .into_iter()
        .flatten()
        .filter_map(Value::as_f64)
        .collect();
    ensure!(
        matches!(bounds[..], [w, s, e, n] if w >= -180.0 && e <= 180.0 && w < e && s >= -90.0 && n <= 90.0 && s < n),
        "bounds must be [west, south, east, north] with west < east and south < north"
    );
    let sources = b["sources"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default();
    ensure!(
        sources.iter().all(valid_source),
        "each source needs id, title, licence, https licenceUrl, licensors[] and producers[]"
    );
    let ids: HashSet<_> = sources.iter().map(|s| &s["id"]).collect();
    ensure!(
        ids.len() == sources.len(),
        "source IDs must be unique within a layer"
    );
    Ok(())
}

/// Dataset descriptor rules shared with `shared/.../tileapi/Datasets.kt`.
pub fn check_dataset(d: &Value) -> Result<()> {
    use crate::datasets::{CONTENT_LIMIT, MAX_FILES, object_url};
    ensure!(d["schemaVersion"] == 1, "dataset schemaVersion must be 1");
    ensure!(
        d["id"].as_str().is_some_and(crate::valid_id),
        "invalid dataset ID"
    );
    ensure!(
        text(&d["name"]) && text(&d["attribution"]),
        "dataset needs a name and attribution"
    );
    ensure!(
        d["snapshotDate"].as_str().is_some_and(valid_date),
        "snapshotDate must be YYYY-MM-DD"
    );
    ensure!(depth(d) <= 64, "dataset JSON nests deeper than 64 levels");
    let files = d["files"].as_array().map(Vec::as_slice).unwrap_or_default();
    ensure!(
        (1..=MAX_FILES).contains(&files.len()),
        "a dataset needs 1-{MAX_FILES} files"
    );
    let mut ids = HashSet::new();
    for f in files {
        let id = f["id"].as_str().unwrap_or_default();
        ensure!(
            crate::valid_id(id) && ids.insert(id),
            "dataset file IDs must be valid and unique"
        );
        let sha = f["sha256"].as_str().unwrap_or_default();
        let positive = |v: &Value, max: u64| v.as_u64().is_some_and(|n| (1..=max).contains(&n));
        ensure!(
            f["format"] == "geojson" && f["compression"] == "gzip",
            "dataset files must be gzip GeoJSON"
        );
        ensure!(
            crate::valid_hash(sha) && f["url"] == object_url(sha),
            "dataset file {id} needs a hash and its object URL"
        );
        ensure!(
            positive(&f["bytes"], CONTENT_LIMIT)
                && positive(&f["content"]["bytes"], CONTENT_LIMIT)
                && f["content"]["sha256"]
                    .as_str()
                    .is_some_and(crate::valid_hash),
            "dataset file {id} needs object and content sizes within 64 MiB"
        );
        ensure!(
            f["features"].as_u64().is_some_and(|n| n <= i32::MAX as u64),
            "dataset file {id} needs a feature count"
        );
    }
    if let Some(media) = d.get("media") {
        crate::media::check(media)?;
    }
    let sources = d["sources"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default();
    ensure!(
        !sources.is_empty() && sources.iter().all(valid_source),
        "each dataset source needs id, title, licence, https licenceUrl, licensors[] and producers[]"
    );
    let ids: HashSet<_> = sources.iter().map(|s| &s["id"]).collect();
    ensure!(
        ids.len() == sources.len(),
        "dataset source IDs must be unique"
    );
    Ok(())
}

/// Kotlin's `isBlank` also treats U+001C..U+001F as whitespace.
fn text(v: &Value) -> bool {
    v.as_str().is_some_and(|s| {
        !s.chars()
            .all(|c| c.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&c))
    })
}

/// Nesting depth as the Android parser counts it: each object or array opens a level.
fn depth(v: &Value) -> usize {
    match v {
        Value::Object(o) => 1 + o.values().map(depth).max().unwrap_or(0),
        Value::Array(a) => 1 + a.iter().map(depth).max().unwrap_or(0),
        _ => 0,
    }
}

fn valid_source(s: &Value) -> bool {
    let names = |k: &str| {
        s[k].as_array()
            .is_some_and(|a| a.iter().all(Value::is_string))
    };
    let date = |k: &str| s.get(k).is_none_or(|v| v.as_str().is_some_and(valid_date));
    let ordered = match (s["captureStart"].as_str(), s["captureEnd"].as_str()) {
        (Some(a), Some(b)) => a <= b,
        _ => true,
    };
    let resolution = s
        .get("resolutionMetres")
        .is_none_or(|v| v.as_f64().is_some_and(|m| m.is_finite() && m > 0.0));
    text(&s["id"])
        && text(&s["title"])
        && text(&s["licence"])
        && s["licenceUrl"]
            .as_str()
            .is_some_and(|u| u.starts_with("https://"))
        && names("licensors")
        && names("producers")
        && date("captureStart")
        && date("captureEnd")
        && ordered
        && resolution
}

fn valid_date(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len() != 10 || b[4] != b'-' || b[7] != b'-' {
        return false;
    }
    if ![0..4, 5..7, 8..10]
        .into_iter()
        .all(|r| b[r].iter().all(u8::is_ascii_digit))
    {
        return false;
    }
    let (year, month, day): (u32, u32, u32) = (
        s[0..4].parse().unwrap(),
        s[5..7].parse().unwrap(),
        s[8..10].parse().unwrap(),
    );
    let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    let days = [
        31,
        if leap { 29 } else { 28 },
        31,
        30,
        31,
        30,
        31,
        31,
        30,
        31,
        30,
        31,
    ];
    (1..=12).contains(&month) && day >= 1 && day <= days[month as usize - 1]
}

/// UTC RFC 3339 ending in `Z`, at most nine fraction digits so clients can parse instants.
pub fn valid_published(s: &str) -> bool {
    let b = s.as_bytes();
    if b.len() < 20
        || !s.is_char_boundary(10)
        || !valid_date(&s[..10])
        || b[10] != b'T'
        || !b.ends_with(b"Z")
    {
        return false;
    }
    let (h, m, sec) = (&b[11..13], &b[14..16], &b[17..19]);
    let two = |d: &[u8], max: u32| {
        d.iter().all(u8::is_ascii_digit)
            && u32::from(d[0] - b'0') * 10 + u32::from(d[1] - b'0') <= max
    };
    if b[13] != b':' || b[16] != b':' || !two(h, 23) || !two(m, 59) || !two(sec, 59) {
        return false;
    }
    let fraction = &b[19..b.len() - 1];
    fraction.is_empty()
        || (2..=10).contains(&fraction.len())
            && fraction[0] == b'.'
            && fraction[1..].iter().all(u8::is_ascii_digit)
}
