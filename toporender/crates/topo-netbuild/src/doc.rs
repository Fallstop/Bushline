//! DOC's track records laid over LINZ's lines.
//!
//! Where a DOC track runs along a LINZ line, the line takes DOC's name,
//! category and closure. Where it runs alone, its own shape becomes a line,
//! tied to the LINZ lines at the places it leaves and rejoins them.

use crate::edges::Raw;
use crate::segs::{SegIndex, along, cut};
use crate::{Input, Line, Stats};
use anyhow::{Context, Result, bail};
use rayon::prelude::*;
use std::path::Path;
use topo_core::geom::{Pt, line_length, point_at};
use topo_core::proj::to_nztm;
use topo_net::{Class, flag};

/// Metres between the places a DOC line is compared with LINZ's.
const STEP: f64 = 20.0;
/// A DOC line this close to a LINZ line, going the same way, is that line.
const NEAR: f64 = 30.0;
/// Cosine of the widest angle between the two that still counts as the same way.
const SAME_WAY: f64 = 0.64;
/// A stretch of DOC line on its own must be this long to be kept...
const MIN_ALONE: f64 = 60.0;
/// ...or this long where it is the end of the record: a spur to a hut.
const MIN_SPUR: f64 = 25.0;
/// How close DOC's own lines must end to each other to join, as in the app's DOC graph.
const DOC_TOL: f64 = 12.0;

pub struct Track {
    pub name: String,
    /// 1 formed walk, 2 tramping track, 3 route.
    pub category: u8,
    pub closed: bool,
    pub parts: Vec<Vec<Pt>>,
}

/// A place where a DOC track lies on a LINZ line.
pub struct Match {
    line: u32,
    along: f32,
    track: u32,
}

/// One track's result: where it lies on lines, the stretches it runs alone, and the metres matched.
type Found = (Vec<Match>, Vec<(u32, Vec<Pt>)>, f64);

/// Reads Bushline's `doc-tracks.geojson` (see docs/doc-national.md).
pub fn read(path: &Path) -> Result<Vec<Track>> {
    let json: serde_json::Value = serde_json::from_slice(&std::fs::read(path).with_context(|| format!("reading {}", path.display()))?)?;
    let Some(features) = json["features"].as_array() else { bail!("{} has no features", path.display()) };
    let mut out = Vec::new();
    for f in features {
        let p = &f["properties"];
        let first = |key: &str| p["characteristics"][key][0].as_str();
        let category = match first("WEB_CATEGORY_TRACK") {
            Some("Route") => 3,
            Some("Tramping track") | None => 2,
            Some(_) => 1,
        };
        let line = |v: &serde_json::Value| -> Vec<Pt> {
            let mut pts: Vec<Pt> = Vec::new();
            for c in v.as_array().into_iter().flatten() {
                if let (Some(lon), Some(lat)) = (c[0].as_f64(), c[1].as_f64()) {
                    let q = to_nztm(lon, lat);
                    if pts.last().is_none_or(|l| l.dist(q) > 0.0) {
                        pts.push(q);
                    }
                }
            }
            pts
        };
        let g = &f["geometry"];
        let parts: Vec<Vec<Pt>> = match g["type"].as_str() {
            Some("LineString") => vec![line(&g["coordinates"])],
            Some("MultiLineString") => g["coordinates"].as_array().into_iter().flatten().map(line).collect(),
            _ => Vec::new(),
        };
        out.push(Track {
            name: p["name"].as_str().unwrap_or_default().trim().to_string(),
            category,
            closed: matches!(first("USER_STATUS"), Some("CLSD")),
            parts: parts.into_iter().filter(|p| p.len() >= 2).collect(),
        });
    }
    Ok(out)
}

