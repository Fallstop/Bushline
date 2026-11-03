mod common;
use bushline_tiles::assemble::assemble;
use common::*;
use serde_json::{Value, json};
use std::fs;

#[test]
fn dem_decoding_is_published_on_lossless_raster_layers_only() {
    let dir = tempfile::tempdir().unwrap();
    let png = dir.path().join("png.pmtiles");
    source(&png, false);
    let dem = json!({"encoding":"mapbox","baseShift":-10000.0,"interval":0.1,"nodata":"alpha0"});
    let mut layer = config(&png, false);
    layer.dem = Some(dem.clone());
    assemble(dir.path(), "dem-a", "2026-11-03T00:00:00Z", &[layer], &[]).unwrap();
    let doc: Value = serde_json::from_slice(
        &fs::read(dir.path().join("releases/dem-a/layers/png.json")).unwrap(),
    )
    .unwrap();
    assert_eq!(doc["bushline"]["dem"], dem);
    assert_eq!(doc["bushline"]["format"], "png");

    let plain = config(&png, false);
    assemble(dir.path(), "dem-b", "2026-11-03T00:00:00Z", &[plain], &[]).unwrap();
    let doc: Value = serde_json::from_slice(
        &fs::read(dir.path().join("releases/dem-b/layers/png.json")).unwrap(),
    )
    .unwrap();
    assert!(
        doc["bushline"].get("dem").is_none(),
        "imagery layers carry no dem field"
    );

    let mvt = dir.path().join("mvt.pmtiles");
    source(&mvt, true);
    let mut vector = config(&mvt, true);
    vector.dem = Some(dem);
    let err = assemble(dir.path(), "dem-c", "2026-11-03T00:00:00Z", &[vector], &[]).unwrap_err();
    assert!(err.to_string().contains("lossless raster"), "{err}");
}
