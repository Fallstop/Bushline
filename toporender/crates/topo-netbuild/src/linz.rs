//! LINZ Topo50 roads, tracks and ferries, and the bridges and tunnels that
//! keep crossing lines apart.

use crate::{Input, Line};
use anyhow::{Context, Result};
use std::collections::{BTreeMap, HashMap};
use std::path::Path;
use topo_core::expr::Value;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::scene::{FeatureSource, Table};
use topo_gpkg::GpkgSource;
use topo_net::{Class, flag};

/// LINZ's ends meet exactly; half a metre covers the rounding.
const TOL: f64 = 0.5;

/// Reads `topographic-data/topographic-data.gpkg` under `data`.
pub fn read(data: &Path) -> Result<Input> {
    let dbs = BTreeMap::from([("topo".to_string(), "topographic-data/topographic-data.gpkg".to_string())]);
    let mut src = GpkgSource::new(data, &dbs);
    let mut input = Input::default();
    let mut names: HashMap<String, u32> = HashMap::new();
    let mut name = |input: &mut Input, raw: Option<&str>, tidy: bool| match raw {
        Some(n) if !n.trim().is_empty() => {
            let n = if tidy { title(n.trim()) } else { n.trim().to_string() };
            *names.entry(n.clone()).or_insert_with(|| {
                input.names.push(n);
                input.names.len() as u32 - 1
            })
        }
        _ => u32::MAX,
    };

    let roads = all(&mut src, "road_line")?;
    let col = columns(&roads, &["name", "status", "surface", "highway_number"])?;
    for f in &roads.rows {
        let text = |i: usize| text(&f.values[col[i]]);
        let class = match (text(0), text(3), text(2)) {
            (Some(n), _, _) if n.to_ascii_uppercase().contains("MOTORWAY") => Class::Motorway,
            (_, Some(_), _) => Class::Highway,
            (_, _, Some("sealed")) => Class::RoadSealed,
            (_, _, Some("metalled")) => Class::RoadMetalled,
            _ => Class::RoadUnmetalled,
        };
        // A road still being built is not yet a way through.
        let flags = flag::LINZ | if text(1).is_some() { flag::CLOSED } else { 0 };
        let name = name(&mut input, text(0), true);
        push(&mut input, &f.geom, class, flags, name);
    }

    let tracks = all(&mut src, "track_line")?;
    let col = columns(&tracks, &["name", "status", "track_type", "subtype"])?;
    for f in &tracks.rows {
        let text = |i: usize| text(&f.values[col[i]]);
        let class = match (text(3), text(2)) {
            (Some("vehicle"), _) => Class::VehicleTrack,
            (Some("cycle_only"), _) => Class::CycleTrack,
            (_, Some("route")) => Class::Route,
            _ => Class::FootTrack,
        };
        let flags = flag::LINZ | if text(1) == Some("closed") { flag::CLOSED } else { 0 };
        let name = name(&mut input, text(0), false);
        push(&mut input, &f.geom, class, flags, name);
    }

    for f in &all(&mut src, "ferry_line")?.rows {
        push(&mut input, &f.geom, Class::Ferry, flag::LINZ, u32::MAX);
    }
    for table in ["bridge_line", "tunnel_line"] {
        for f in &all(&mut src, table)?.rows {
            input.barriers.extend(parts(&f.geom).filter(|p| p.len() >= 2).map(<[Pt]>::to_vec));
        }
    }
    Ok(input)
}

/// Every row of a table. The mainland and the Chatham Islands are asked for
/// separately: one box over both would straddle 180 degrees, where the data's
/// longitudes change sign.
fn all(src: &mut GpkgSource, table: &str) -> Result<Table> {
    let mut out = src.query("topo", table, BBox::new(1.0e6, 4.7e6, 2.1e6, 6.3e6)).with_context(|| table.to_string())?;
    out.rows.extend(src.query("topo", table, BBox::new(2.35e6, 5.0e6, 2.55e6, 5.2e6))?.rows);
    Ok(out)
}

fn push(input: &mut Input, geom: &Geometry, class: Class, flags: u8, name: u32) {
    for part in parts(geom) {
        let mut pts: Vec<Pt> = Vec::with_capacity(part.len());
        for &p in part {
            if pts.last().is_none_or(|l| l.dist(p) > 0.0) {
                pts.push(p);
            }
        }
        if pts.len() >= 2 {
            input.lines.push(Line { pts, class, flags, name, tol: TOL });
        }
    }
}

fn parts(geom: &Geometry) -> impl Iterator<Item = &[Pt]> {
    let lines: &[Vec<Pt>] = match geom {
        Geometry::Lines(l) => l,
        _ => &[],
    };
    lines.iter().map(Vec::as_slice)
}

fn columns(t: &Table, names: &[&str]) -> Result<Vec<usize>> {
    names.iter().map(|n| t.columns.iter().position(|c| c == n).with_context(|| format!("column `{n}` is missing"))).collect()
}

fn text(v: &Value) -> Option<&str> {
    match v {
        Value::Text(s) => Some(s.as_str()),
        _ => None,
    }
}

/// LINZ writes road names in capitals: "MCRAE ROAD" to "McRae Road".
fn title(name: &str) -> String {
    name.split(' ')
        .map(|w| {
            let mut out = String::new();
            let upper = w.to_uppercase();
            let (head, rest) = if upper.starts_with("MC") && w.chars().count() > 3 { ("Mc", &w[2..]) } else { ("", w) };
            out.push_str(head);
            // After a hyphen or apostrophe the next letter is a capital again.
            let mut start = true;
            for c in rest.chars() {
                if start {
                    out.extend(c.to_uppercase());
                } else {
                    out.extend(c.to_lowercase());
                }
                start = c == '-' || c == '\'';
            }
            out
        })
        .collect::<Vec<_>>()
        .join(" ")
}

#[cfg(test)]
mod tests {
    #[test]
    fn road_names_are_title_cased() {
        assert_eq!(super::title("MCRAE ROAD"), "McRae Road");
        assert_eq!(super::title("PŪRIRI DRIVE"), "Pūriri Drive");
        assert_eq!(super::title("AUCKLAND-HAMILTON MOTORWAY"), "Auckland-Hamilton Motorway");
        assert_eq!(super::title("STATE HIGHWAY 1"), "State Highway 1");
    }
}
