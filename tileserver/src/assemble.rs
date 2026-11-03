use crate::{
    archive::Archive,
    compat,
    coords::zxy,
    directory::Entry,
    hash, valid_id,
    writer::{atomic, sync_dir, write_object},
};
use anyhow::{Result, ensure};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, BTreeSet, HashSet},
    fs,
    path::{Path, PathBuf},
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub struct LayerConfig {
    pub id: String,
    pub name: String,
    /// One archive to split into an overview and cells. Empty when `cells` is used instead.
    #[serde(default)]
    pub input: PathBuf,
    /// A manifest of prebuilt cell archives (see `cells.rs`), so national layers need no single input.
    #[serde(default)]
    pub cells: Option<PathBuf>,
    pub cell_zoom: u8,
    pub attribution: String,
    pub sources: Vec<Value>,
    pub encoding: Value,
    pub tile_size: u32,
    pub schema: Option<Value>,
    #[serde(default)]
    pub description: String,
    /// Raster DEM decoding (`bushline.dem` in the layer JSON); absent for imagery and vector layers.
    #[serde(default)]
    pub dem: Option<Value>,
}
pub use crate::compat::valid_published;

pub fn assemble(
    store: &Path,
    release: &str,
    published: &str,
    configs: &[LayerConfig],
    retained: &[String],
) -> Result<()> {
    assemble_with(store, release, published, configs, &[], retained)
}

pub fn assemble_with(
    store: &Path,
    release: &str,
    published: &str,
    configs: &[LayerConfig],
    datasets: &[crate::datasets::DatasetConfig],
    retained: &[String],
) -> Result<()> {
    ensure!(
        valid_id(release)
            && retained.iter().all(|r| valid_id(r) && r != release)
            && retained.iter().collect::<HashSet<_>>().len() == retained.len(),
        "invalid release ID"
    );
    ensure!(
        valid_published(published),
        "published must be UTC RFC 3339 ending in Z, e.g. 2026-11-01T00:00:00Z"
    );
    ensure!(!configs.is_empty(), "no layers");
    let _lock = crate::writer_lock(store)?;
    let dest = store.join("releases").join(release);
    ensure!(!dest.exists(), "release already exists (immutable)");
    fs::create_dir_all(store.join("releases"))?;
    let stage = store
        .join("releases")
        .join(format!(".stage-{}", std::process::id()));
    fs::create_dir(&stage)?;
    fs::create_dir(stage.join("layers"))?;
    // Datasets first: a bad dataset config should fail before hours of layer rewriting.
    let datasets = crate::datasets::stage(datasets, store, &stage, release)?;
    let mut layers = Vec::new();
    let mut ids = BTreeSet::new();
    for config in configs {
        ensure!(
            valid_id(&config.id) && ids.insert(&config.id),
            "invalid/duplicate layer ID"
        );
        ensure!(
            config.tile_size > 0 && !config.sources.is_empty(),
            "missing tile size/sources"
        );
        ensure!(
            config.input.as_os_str().is_empty() != config.cells.is_none(),
            "set exactly one of input and cells"
        );
        let objects = store.join("objects");
        let parts = match &config.cells {
            Some(manifest) => crate::cells::from_cells(config, manifest, &objects)?,
            None => split(config, &objects)?,
        };
        let (kind, format, compression) = kind(&parts.header)?;
        let records = parts.records;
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
        if let Some(dem) = &config.dem {
            ensure!(
                kind == "raster" && format != "avif",
                "{}: a DEM layer needs lossless raster tiles",
                config.id
            );
            ext["dem"] = dem.clone();
        }
        if let Some(overview) = parts.overview {
            ext["overview"] = overview;
        }
        let mut layer = json!({"tilejson":"3.0.0","name":config.name,"description":config.description,"tiles":[format!("/v1/r/{release}/t/{}/{{z}}/{{x}}/{{y}}",config.id)],"minzoom":parts.minzoom,"maxzoom":parts.maxzoom,"bounds":parts.bounds,"attribution":config.attribution,"bushline":ext});
        if kind == "vector" {
            let metadata = parts.metadata;
            ensure!(
                metadata["vector_layers"].is_array() && config.schema.is_some(),
                "vector metadata/schema required"
            );
            layer["vector_layers"] = metadata["vector_layers"].clone();
            layer["bushline"]["schema"] = json!(config.schema);
        }
        compat::check_layer(&layer)?;
        let bytes = serde_json::to_vec(&layer)?;
        ensure!(bytes.len() <= 256 * 1024, "layer exceeds 256 KiB");
        atomic(
            &stage.join("layers").join(format!("{}.json", config.id)),
            &bytes,
        )?;
        layers.push(json!({"id":config.id,"url":format!("/v1/r/{release}/layers/{}.json",config.id),"sha256":hash(&bytes),"bytes":bytes.len()}));
    }
    layers.sort_by(|a, b| a["id"].as_str().cmp(&b["id"].as_str()));
    let mut record = json!({"schemaVersion":1,"release":release,"published":published,"retained":retained,"layers":layers});
    // Omitted when empty, so releases without datasets keep their exact pre-extension bytes.
    if !datasets.is_empty() {
        record["datasets"] = json!(datasets);
    }
    let pointer = serde_json::to_vec(&record)?;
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

/// A layer's objects and header-derived facts, however its archives were produced.
pub struct Parts {
    pub header: [u8; 127],
    pub minzoom: u8,
    pub maxzoom: u8,
    pub bounds: [f64; 4],
    pub overview: Option<Value>,
    pub records: Vec<Value>,
    pub metadata: Value,
}

pub fn kind(header: &[u8; 127]) -> Result<(&'static str, &'static str, &'static str)> {
    let (kind, format) = match header[99] {
        1 => ("vector", "mvt"),
        2 => ("raster", "png"),
        4 => ("raster", "webp"),
        5 => ("raster", "avif"),
        _ => anyhow::bail!("unsupported tile type"),
    };
    let compression = match header[98] {
        1 => "none",
        2 if kind == "vector" => "gzip",
        _ => anyhow::bail!("unsupported tile compression"),
    };
    Ok((kind, format, compression))
}

pub fn header_bounds(header: &[u8; 127]) -> [f64; 4] {
    [102, 106, 110, 114]
        .map(|i| f64::from(i32::from_le_bytes(header[i..i + 4].try_into().unwrap())) / 1e7)
}

fn split(config: &LayerConfig, objects: &Path) -> Result<Parts> {
    let source = Archive::open(&config.input)?;
    ensure!(
        config.cell_zoom >= source.header[100] && config.cell_zoom <= 31,
        "invalid cellZoom"
    );
    kind(&source.header)?;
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
        let mut record = write_object(&source, &entries, objects)?;
        record["x"] = json!(x);
        record["y"] = json!(y);
        record["sourceIds"] = json!(source_ids);
        records.push(record);
    }
    let overview = if overview.is_empty() {
        None
    } else {
        Some(write_object(&source, &overview, objects)?)
    };
    let metadata = if source.header[99] == 1 {
        source.metadata()?
    } else {
        Value::Null
    };
    Ok(Parts {
        header: source.header,
        minzoom: source.header[100],
        maxzoom: source.header[101],
        bounds: header_bounds(&source.header),
        overview,
        records,
        metadata,
    })
}
