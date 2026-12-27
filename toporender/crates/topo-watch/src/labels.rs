//! Names and symbols, kept as data so that the watch draws them upright over a
//! turned map and can tell what was tapped. Each level gets the few that fit.

use crate::grid::NZ;
use anyhow::{Context, Result};
use std::cmp::Ordering;
use std::collections::HashMap;
use std::path::Path;
use topo_core::expr::Value;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::scene::{Feature, FeatureSource, Table};
use topo_gpkg::GpkgSource;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
#[repr(u8)]
pub enum Kind {
    Hut,
    Campsite,
    Peak,
    Saddle,
    Spot,
    Lake,
    Stream,
    Town,
    Ground,
    Waterfall,
    Shelter,
}

#[derive(Clone, Debug)]
pub struct Label {
    pub at: Pt,
    pub kind: Kind,
    pub name: String,
    pub height: Option<i16>,
    /// The place's id in the phone's list, for its card.
    pub id: Option<u32>,
    /// LINZ's type size in millimetres on Topo50: how much the name matters.
    pub size: f64,
    /// What [`landmark`] gives it.
    pub landmark: f64,
}

/// LINZ's codes for the names worth a place on a small map.
fn kind_of(code: &str) -> Option<Kind> {
    Some(match code {
        "HILL" => Kind::Peak,
        "PASS" => Kind::Saddle,
        "LAKE" | "BAY" | "ESTY" => Kind::Lake,
        "STRM" | "WWAY" => Kind::Stream,
        "POPL" | "TOWN" | "USAT" | "METR" | "SBRB" | "LOC" => Kind::Town,
        "RNGE" | "RDGE" | "GLCR" | "GORG" | "FRST" | "FLAT" | "BSN" | "CLIF" | "ISLD" | "PNT" | "PEN" | "BCH" | "CRTR" | "CAVE" => Kind::Ground,
        "FALL" => Kind::Waterfall,
        _ => return None,
    })
}

/// The smallest type size each kind is shown at, by level index. Further out than its last it is not shown.
fn least_size(kind: Kind, level: usize) -> Option<f64> {
    let by_level: &[f64] = match kind {
        Kind::Hut => &[0.0, 0.0, 0.0, 0.0],
        Kind::Campsite | Kind::Shelter => &[0.0, 0.0, 0.0],
        Kind::Peak => &[0.0, 0.0, 4.8, 4.8, 5.5, 6.8, 8.2, 8.2],
        Kind::Lake => &[0.0, 0.0, 4.1, 4.8, 5.5, 6.8, 8.2, 9.5],
        Kind::Ground => &[0.0, 4.1, 4.8, 5.5, 6.8, 8.2, 9.5, 9.5],
        Kind::Saddle => &[0.0, 0.0, 0.0, 4.8],
        Kind::Spot | Kind::Waterfall => &[0.0, 0.0],
        Kind::Stream => &[0.0, 4.8, 5.5, 6.1],
        Kind::Town => &[0.0, 4.1, 4.8, 5.5, 6.1, 6.8, 8.2, 8.2],
    };
    by_level.get(level).copied()
}

/// What a name gains from 256 m a pixel out, where a map is read by its lakes, summits, islands and capes.
fn landmark(code: &str) -> f64 {
    match code {
        "HILL" | "LAKE" | "ISLD" => 1.4,
        "PNT" => 2.8,
        _ => 0.0,
    }
}

/// What to place first: what a walker looks for, then what LINZ prints larger.
fn importance(kind: Kind) -> f64 {
    match kind {
        Kind::Hut => 100.0,
        Kind::Campsite | Kind::Shelter => 60.0,
        Kind::Saddle => 6.4,
        Kind::Peak => 6.0,
        Kind::Town => 5.8,
        Kind::Lake => 5.4,
        Kind::Waterfall => 5.0,
        Kind::Stream => 4.2,
        Kind::Ground => 4.0,
        Kind::Spot => 0.0,
    }
}

const LETTER: f64 = 6.5;
const LINE: f64 = 14.0;

/// The name's size on the watch, which breaks one longer than 12 letters at a slash, or else at the space nearest its middle.
fn text_size(l: &Label) -> (f64, f64) {
    let letters = if l.kind == Kind::Spot { 4 } else { l.name.chars().count() };
    let all = |letter: char| l.name.chars().enumerate().filter(move |(_, c)| *c == letter).map(|(i, _)| i);
    let middle = all('/').next().or_else(|| all(' ').min_by_key(|i| (2 * i).abs_diff(letters)));
    match middle.filter(|_| letters > 12) {
        Some(at) => (at.max(letters - at - 1) as f64 * LETTER, 2.0 * LINE),
        None => (letters as f64 * LETTER, LINE),
    }
}