/// Compares every DOC part with the lines, adds the stretches that run alone
/// as new lines, and returns where the rest lie on existing ones.
pub fn conflate(input: &mut Input, index: &SegIndex, tracks: &[Track], stats: &mut Stats) -> Vec<Match> {
    let lines = &input.lines;
    let found: Vec<Found> = tracks
        .par_iter()
        .enumerate()
        .map(|(ti, track)| {
            let (mut matches, mut alone, mut matched) = (Vec::new(), Vec::new(), 0.0);
            for part in &track.parts {
                let len = line_length(part);
                let n = (len / STEP).ceil().max(1.0) as usize;
                let step = len / n as f64;
                // For each sample: the place on a LINZ line it matches, if any.
                let hits: Vec<Option<(u32, f64, Pt)>> = (0..=n)
                    .map(|i| {
                        let (p, dir) = point_at(part, i as f64 * step)?;
                        let (l, s, t, _) = index.nearest(lines, p, NEAR, |l, s| {
                            let pts = &lines[l as usize].pts;
                            let (a, b) = (pts[s as usize], pts[s as usize + 1]);
                            let d = a.dist(b);
                            d > 0.0 && ((b.x - a.x) * dir.x + (b.y - a.y) * dir.y).abs() / d >= SAME_WAY
                        })?;
                        let pts = &lines[l as usize].pts;
                        Some((l, along(pts, s, t), pts[s as usize].lerp(pts[s as usize + 1], t)))
                    })
                    .collect();
                matched += hits.iter().flatten().count() as f64 * step;
                matches.extend(hits.iter().flatten().map(|&(line, along, _)| Match { line, along: along as f32, track: ti as u32 }));
                // Two LINZ lines DOC passes straight between, with a gap LINZ left: bridge it.
                // Only along DOC's own direction: across it, the two lines are the legs of a
                // zigzag, and a bridge would cut the corner.
                for (i, w) in hits.windows(2).enumerate() {
                    if let [Some(a), Some(b)] = w
                        && a.0 != b.0
                        && !touch(&lines[a.0 as usize].pts, &lines[b.0 as usize].pts)
                        && a.2.dist(b.2) > 0.0
                        && point_at(part, (i as f64 + 0.5) * step)
                            .is_some_and(|(_, dir)| ((b.2.x - a.2.x) * dir.x + (b.2.y - a.2.y) * dir.y).abs() / a.2.dist(b.2) >= SAME_WAY)
                    {
                        alone.push((ti as u32, vec![a.2, b.2]));
                    }
                }
                let mut i = 0;
                while i <= n {
                    if hits[i].is_some() {
                        i += 1;
                        continue;
                    }
                    let start = i;
                    while i <= n && hits[i].is_none() {
                        i += 1;
                    }
                    // The run is samples start..i; its neighbours, if any, are on LINZ lines.
                    let (before, after) = (start.checked_sub(1).and_then(|j| hits[j]), hits.get(i).copied().flatten());
                    let (from, to) = (before.map_or(0.0, |_| (start - 1) as f64 * step), after.map_or(len, |_| i as f64 * step));
                    let at_end = start == 0 || i > n;
                    // A short stretch that leaves a line and comes straight back to it is
                    // DOC's line wandering, not a different way; one that lands on another
                    // line, or elsewhere on the same one, is a link LINZ lacks.
                    let wander = matches!((before, after), (Some(a), Some(b)) if a.0 == b.0 && (a.1 - b.1).abs() <= 2.0 * (to - from) + NEAR);
                    if to - from
                        < if at_end {
                            MIN_SPUR
                        } else if wander {
                            MIN_ALONE
                        } else {
                            0.0
                        }
                    {
                        continue;
                    }
                    let mut pts = cut(part, from, to);
                    if pts.len() < 2 {
                        continue;
                    }
                    // Tie the ends to the LINZ line: where a neighbour matched, or
                    // where the record itself ends beside a line, whatever its angle.
                    let tie = |hit: Option<(u32, f64, Pt)>, end: Pt| {
                        hit.map(|h| h.2).or_else(|| {
                            index
                                .nearest(lines, end, NEAR, |_, _| true)
                                .map(|(l, s, t, _)| lines[l as usize].pts[s as usize].lerp(lines[l as usize].pts[s as usize + 1], t))
                        })
                    };
                    if let Some(p) = tie(before, pts[0]) {
                        if before.is_some() { pts[0] = p } else { pts.insert(0, p) }
                    }
                    let last = pts[pts.len() - 1];
                    if let Some(p) = tie(after, last) {
                        if after.is_some() { *pts.last_mut().expect("two points") = p } else { pts.push(p) }
                    }
                    pts.dedup_by(|a, b| a.dist(*b) == 0.0);
                    if pts.len() >= 2 {
                        alone.push((ti as u32, pts));
                    }
                }
            }
            (matches, alone, matched)
        })
        .collect();
    let mut matches = Vec::new();
    for (m, alone, matched) in found {
        matches.extend(m);
        stats.doc_matched_km += matched / 1000.0;
        for (ti, pts) in alone {
            let t = &tracks[ti as usize];
            stats.doc_added_km += line_length(&pts) / 1000.0;
            let name = if t.name.is_empty() { u32::MAX } else { input.name(&t.name) };
            let class = if t.category == 3 { Class::Route } else { Class::FootTrack };
            input.lines.push(Line { pts, class, flags: doc_flags(t), name, tol: DOC_TOL });
        }
    }
    matches.sort_by(|a, b| (a.line, a.along).partial_cmp(&(b.line, b.along)).expect("finite"));
    matches
}

