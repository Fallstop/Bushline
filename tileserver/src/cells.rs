//! Assemble a layer from prebuilt per-cell archives instead of one input archive.
//!
//! Manifest JSON (paths resolve against the process working directory, like `input`):
//! `{"overview": "path" | null, "cells": [{"x": 4016, "y": 2559, "path": "…", "sourceIds": ["…"]}]}`.
//! Each archive is rewritten through the same canonical writer as `split`, so a cell's object hash
//! depends only on its tiles, whichever path produced them.
use crate::{
    archive::Archive,
    assemble::{LayerConfig, Parts, header_bounds, kind},
    coords::zxy,
    directory::Entry,
    writer::write_object,
};
use anyhow::{Context, Result, ensure};
use serde::Deserialize;
use serde_json::{Value, json};
use std::{
    collections::{BTreeMap, BTreeSet},
    path::{Path, PathBuf},
};

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Manifest {
    overview: Option<PathBuf>,
    cells: Vec<CellInput>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CellInput {
    x: u32,
    y: u32,
    path: PathBuf,
    source_ids: Vec<String>,
}

/// Every tile of an archive as single entries, checked sorted and inside its own header zooms.
fn tiles(archive: &Archive) -> Result<Vec<Entry>> {
    let mut out = Vec::new();
    let mut last = None;
    for e in archive.entries()? {
        for id in e.id..e.id + e.run {
            ensure!(last.is_none_or(|n| id > n), "overlapping/unsorted tiles");
            last = Some(id);
            let z = zxy(id).0;
            ensure!(
                z >= archive.header[100] && z <= archive.header[101],
                "tile outside archive zoom range"
            );
            out.push(Entry {
                id,
                run: 1,
                ..e.clone()
            });
        }
    }
    ensure!(!out.is_empty(), "empty archive");
    Ok(out)
}

pub fn from_cells(config: &LayerConfig, manifest: &Path, objects: &Path) -> Result<Parts> {
    let m: Manifest = serde_json::from_slice(&std::fs::read(manifest)?)
        .with_context(|| format!("cells manifest {}", manifest.display()))?;
    ensure!(!m.cells.is_empty(), "cells manifest has no cells");
    ensure!(config.cell_zoom <= 31, "invalid cellZoom");
    let known: BTreeSet<_> = config
        .sources
        .iter()
        .filter_map(|s| s["id"].as_str())
        .collect();
    ensure!(known.len() == config.sources.len(), "source IDs required");
    let mut header: Option<[u8; 127]> = None;
    let (mut min, mut max) = (u8::MAX, 0u8);
    let mut bounds = [180f64, 90f64, -180f64, -90f64];
    // Layer bounds describe the data, so they come from cells: coarse overview tiles always overhang it.
    let mut take = |a: &Archive, data_bounds: bool| -> Result<()> {
        kind(&a.header)?;
        match header {
            None => header = Some(a.header),
            Some(h) => ensure!(
                h[98] == a.header[98] && h[99] == a.header[99],
                "archives differ in tile type or compression"
            ),
        }
        if !data_bounds {
            return Ok(());
        }
        let b = header_bounds(&a.header);
        bounds = [
            bounds[0].min(b[0]),
            bounds[1].min(b[1]),
            bounds[2].max(b[2]),
            bounds[3].max(b[3]),
        ];
        Ok(())
    };
    let mut records = BTreeMap::new();
    for c in &m.cells {
        ensure!(
            !c.source_ids.is_empty() && c.source_ids.iter().all(|s| known.contains(s.as_str())),
            "cell {}/{} sourceIds must be non-empty layer source IDs",
            c.x,
            c.y
        );
        let archive =
            Archive::open(&c.path).with_context(|| format!("cell {}", c.path.display()))?;
        take(&archive, true)?;
        let entries = tiles(&archive)?;
        for e in &entries {
            let (z, x, y) = zxy(e.id);
            ensure!(
                z >= config.cell_zoom
                    && (x >> (z - config.cell_zoom), y >> (z - config.cell_zoom)) == (c.x, c.y),
                "{}: tile {z}/{x}/{y} is outside cell {}/{}",
                c.path.display(),
                c.x,
                c.y
            );
            min = min.min(z);
            max = max.max(z);
        }
        let mut record = write_object(&archive, &entries, objects)?;
        record["x"] = json!(c.x);
        record["y"] = json!(c.y);
        record["sourceIds"] = json!(c.source_ids);
        ensure!(
            records.insert((c.x, c.y), record).is_none(),
            "duplicate cell {}/{}",
            c.x,
            c.y
        );
    }
    let overview = match &m.overview {
        None => None,
        Some(path) => {
            let archive =
                Archive::open(path).with_context(|| format!("overview {}", path.display()))?;
            take(&archive, false)?;
            let entries = tiles(&archive)?;
            for e in &entries {
                let z = zxy(e.id).0;
                ensure!(
                    z < config.cell_zoom,
                    "overview tile at z{z} is not below cellZoom"
                );
                min = min.min(z);
                max = max.max(z);
            }
            Some(write_object(&archive, &entries, objects)?)
        }
    };
    let header = header.expect("at least one cell");
    let metadata = if header[99] == 1 {
        Archive::open(&m.cells[0].path)?.metadata()?
    } else {
        Value::Null
    };
    Ok(Parts {
        header,
        minzoom: min,
        maxzoom: max,
        bounds,
        overview,
        records: records.into_values().collect(),
        metadata,
    })
}