fn is_stay(kind: Kind) -> bool {
    matches!(kind, Kind::Hut | Kind::Campsite | Kind::Shelter)
}

/// Every label LINZ and the place list offer, unplaced.
pub fn candidates(vectors: &mut GpkgSource, places: Option<&Path>) -> Result<Vec<Label>> {
    let mut heights = Grid::default();
    let relief = vectors.query("topo", "relief_point", NZ)?;
    let (ty, elevation) = (column(&relief, "type")?, column(&relief, "elevation")?);
    for f in &relief.rows {
        let (Some(at), Some(h)) = (point(f), number(f, elevation)) else { continue };
        // LINZ writes an unknown height as 0.
        if text(f, ty) == "height" && h > 0.0 {
            heights.add(at, h as i16);
        }
    }

    let mut out = Vec::new();
    let names = vectors.query("topo", "geographic_name", NZ)?;
    let (name, code, size) = (column(&names, "name")?, column(&names, "desc_code")?, column(&names, "size")?);
    for f in &names.rows {
        let (Some(at), Some(kind)) = (point(f), kind_of(text(f, code))) else { continue };
        let height = if kind == Kind::Peak { heights.near(at, 120.0) } else { None };
        out.push(Label { at, kind, name: quiet(text(f, name)), height, id: None, size: number(f, size).unwrap_or(4.1), landmark: landmark(text(f, code)) });
    }
    match places {
        Some(p) => out.extend(stays(p)?),
        None => {
            let b = vectors.query("topo", "building_point", NZ)?;
            let (subtype, name) = (column(&b, "subtype")?, column(&b, "name")?);
            for f in &b.rows {
                let kind = match text(f, subtype) {
                    "hut" => Kind::Hut,
                    "shelter" => Kind::Shelter,
                    _ => continue,
                };
                if let Some(at) = point(f) {
                    out.push(Label { at, kind, name: text(f, name).to_string(), height: heights.near(at, 60.0), id: None, size: 4.1, landmark: 0.0 });
                }
            }
        }
    }
    for (at, h) in heights.all() {
        out.push(Label { at, kind: Kind::Spot, name: String::new(), height: Some(h), id: None, size: 0.0, landmark: 0.0 });
    }
    Ok(out)
}

/// Huts, campsites and shelters from the phone's own list, so both use the same names and ids.
fn stays(path: &Path) -> Result<Vec<Label>> {
    let file = std::fs::read_to_string(path).with_context(|| format!("reading {}", path.display()))?;
    let json: serde_json::Value = serde_json::from_str(&file)?;
    let rows = json["stays"].as_array().context("places.json has no stays")?;
    rows.iter()
        .map(|r| {
            let n = |i: usize| r[i].as_i64().with_context(|| format!("places.json: column {i} of a stay"));
            let kind = match n(1)? {
                0 => Kind::Hut,
                1 => Kind::Campsite,
                _ => Kind::Shelter,
            };
            let height = i16::try_from(n(4)?).ok().filter(|h| *h >= 0);
            let name = r[5].as_str().context("places.json: a stay with no name")?.to_string();
            Ok(Label { at: Pt::new(n(2)? as f64, n(3)? as f64), kind, name, height, id: Some(n(0)? as u32), size: 4.1, landmark: 0.0 })
        })
        .collect()
}

/// Pixels between two of the same name: with more, no screen has both.
const APART: f64 = 260.0;