/// Whether two lines meet: an end of one within a metre of the other.
fn touch(a: &[Pt], b: &[Pt]) -> bool {
    let near = |p: Pt, line: &[Pt]| line.windows(2).any(|w| crate::segs::on_segment(p, w[0], w[1]).1 <= 1.0);
    near(a[0], b) || near(a[a.len() - 1], b) || near(b[0], a) || near(b[b.len() - 1], a)
}

fn doc_flags(t: &Track) -> u8 {
    flag::DOC | (t.category << flag::DOC_CATEGORY_SHIFT) | if t.closed { flag::CLOSED } else { 0 }
}

/// Gives each edge cut from a LINZ line (lines below `base`) the DOC track
/// that covers at least half of it. Returns how many edges took one.
pub fn attribute(raw: &mut [Raw], matches: &[Match], tracks: &[Track], base: usize, input: &mut Input) -> usize {
    let mut names: Vec<u32> = vec![u32::MAX - 1; tracks.len()];
    let mut count = 0;
    for r in raw.iter_mut().filter(|r| (r.line as usize) < base) {
        let lo = matches.partition_point(|m| (m.line, f64::from(m.along)) < (r.line, r.from - STEP / 2.0));
        let hi = lo + matches[lo..].partition_point(|m| m.line == r.line && f64::from(m.along) <= r.to + STEP / 2.0);
        let mut seen: Vec<(u32, usize)> = Vec::new();
        for m in &matches[lo..hi] {
            match seen.iter_mut().find(|s| s.0 == m.track) {
                Some(s) => s.1 += 1,
                None => seen.push((m.track, 1)),
            }
        }
        let Some(&(track, n)) = seen.iter().max_by_key(|s| s.1) else { continue };
        if (n as f64) * STEP < 0.5 * (r.to - r.from) {
            continue;
        }
        let t = &tracks[track as usize];
        let is_track = matches!(r.class, Class::FootTrack | Class::Route | Class::CycleTrack);
        // DOC's closure is about the track, vehicle tracks included; a public road it follows stays open.
        r.flags |= doc_flags(t) & if is_track || r.class == Class::VehicleTrack { 0xff } else { !flag::CLOSED };
        // Tracks are known by DOC's name; a road keeps its own if it has one.
        if !t.name.is_empty() && (is_track || r.name == u32::MAX) {
            if names[track as usize] == u32::MAX - 1 {
                names[track as usize] = input.name(&t.name);
            }
            r.name = names[track as usize];
        }
        count += 1;
    }
    count
}
