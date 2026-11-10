//! Scoring against the LINZ rasters: one window (`compare`) or a sample of
//! windows across sheets with an HTML summary (`report`).

use crate::image::{self, Metrics};
use crate::{Session, Target, sheet, view_for};
use anyhow::{Context, Result, anyhow};
use std::collections::BTreeMap;
use std::fmt::Write as _;
use std::path::Path;
use topo_raster::Mode;

pub struct Compared {
    pub edition: String,
    pub window: [u32; 4],
    pub metrics: Metrics,
    ours: Vec<u8>,
    theirs: Vec<u8>,
    ids: Vec<u8>,
    classes: Vec<String>,
}

impl Compared {
    pub fn probe(&self, needle: &str) -> Vec<String> {
        image::probe(&self.ours, &self.theirs, &self.ids, self.window[2] as usize, self.window[3] as usize, &self.classes, needle)
    }
}

/// Render `target`, compare it with the raster and write the images to `out`.
/// `full` also writes the separate images and JSON, not just the panel.
/// `smooth` anti-aliases instead of imitating the rasters' bilevel artwork.
pub fn compare(ses: &mut Session, target: &Target, out: &Path, magnify: usize, full: bool, smooth: bool) -> Result<Compared> {
    let (s, win) = ses.sheet(target)?;
    let view = view_for(&s, win, 1.0, ses.style.metres_per_mm());
    let scene = ses.scene(target, &view)?;
    let ours = image::rgba_to_rgb(&topo_raster::render(&scene, &view, if smooth { Mode::Color } else { Mode::Print }, &ses.fonts));
    let ids = topo_raster::render(&scene, &view, Mode::ClassId, &ses.fonts);
    let theirs = s.read_rgb(win[0], win[1], win[2], win[3])?;
    let (w, h) = (win[2] as usize, win[3] as usize);
    let (metrics, mis) = image::metrics(&ours, &theirs, w, h, Some(&ids), &scene.classes);
    let heat = image::heat(&theirs, &mis);
    std::fs::create_dir_all(out).with_context(|| anyhow!("creating {}", out.display()))?;
    let mut panel = Vec::with_capacity(w * h * 9);
    for row in 0..h {
        for img in [&theirs, &ours, &heat] {
            panel.extend_from_slice(&img[row * w * 3..(row + 1) * w * 3]);
        }
    }
    let (panel, pw, ph) = image::magnify(&panel, w * 3, h, magnify);
    image::write_png(&out.join("panel.png"), pw as u32, ph as u32, &panel, 3)?;
    if full {
        image::write_png(&out.join("ours.png"), win[2], win[3], &ours, 3)?;
        image::write_png(&out.join("theirs.png"), win[2], win[3], &theirs, 3)?;
        image::write_png(&out.join("heat.png"), win[2], win[3], &heat, 3)?;
        image::write_png(&out.join("ids.png"), win[2], win[3], &image::rgba_to_rgb(&ids), 3)?;
        std::fs::write(out.join("classes.json"), serde_json::to_string(&scene.classes)?)?;
        std::fs::write(out.join("metrics.json"), serde_json::to_string_pretty(&metrics)?)?;
    }
    Ok(Compared { edition: s.edition, window: win, metrics, ours, theirs, ids, classes: scene.classes })
}

fn newest_sheets(rasters: &Path, n: usize) -> Result<Vec<String>> {
    let mut all = Vec::new();
    for e in std::fs::read_dir(rasters)? {
        let path = e?.path();
        let Some(name) = path.file_name().map(|n| n.to_string_lossy().into_owned()) else { continue };
        if !name.ends_with(".tif") {
            continue;
        }
        let Some(code) = name.split("_GeoTif").next() else { continue };
        let edition = sheet::Sheet::open(&path)?.edition;
        let year: u32 = edition.split("Published ").nth(1).and_then(|s| s.get(0..4)).and_then(|y| y.parse().ok()).unwrap_or(0);
        all.push((year, code.to_string()));
    }
    // Newest first; codes break ties so the choice is stable.
    all.sort_by(|a, b| b.0.cmp(&a.0).then(a.1.cmp(&b.1)));
    // Spread the picks across the newest year rather than taking neighbours.
    let newest: Vec<String> = all.iter().filter(|(y, _)| *y == all[0].0).map(|(_, c)| c.clone()).collect();
    let step = (newest.len() / n).max(1);
    Ok(newest.into_iter().step_by(step).take(n).collect())
}

