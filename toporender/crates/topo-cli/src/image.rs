//! PNG output and image comparison metrics.

use anyhow::Result;
use serde::Serialize;
use std::fs::File;
use std::io::BufWriter;
use std::path::Path;

pub fn write_png(path: &Path, w: u32, h: u32, data: &[u8], channels: usize) -> Result<()> {
    let mut enc = png::Encoder::new(BufWriter::new(File::create(path)?), w, h);
    enc.set_color(if channels == 4 { png::ColorType::Rgba } else { png::ColorType::Rgb });
    enc.set_depth(png::BitDepth::Eight);
    enc.set_compression(png::Compression::Fast);
    enc.write_header()?.write_image_data(data)?;
    Ok(())
}

pub fn rgba_to_rgb(rgba: &[u8]) -> Vec<u8> {
    rgba.as_chunks::<4>().0.iter().flat_map(|p| [p[0], p[1], p[2]]).collect()
}

#[derive(Serialize, Clone, Debug)]
pub struct ClassError {
    pub class: String,
    /// Share of all badly mismatched pixels whose topmost rendered item is this class.
    pub share: f64,
    pub pixels: u64,
}

#[derive(Serialize, Clone, Debug)]
pub struct Metrics {
    pub width: u32,
    pub height: u32,
    /// Mean absolute channel difference, 0-255.
    pub mae: f64,
    /// Fraction of pixels whose best match within one pixel still differs by more than 32 / 64.
    pub bad32: f64,
    pub bad64: f64,
    pub worst_classes: Vec<ClassError>,
}

/// Per-pixel mismatch, tolerant of a one-pixel shift: the smallest maximum
/// channel difference between `ours` at a pixel and `theirs` in its 3x3 block,
/// and the other way round, taking the larger so missing ink counts both ways.
pub fn mismatch(ours: &[u8], theirs: &[u8], w: usize, h: usize) -> Vec<u8> {
    let px = |img: &[u8], x: usize, y: usize| -> [i32; 3] {
        let i = (y * w + x) * 3;
        [img[i] as i32, img[i + 1] as i32, img[i + 2] as i32]
    };
    let one_way = |a: &[u8], b: &[u8], x: usize, y: usize| -> i32 {
        let p = px(a, x, y);
        let mut best = i32::MAX;
        for yy in y.saturating_sub(1)..=(y + 1).min(h - 1) {
            for xx in x.saturating_sub(1)..=(x + 1).min(w - 1) {
                let q = px(b, xx, yy);
                best = best.min((p[0] - q[0]).abs().max((p[1] - q[1]).abs()).max((p[2] - q[2]).abs()));
            }
        }
        best
    };
    let mut out = vec![0u8; w * h];
    for y in 0..h {
        for x in 0..w {
            out[y * w + x] = one_way(ours, theirs, x, y).max(one_way(theirs, ours, x, y)) as u8;
        }
    }
    out
}

pub fn metrics(ours: &[u8], theirs: &[u8], w: usize, h: usize, class_ids: Option<&[u8]>, classes: &[String]) -> (Metrics, Vec<u8>) {
    let mis = mismatch(ours, theirs, w, h);
    let n = (w * h) as f64;
    let mae = ours.iter().zip(theirs).map(|(a, b)| (*a as f64 - *b as f64).abs()).sum::<f64>() / (n * 3.0);
    let bad = |t: u8| mis.iter().filter(|m| **m > t).count() as f64 / n;
    let mut worst = Vec::new();
    if let Some(ids) = class_ids {
        let mut counts = std::collections::BTreeMap::<u32, u64>::new();
        for (i, m) in mis.iter().enumerate() {
            if *m > 48 {
                let id = (ids[i * 4] as u32) << 16 | (ids[i * 4 + 1] as u32) << 8 | ids[i * 4 + 2] as u32;
                *counts.entry(id).or_default() += 1;
            }
        }
        let total: u64 = counts.values().sum();
        worst = counts
            .into_iter()
            .map(|(id, pixels)| ClassError {
                class: if id == 0 { "(nothing drawn)".into() } else { classes.get(id as usize - 1).cloned().unwrap_or_default() },
                share: pixels as f64 / total.max(1) as f64,
                pixels,
            })
            .collect();
        worst.sort_by_key(|c| std::cmp::Reverse(c.pixels));
        worst.truncate(25);
    }
    (Metrics { width: w as u32, height: h as u32, mae, bad32: bad(32), bad64: bad(64), worst_classes: worst }, mis)
}

