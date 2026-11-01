use bushline_tiles::compat::check_layer;
use serde_json::{Value, json};

fn layer() -> Value {
    json!({"name":"Test","attribution":"Test","minzoom":0,"maxzoom":14,"bounds":[170.0,-45.0,175.0,-40.0],
        "bushline":{"kind":"raster","cellZoom":12,"tileSize":512,"sources":[{"id":"a","title":"A","licence":"CC-BY-4.0",
        "licenceUrl":"https://creativecommons.org/licenses/by/4.0/","licensors":[],"producers":[],
        "captureStart":"2024-12-06","captureEnd":"2025-03-27","resolutionMetres":0.25}]}})
}

#[test]
fn accepts_client_valid_layer() {
    check_layer(&layer()).unwrap();
}

#[test]
fn rejects_what_the_android_parser_rejects() {
    let cases: [fn(&mut Value); 11] = [
        |l| l["bushline"]["tileSize"] = json!(2_147_483_648u64),
        |l| l["bushline"]["sources"][0]["title"] = json!("\u{1c} \u{1f}"),
        |l| {
            let mut deep = json!(1);
            for _ in 0..64 {
                deep = json!([deep]);
            }
            l["bushline"]["encoding"] = deep;
        },
        |l| {
            let s = l["bushline"]["sources"][0].clone();
            l["bushline"]["sources"].as_array_mut().unwrap().push(s);
        },
        |l| l["bounds"] = json!([170.0, -45.0, 170.0, -40.0]),
        |l| l["bounds"] = json!([175.0, -45.0, 170.0, -40.0]),
        |l| l["maxzoom"] = json!(27),
        |l| l["bushline"]["sources"][0]["captureEnd"] = json!("2024-01-01"),
        |l| l["bushline"]["sources"][0]["captureStart"] = json!("2025-02-30"),
        |l| l["bushline"]["sources"][0]["resolutionMetres"] = json!(0),
        |l| l["bushline"]["kind"] = json!("vector"),
    ];
    for (i, mutate) in cases.iter().enumerate() {
        let mut l = layer();
        mutate(&mut l);
        assert!(check_layer(&l).is_err(), "case {i} should be rejected");
    }
}