pub fn report(ses: &mut Session, sheets: &[String], windows: u32, size: &[u32], out: &Path) -> Result<()> {
    let (w, h) = (size.first().copied().unwrap_or(800), size.get(1).copied().unwrap_or(600));
    let sheets = if sheets.is_empty() { newest_sheets(&ses.rasters, 10)? } else { sheets.to_vec() };
    std::fs::create_dir_all(out)?;
    let mut rows = String::new();
    let mut by_class: BTreeMap<String, u64> = BTreeMap::new();
    let (mut sum_mae, mut sum32, mut sum64, mut n) = (0.0, 0.0, 0.0, 0);
    for code in &sheets {
        let s = sheet::Sheet::open(&sheet::find(&ses.rasters, code)?)?;
        for i in 0..windows {
            // A diagonal walk with a second coordinate on a different period covers the sheet evenly.
            let fx = (i as f64 + 0.5) / windows as f64;
            let fy = ((i as f64 * 0.618_034) % 1.0 * 0.8) + 0.1;
            let x = ((s.width - w) as f64 * fx) as u32;
            let y = ((s.height - h) as f64 * fy) as u32;
            let target = Target { sheet: code.clone(), window: vec![x, y, w, h], layers: Vec::new() };
            let dir = format!("{code}-{i}");
            let c = compare(ses, &target, &out.join(&dir), 1, false, false)?;
            let m = &c.metrics;
            println!("{code} {x},{y}: mae {:.2}  bad>32 {:.2}%  bad>64 {:.2}%", m.mae, m.bad32 * 100.0, m.bad64 * 100.0);
            let worst = m.worst_classes.iter().take(3).map(|c| format!("{} {:.0}%", c.class, c.share * 100.0)).collect::<Vec<_>>().join(", ");
            write!(
                rows,
                "<tr><td>{code}<br><small>{}</small></td><td>{x},{y}</td><td>{:.2}</td><td>{:.2}%</td><td>{:.2}%</td><td><small>{worst}</small></td><td><a href=\"{dir}/panel.png\"><img loading=\"lazy\" src=\"{dir}/panel.png\"></a></td></tr>",
                c.edition,
                m.mae,
                m.bad32 * 100.0,
                m.bad64 * 100.0
            )?;
            m.worst_classes.iter().for_each(|c| *by_class.entry(c.class.clone()).or_default() += c.pixels);
            (sum_mae, sum32, sum64, n) = (sum_mae + m.mae, sum32 + m.bad32, sum64 + m.bad64, n + 1);
        }
    }
    let k = n.max(1) as f64;
    let mut classes: Vec<_> = by_class.into_iter().collect();
    classes.sort_by_key(|c| std::cmp::Reverse(c.1));
    let total: u64 = classes.iter().map(|c| c.1).sum();
    let class_rows: String =
        classes.iter().take(30).map(|(c, px)| format!("<tr><td>{c}</td><td>{:.1}%</td></tr>", *px as f64 * 100.0 / total.max(1) as f64)).collect();
    let html = format!(
        "<!doctype html><meta charset=utf-8><title>Topo50 vector vs raster</title>\
<style>body{{font:14px system-ui,sans-serif;margin:24px;color:#222}}table{{border-collapse:collapse}}td,th{{border-bottom:1px solid #ddd;padding:6px 10px;vertical-align:top;text-align:left}}img{{width:900px;max-width:60vw}}small{{color:#666}}</style>\
<h1>Topo50 vector render against LINZ rasters</h1>\
<p>{n} windows of {w}x{h} px over {} sheets. Mean absolute error <b>{:.2}</b> levels; pixels off by more than 32 levels <b>{:.2}%</b>, more than 64 <b>{:.2}%</b> (best match within one pixel). Each panel is LINZ | ours | error.</p>\
<h2>Where the error is</h2><table><tr><th>Style class on top of the mismatched pixel</th><th>Share</th></tr>{class_rows}</table>\
<h2>Windows</h2><table><tr><th>Sheet</th><th>x,y</th><th>MAE</th><th>&gt;32</th><th>&gt;64</th><th>Worst classes</th><th>Panel</th></tr>{rows}</table>",
        sheets.len(),
        sum_mae / k,
        sum32 / k * 100.0,
        sum64 / k * 100.0
    );
    std::fs::write(out.join("index.html"), html)?;
    println!(
        "\n{n} windows: mae {:.2}  bad>32 {:.2}%  bad>64 {:.2}%  -> {}",
        sum_mae / k,
        sum32 / k * 100.0,
        sum64 / k * 100.0,
        out.join("index.html").display()
    );
    Ok(())
}