/// Heat map of the mismatch: grey copy of the reference with errors in red.
pub fn heat(theirs: &[u8], mis: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(theirs.len());
    for (p, m) in theirs.as_chunks::<3>().0.iter().zip(mis) {
        let g = 160 + ((p[0] as u32 + p[1] as u32 + p[2] as u32) / 3 * 95 / 255) as u8;
        let k = (*m as u32 * 4).min(255) as u8;
        out.extend_from_slice(&[g.max(k), g - (g as u32 * k as u32 / 255) as u8, g - (g as u32 * k as u32 / 255) as u8]);
    }
    out
}

/// Nearest-neighbour enlargement by a whole factor.
pub fn magnify(rgb: &[u8], w: usize, h: usize, k: usize) -> (Vec<u8>, usize, usize) {
    if k <= 1 {
        return (rgb.to_vec(), w, h);
    }
    let mut out = Vec::with_capacity(rgb.len() * k * k);
    for y in 0..h {
        let row: Vec<u8> = (0..w).flat_map(|x| std::iter::repeat_n(&rgb[(y * w + x) * 3..(y * w + x) * 3 + 3], k).flatten().copied()).collect();
        for _ in 0..k {
            out.extend_from_slice(&row);
        }
    }
    (out, w * k, h * k)
}

/// For each class whose name contains `needle`: the most common raster colours
/// where that class is on top, counting only pixels whose four neighbours are
/// the same class (so anti-aliased edges do not blur the answer), beside ours.
pub fn probe(ours: &[u8], theirs: &[u8], ids: &[u8], w: usize, h: usize, classes: &[String], needle: &str) -> Vec<String> {
    use std::collections::BTreeMap;
    let id = |i: usize| (ids[i * 4] as u32) << 16 | (ids[i * 4 + 1] as u32) << 8 | ids[i * 4 + 2] as u32;
    // Per class: colour histograms of the raster and of ours, and the pixel count.
    type Tally = (BTreeMap<[u8; 3], u32>, BTreeMap<[u8; 3], u32>, u32);
    let mut per: BTreeMap<u32, Tally> = BTreeMap::new();
    for y in 1..h.saturating_sub(1) {
        for x in 1..w - 1 {
            let i = y * w + x;
            let c = id(i);
            if c == 0 || !classes[c as usize - 1].contains(needle) || [i - 1, i + 1, i - w, i + w].iter().any(|j| id(*j) != c) {
                continue;
            }
            let e = per.entry(c).or_default();
            *e.0.entry([theirs[i * 3], theirs[i * 3 + 1], theirs[i * 3 + 2]]).or_default() += 1;
            *e.1.entry([ours[i * 3], ours[i * 3 + 1], ours[i * 3 + 2]]).or_default() += 1;
            e.2 += 1;
        }
    }
    let top = |m: &BTreeMap<[u8; 3], u32>, n: u32| {
        let mut v: Vec<_> = m.iter().collect();
        v.sort_by(|a, b| b.1.cmp(a.1));
        v.iter().take(5).map(|(c, k)| format!("({},{},{}) {:.0}%", c[0], c[1], c[2], **k as f64 * 100.0 / n as f64)).collect::<Vec<_>>().join("  ")
    };
    let mut out = Vec::new();
    for (c, (t, o, n)) in &per {
        out.push(format!("probe {} ({n} core px)", classes[*c as usize - 1]));
        out.push(format!("   theirs: {}", top(t, *n)));
        out.push(format!("   ours:   {}", top(o, *n)));
    }
    if out.is_empty() {
        out.push(format!("probe: no core pixels for classes containing `{needle}` (thin lines have none; widen the rule temporarily or magnify the panel)"));
    }
    out
}
