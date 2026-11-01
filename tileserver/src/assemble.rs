use crate::{
    archive::Archive,
    coords::zxy,
    directory::Entry,
    hash, valid_id,
    writer::{atomic, sync_dir, write_object},
};
use anyhow::{Result, ensure};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, BTreeSet},
    fs,
    path::{Path, PathBuf},
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct LayerConfig {
    pub id: String,
    pub name: String,
    pub input: PathBuf,
    pub cell_zoom: u8,
    pub attribution: String,
    pub sources: Vec<Value>,
    pub encoding: Value,
    pub tile_size: u32,
    pub schema: Option<Value>,
    #[serde(default)]
    pub description: String,
}
pub fn assemble(
    store: &Path,
    release: &str,
    published: &str,
    configs: &[LayerConfig],
    retained: &[String],
) -> Result<()> {
    ensure!(
        valid_id(release) && retained.iter().all(|r| valid_id(r) && r != release),
        "invalid release ID"
    );
    ensure!(!configs.is_empty(), "no layers");
    let dest = store.join("releases").join(release);
    ensure!(!dest.exists(), "release already exists (immutable)");
    fs::create_dir_all(store.join("releases"))?;
    let stage = store
        .join("releases")
        .join(format!(".stage-{}", std::process::id()));
    fs::create_dir(&stage)?;
    fs::create_dir(stage.join("layers"))?;
    let mut layers = Vec::new();
    let mut ids = BTreeSet::new();
    for config in configs {
        ensure!(
            valid_id(&config.id) && ids.insert(&config.id),
            "invalid/duplicate layer ID"
        );
        let source = Archive::open(&config.input)?;
        ensure!(
            config.cell_zoom >= source.header[100] && config.cell_zoom <= 31,
            "invalid cellZoom"
        );
        ensure!(
            config.tile_size > 0 && !config.sources.is_empty(),
            "missing tile size/sources"
        );
        ensure!(
            config.sources.iter().all(valid_source),
            "each source needs id, title, licence, https licenceUrl, licensors[] and producers[]"
        );
        let (kind, format) = match source.header[99] {
            1 => ("vector", "mvt"),
            2 => ("raster", "png"),
            4 => ("raster", "webp"),
            5 => ("raster", "avif"),
            _ => anyhow::bail!("unsupported tile type"),
        };
        let compression = match source.header[98] {
            1 => "none",
            2 if kind == "vector" => "gzip",
            _ => anyhow::bail!("unsupported tile compression"),
        };
        let mut overview = Vec::new();
        let mut cells: BTreeMap<(u32, u32), Vec<Entry>> = BTreeMap::new();
        let mut last = None;
        for e in source.entries()? {
            for id in e.id..e.id + e.run {
                ensure!(last.is_none_or(|n| id > n), "overlapping/unsorted tiles");
                last = Some(id);
                let (z, x, y) = zxy(id);
                ensure!(
                    z >= source.header[100] && z <= source.header[101],
                    "tile outside archive zoom range"
                );
                let tile = Entry {
                    id,
                    run: 1,
                    ..e.clone()
                };
                if z < config.cell_zoom {
                    overview.push(tile);
                } else {
                    cells
                        .entry((x >> (z - config.cell_zoom), y >> (z - config.cell_zoom)))
                        .or_default()
                        .push(tile);
                }
            }
        }
        let source_ids: Vec<_> = config.sources.iter().map(|s| s["id"].clone()).collect();
        ensure!(
            source_ids.iter().all(Value::is_string),
            "source IDs required"
        );
        let mut records = Vec::new();
        for ((x, y), entries) in cells {
            let mut record = write_object(&source, &entries, &store.join("objects"))?;
            record["x"] = json!(x);
            record["y"] = json!(y);
            record["sourceIds"] = json!(source_ids);
            records.push(record);
        }
        let index = json!({"schemaVersion":1,"release":release,"layer":config.id,"cellZoom":config.cell_zoom,"cells":records});
        let index_bytes = serde_json::to_vec(&index)?;
        ensure!(
            index_bytes.len() <= 8 * 1024 * 1024,
            "cell index exceeds 8 MiB"
        );
        fs::create_dir(stage.join("layers").join(&config.id))?;
        atomic(
            &stage.join("layers").join(&config.id).join("cells.json"),
            &index_bytes,
        )?;
        let mut ext = json!({"kind":kind,"format":format,"tileCompression":compression,"tileSize":config.tile_size,"encoding":config.encoding,"cellZoom":config.cell_zoom,"sources":config.sources,"cells":{"url":format!("/v1/r/{release}/layers/{}/cells.json",config.id),"sha256":hash(&index_bytes),"bytes":index_bytes.len(),"count":records.len()}});
        if !overview.is_empty() {
            ext["overview"] = write_object(&source, &overview, &store.join("objects"))?;
        }
        let bounds: Vec<_> = [102, 106, 110, 114]
            .iter()
            .map(|&i| {
                f64::from(i32::from_le_bytes(
                    source.header[i..i + 4].try_into().unwrap(),
                )) / 1e7
            })
            .collect();
        let mut layer = json!({"tilejson":"3.0.0","name":config.name,"description":config.description,"tiles":[format!("/v1/r/{release}/t/{}/{{z}}/{{x}}/{{y}}",config.id)],"minzoom":source.header[100],"maxzoom":source.header[101],"bounds":bounds,"attribution":config.attribution,"bushline":ext});
        if kind == "vector" {
            let metadata = source.metadata()?;
            ensure!(
                metadata["vector_layers"].is_array() && config.schema.is_some(),
                "vector metadata/schema required"
            );
            layer["vector_layers"] = metadata["vector_layers"].clone();
            layer["bushline"]["schema"] = json!(config.schema);
        }
        let bytes = serde_json::to_vec(&layer)?;
        ensure!(bytes.len() <= 256 * 1024, "layer exceeds 256 KiB");
        atomic(
            &stage.join("layers").join(format!("{}.json", config.id)),
            &bytes,
        )?;
        layers.push(json!({"id":config.id,"url":format!("/v1/r/{release}/layers/{}.json",config.id),"sha256":hash(&bytes),"bytes":bytes.len()}));
    }
    layers.sort_by(|a, b| a["id"].as_str().cmp(&b["id"].as_str()));
    let pointer = serde_json::to_vec(
        &json!({"schemaVersion":1,"release":release,"published":published,"retained":retained,"layers":layers}),
    )?;
    ensure!(pointer.len() <= 256 * 1024, "release exceeds 256 KiB");
    atomic(&stage.join("release.json"), &pointer)?;
    sync_dir(&stage.join("layers"))?;
    sync_dir(&stage)?;
    for r in retained {
        ensure!(
            store
                .join("releases")
                .join(r)
                .join("release.json")
                .is_file(),
            "retained release missing"
        );
    }
    fs::rename(stage, &dest)?;
    sync_dir(&store.join("releases"))?;
    // Validate the complete candidate before changing the live pointer.
    crate::store::Snapshot::load(store, pointer.clone())?;
    atomic(&store.join("current.json"), &pointer)
}

fn valid_source(s: &Value) -> bool {
    let text = |k: &str| s[k].as_str().is_some_and(|v| !v.trim().is_empty());
    let names = |k: &str| {
        s[k].as_array()
            .is_some_and(|a| a.iter().all(Value::is_string))
    };
    text("id")
        && text("title")
        && text("licence")
        && s["licenceUrl"]
            .as_str()
            .is_some_and(|u| u.starts_with("https://"))
        && names("licensors")
        && names("producers")
}