/// The labels of one level, spaced so that no two names meet on a map held north up.
pub fn place(all: &[Label], level: usize, metres_per_px: f64) -> Vec<Label> {
    let size = |l: &Label| l.size + if level >= 6 { l.landmark } else { 0.0 };
    let rank = |l: &Label| importance(l.kind) + size(l);
    let mut order: Vec<&Label> = all.iter().filter(|l| least_size(l.kind, level).is_some_and(|s| size(l) >= s)).collect();
    // LINZ sets a large name once on each sheet it is on. Of those the middle one says best what it names.
    let mut middles: HashMap<&str, (Pt, f64)> = HashMap::new();
    for l in &order {
        let (sum, count) = middles.entry(&l.name).or_insert((Pt::new(0.0, 0.0), 0.0));
        (sum.x, sum.y, *count) = (sum.x + l.at.x, sum.y + l.at.y, *count + 1.0);
    }
    // The position settles ties, so a rebuild places the same names.
    let place = |l: &Label| {
        let (sum, count) = if l.name.is_empty() { (l.at, 1.0) } else { middles[l.name.as_str()] };
        let (x, y) = (sum.x / count, sum.y / count);
        [-rank(l), x, y, (l.at.x - x).hypot(l.at.y - y), l.at.x, l.at.y]
    };
    order.sort_by(|a, b| place(a).iter().zip(place(b)).map(|(a, b)| a.total_cmp(&b)).find(|o| o.is_ne()).unwrap_or(Ordering::Equal));
    const CELL: f64 = 128.0;
    type Boxes = HashMap<(i64, i64), Vec<BBox>>;
    let (mut names, mut stays) = (Boxes::new(), Boxes::new());
    let mut said: HashMap<&str, Vec<Pt>> = HashMap::new();
    let mut out = Vec::new();
    for l in order {
        let (w, h) = text_size(l);
        let (x, y) = (l.at.x / metres_per_px, -l.at.y / metres_per_px);
        // Of a town's copies any may be the one in the middle of it, and a village may have the name of its lake.
        let town = l.kind == Kind::Town;
        let twice = !town && !l.name.is_empty() && said.get(l.name.as_str()).is_some_and(|all| all.iter().any(|p| (p.x - x).hypot(p.y - y) < APART));
        if twice && !is_stay(l.kind) {
            continue;
        }
        // Names of the ground want room round them. A stay is on the map whenever its symbol fits:
        // the watch leaves out its name if it must.
        let stay = is_stay(l.kind);
        let room = if stay { 0.0 } else { 14.0 };
        let name = BBox::new(x - w / 2.0 - room, y - 8.0 - room, x + w / 2.0 + room, y + 8.0 + h + room);
        let symbol = BBox::new(x - 5.0, y - 5.0, x + 5.0, y + 5.0);
        let cells: Vec<(i64, i64)> = {
            let c = |v: f64| (v / CELL).floor() as i64;
            (c(name.min_x)..=c(name.max_x)).flat_map(|i| (c(name.min_y)..=c(name.max_y)).map(move |j| (i, j))).collect()
        };
        let meets = |boxes: &Boxes, b: &BBox| cells.iter().any(|c| boxes.get(c).is_some_and(|all| all.iter().any(|o| o.overlaps(b))));
        if if stay { meets(&stays, &symbol) } else { meets(&names, &name) } {
            continue;
        }
        for c in &cells {
            names.entry(*c).or_default().push(name);
            if stay {
                stays.entry(*c).or_default().push(symbol);
            }
        }
        if !town {
            said.entry(&l.name).or_default().push(Pt::new(x, y));
        }
        out.push(l.clone());
    }
    out
}

/// Appends a label as formats.md has it. `x` and `y` are its pixel in the tile.
pub fn write(l: &Label, x: u8, y: u8, out: &mut Vec<u8>) {
    let size = match l.size {
        s if s < 4.5 => 0,
        s if s < 5.2 => 1,
        s if s < 6.5 => 2,
        _ => 3,
    };
    out.extend([x, y, l.kind as u8 | (l.height.is_some() as u8) << 4 | (l.id.is_some() as u8) << 5 | size << 6]);
    if let Some(h) = l.height {
        out.extend(h.to_le_bytes());
    }
    if let Some(id) = l.id {
        out.extend(id.to_le_bytes());
    }
    let end = l.name.char_indices().map(|(i, c)| i + c.len_utf8()).take_while(|e| *e <= 60).last().unwrap_or(0);
    out.push(end as u8);
    out.extend(&l.name.as_bytes()[..end]);
}

/// LINZ sets its largest names in capitals. The watch has its own ways to show size.
fn quiet(name: &str) -> String {
    let words = name.split_whitespace().collect::<Vec<_>>().join(" ").replace(" / ", "/");
    if words.chars().any(char::is_lowercase) {
        return words;
    }
    let mut start = true;
    words
        .chars()
        .flat_map(|c| {
            let out: Vec<char> = if start { vec![c] } else { c.to_lowercase().collect() };
            start = !c.is_alphabetic() && c != '\'' && c != '’';
            out
        })
        .collect()
}

fn column(t: &Table, name: &str) -> Result<usize> {
    t.columns.iter().position(|c| c == name).with_context(|| format!("no column `{name}`"))
}

fn text(f: &Feature, i: usize) -> &str {
    if let Value::Text(s) = &f.values[i] { s } else { "" }
}

fn number(f: &Feature, i: usize) -> Option<f64> {
    if let Value::Num(n) = f.values[i] { Some(n) } else { None }
}

fn point(f: &Feature) -> Option<Pt> {
    if let Geometry::Points(p) = &f.geom { p.first().copied() } else { None }
}

/// Spot heights by kilometre square.
#[derive(Default)]
struct Grid(HashMap<(i64, i64), Vec<(Pt, i16)>>);

