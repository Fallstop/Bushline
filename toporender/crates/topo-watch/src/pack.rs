//! Writes a grid pack: blocks on a square lattice, read by range (pebble/docs/formats.md).

use crate::grid::PAGE;
use anyhow::{Context, Result, ensure};
use serde_json::json;
use std::collections::BTreeMap;
use std::io::Write;

pub struct Layer {
    /// Metres per pixel, or between posts.
    pub unit: u32,
    /// Blocks with something in them, by row and column.
    pub blocks: BTreeMap<(i64, i64), Vec<u8>>,
}

pub fn write(what: &str, built: &str, sources: &[&str], layers: &[Layer], out: &mut impl Write) -> Result<u64> {
    struct Table {
        x0: i64,
        y0: i64,
        cols: i64,
        rows: i64,
    }
    let page = |v: i64| v.div_euclid(PAGE);
    let tables: Vec<Table> = layers
        .iter()
        .map(|l| {
            let xs = || l.blocks.keys().map(|k| page(k.1));
            let ys = || l.blocks.keys().map(|k| page(k.0));
            let (x0, y0) = (xs().min().unwrap_or(0), ys().min().unwrap_or(0));
            Table { x0, y0, cols: xs().max().map_or(0, |x| x - x0 + 1), rows: ys().max().map_or(0, |y| y - y0 + 1) }
        })
        .collect();
    let entries: i64 = tables.iter().map(|t| t.cols * t.rows).sum();

    // The JSON names offsets that depend on its own length, so it is padded to a fixed one.
    let describe = |json_len: usize| {
        let mut table = 20 + json_len as i64;
        let list: Vec<_> = layers
            .iter()
            .zip(&tables)
            .map(|(l, t)| {
                let v = json!({"unit": l.unit, "x0": t.x0, "y0": t.y0, "cols": t.cols, "rows": t.rows, "table": table});
                table += t.cols * t.rows * 4;
                v
            })
            .collect();
        json!({"what": what, "built": built, "sources": sources, "layers": list}).to_string()
    };
    let json_len = (describe(0).len() + 64).next_multiple_of(4);
    let mut text = describe(json_len);
    ensure!(text.len() <= json_len);
    text.extend(std::iter::repeat_n(' ', json_len - text.len()));
    let head = 20 + json_len as u64 + entries as u64 * 4;

    let mut at = head;
    let mut offsets: Vec<u32> = Vec::new();
    let mut order: Vec<(&Layer, i64, i64)> = Vec::new();
    for (l, t) in layers.iter().zip(&tables) {
        for y in t.y0..t.y0 + t.rows {
            for x in t.x0..t.x0 + t.cols {
                let bytes: usize = in_page(l, x, y).map(|b| b.map_or(0, |b| b.len())).sum();
                if bytes == 0 {
                    offsets.push(0);
                    continue;
                }
                offsets.push(u32::try_from(at).context("a grid pack must stay under 4 GiB")?);
                order.push((l, x, y));
                at += (PAGE * PAGE * 2) as u64 + bytes as u64;
            }
        }
    }

    out.write_all(b"BUSHGRID")?;
    for v in [1, head as u32, json_len as u32] {
        out.write_all(&v.to_le_bytes())?;
    }
    out.write_all(text.as_bytes())?;
    for o in offsets {
        out.write_all(&o.to_le_bytes())?;
    }
    for (l, x, y) in order {
        for b in in_page(l, x, y) {
            let n = u16::try_from(b.map_or(0, |b| b.len())).context("a block is over 64 KiB")?;
            out.write_all(&n.to_le_bytes())?;
        }
        for b in in_page(l, x, y).flatten() {
            out.write_all(b)?;
        }
    }
    Ok(at)
}

fn in_page(l: &Layer, px: i64, py: i64) -> impl Iterator<Item = Option<&Vec<u8>>> {
    (0..PAGE * PAGE).map(move |i| l.blocks.get(&(py * PAGE + i / PAGE, px * PAGE + i % PAGE)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn blocks_are_found_where_the_tables_say() {
        let layer = |unit, keys: &[(i64, i64)]| Layer { unit, blocks: keys.iter().map(|k| (*k, vec![unit as u8, k.0 as u8, k.1 as u8])).collect() };
        let layers = [layer(8, &[(70, 40), (70, 41), (140, 33)]), layer(16, &[(1, 1)])];
        let mut f = Vec::new();
        assert_eq!(write("map", "2026-12-28", &["LINZ"], &layers, &mut f).unwrap(), f.len() as u64);
        let u32_at = |i: usize| u32::from_le_bytes(f[i..i + 4].try_into().unwrap()) as usize;
        let json: serde_json::Value = serde_json::from_slice(&f[20..20 + u32_at(16)]).unwrap();
        for l in &layers {
            let t = json["layers"].as_array().unwrap().iter().find(|t| t["unit"] == l.unit).unwrap();
            let n = |k: &str| t[k].as_i64().unwrap();
            for ((y, x), want) in &l.blocks {
                let page = (y.div_euclid(PAGE) - n("y0")) * n("cols") + x.div_euclid(PAGE) - n("x0");
                let at = u32_at((n("table") + page * 4) as usize);
                let slot = (y.rem_euclid(PAGE) * PAGE + x.rem_euclid(PAGE)) as usize;
                let len = |i: usize| u16::from_le_bytes(f[at + i * 2..at + i * 2 + 2].try_into().unwrap()) as usize;
                let from = at + 2048 + (0..slot).map(len).sum::<usize>();
                assert_eq!(&f[from..from + len(slot)], want);
            }
        }
        assert_eq!(u32_at(12), json["layers"][1]["table"].as_u64().unwrap() as usize + 4);
    }
}