impl Grid {
    fn cell(p: Pt) -> (i64, i64) {
        ((p.x / 1000.0).floor() as i64, (p.y / 1000.0).floor() as i64)
    }
    fn add(&mut self, p: Pt, h: i16) {
        self.0.entry(Self::cell(p)).or_default().push((p, h));
    }
    fn near(&self, p: Pt, reach: f64) -> Option<i16> {
        let (cx, cy) = Self::cell(p);
        let cells = (cx - 1..=cx + 1).flat_map(|x| (cy - 1..=cy + 1).map(move |y| (x, y)));
        let far = |q: &Pt| (q.x - p.x).hypot(q.y - p.y);
        let all = cells.filter_map(|c| self.0.get(&c)).flatten().filter(|(q, _)| far(q) <= reach);
        all.min_by(|a, b| far(&a.0).total_cmp(&far(&b.0))).map(|(_, h)| *h)
    }
    fn all(&self) -> impl Iterator<Item = (Pt, i16)> + '_ {
        self.0.values().flatten().copied()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn label(x: f64, y: f64, kind: Kind, name: &str, size: f64) -> Label {
        Label { at: Pt::new(x, y), kind, name: name.into(), height: None, id: None, size, landmark: 0.0 }
    }

    #[test]
    fn capitals_are_lowered_and_macrons_kept() {
        assert_eq!(quiet("KAWEKA RANGE"), "Kaweka Range");
        assert_eq!(quiet("ŌTĀHUHU"), "Ōtāhuhu");
        assert_eq!(quiet("Tasman Bay  /  Te Tai-o-Aorere"), "Tasman Bay/Te Tai-o-Aorere");
    }

    #[test]
    fn a_hut_beats_the_peak_beside_it() {
        let all = [
            label(0.0, 0.0, Kind::Peak, "Mount Somewhere", 6.8),
            label(40.0, 0.0, Kind::Hut, "Somewhere Hut", 4.1),
            label(9000.0, 0.0, Kind::Peak, "Far Peak", 4.8),
        ];
        let names: Vec<String> = place(&all, 1, 8.0).into_iter().map(|l| l.name).collect();
        assert_eq!(names, ["Somewhere Hut", "Far Peak"]);
    }

    #[test]
    fn a_name_is_not_said_twice_on_one_screen() {
        let bay = |x: f64| label(x, 0.0, Kind::Lake, "Bay of Plenty", 9.5);
        assert_eq!(place(&[bay(0.0), bay(128.0 * 200.0), bay(128.0 * 470.0)], 5, 128.0).len(), 2);
        let near = [bay(0.0), bay(128.0 * 100.0), bay(128.0 * 190.0)];
        assert_eq!(place(&near, 5, 128.0).iter().map(|l| l.at.x).collect::<Vec<_>>(), [128.0 * 100.0]);
    }

    #[test]
    fn a_town_keeps_its_name_where_a_copy_or_its_lake_has_it_too() {
        let town = |x: f64| label(x, 0.0, Kind::Town, "Christchurch", 12.2);
        assert_eq!(place(&[town(0.0), town(9200.0)], 4, 64.0).len(), 2);
        let lake = [label(0.0, 5000.0, Kind::Lake, "Lake Tekapo", 8.2), label(0.0, 0.0, Kind::Town, "Lake Tekapo", 6.1)];
        assert_eq!(place(&lake, 3, 32.0).len(), 2);
    }

    #[test]
    fn far_out_a_lake_goes_before_its_bay() {
        let all = [label(0.0, 0.0, Kind::Lake, "Western Bay", 9.0), Label { landmark: landmark("LAKE"), ..label(3000.0, 0.0, Kind::Lake, "Lake Taupo", 8.2) }];
        let first = |level: usize, metres: f64| place(&all, level, metres)[0].name.clone();
        assert_eq!((first(5, 128.0), first(7, 512.0)), ("Western Bay".into(), "Lake Taupo".into()));
    }

    #[test]
    fn a_long_name_breaks_where_the_watch_does() {
        let wide = |name: &str| text_size(&label(0.0, 0.0, Kind::Lake, name, 9.5)).0 / LETTER;
        assert_eq!(wide("Mt Arthur Hut"), 9.0);
        assert_eq!(wide("Stewart Island/Rakiura"), 14.0);
    }

    #[test]
    fn huts_side_by_side_are_both_kept() {
        let all = [label(0.0, 0.0, Kind::Hut, "Routeburn Flats Hut", 4.1), label(160.0, 0.0, Kind::Hut, "Routeburn Falls Hut", 4.1)];
        assert_eq!(place(&all, 2, 16.0).len(), 2);
        assert_eq!(place(&all, 3, 32.0).len(), 1);
    }

    #[test]
    fn a_long_name_is_cut_at_a_character() {
        let mut out = Vec::new();
        write(&label(0.0, 0.0, Kind::Lake, &"ā".repeat(40), 8.2), 3, 4, &mut out);
        assert_eq!(out[..3], [3, 4, 5 | 3 << 6]);
        assert_eq!(out[3], 60);
        assert_eq!(out.len(), 64);
    }
}
