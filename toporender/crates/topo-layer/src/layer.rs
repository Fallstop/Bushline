//! The layer: which pack and generation of cells to show for a camera, which
//! cells to draw this frame, and the quads that put them on screen.

use crate::affine::{self, Affine};
use crate::cells::{Sealer, Textures};
use crate::generation::{ALIGNED, Active, Generation, Side, Slot, cell_range, heads_for, signature, travel, view_box};
use crate::types::{Camera, Frame, Options, Pack, State};
use topo_core::geom::Pt;
use topo_gpu::Gpu;
use topo_view::mercator::{Fit, Mercator};
use web_time::Duration;

/// The overview pack serves below the first zoom, the main pack above the
/// second; between them the pack on show stays, so a pinch across the
/// boundary does not flip back and forth. MapLibre zoom levels.
const OVERVIEW_BELOW: f64 = 11.1;
const MAIN_ABOVE: f64 = 11.4;
/// A moving map keeps its generation until it is drawn this much larger...
const MAGNIFY_MAX: f64 = 2.0;
/// ...or this much smaller, where its cells stop covering the screen quickly.
const MINIFY_MIN: f64 = 0.85;
/// A generation made while zooming out is drawn for a scale this far ahead,
/// so it covers the screen with few cells and lasts about a zoom level.
const AHEAD_OUT: f64 = 0.6;
/// A generation shown over an older one waits this long for missing tiles
/// before it draws cells without them.
const WAIT: Duration = Duration::from_millis(400);
/// Past this many cells on screen a generation is too fine for the view.
const MAX_CELLS: i64 = 48;
/// Frames a pack stays off show before its tiles are dropped (about ten seconds of drawing).
const HIDDEN_FRAMES: u64 = 600;
/// A frame's share of a cell's drawing by default (see `Options::slice`).
/// Measured on a 2018 phone (Adreno 630): a part costs about 4 ms of GPU
/// time plus 10 ms per million, so this leaves a 60 Hz frame half free; a
/// dense cell is about a million, drawn over three frames and composed in a fourth.
const SLICE: u64 = 400_000;
/// A cell blank on screen gets this many times the usual share of a frame: a longer frame shows less than a hole.
const URGENT: u64 = 8;
/// Cells whose ground a generation remembers before it starts again: far more than one view and its ring.
const GROUND_KEPT: usize = 512;
/// Cells are at most about this large; a screen is cut into equal ones.
const CELL_MAX: [f64; 2] = [1200.0, 640.0];

mod access;

pub struct Layer {
    opts: Options,
    main: Side,
    overview: Option<Side>,
    overview_on: bool,
    /// A local-only source may look for another stored level after a miss.
    pub local_levels: bool,
    /// Oldest first; the last is the one being drawn into.
    gens: Vec<Generation>,
    textures: Textures,
    sealer: Option<Sealer>,
    /// The one cell in the middle of being drawn, if any.
    job: Option<Active>,
    frame: u64,
    generations: u64,
    /// Which pack is on show (true: the overview) and for how many frames running.
    hidden: (bool, u64),
    /// Where the view last travelled, in cells of the generation on show per frame; zero at rest.
    heading: [f64; 2],
    last: Option<Affine>,
}

impl Layer {
    pub fn new(format: wgpu::TextureFormat, main: Pack, opts: Options) -> Layer {
        Layer {
            opts,
            main: Side::new(format, main, &opts),
            overview: None,
            overview_on: false,
            local_levels: false,
            gens: Vec::new(),
            textures: Textures::default(),
            sealer: None,
            job: None,
            frame: 0,
            generations: 0,
            hidden: (false, 0),
            heading: [0.0; 2],
            last: None,
        }
    }

    /// The pack for the zoomed-out scales, drawn below `OVERVIEW_BELOW`.
    pub fn set_overview(&mut self, format: wgpu::TextureFormat, pack: Pack) {
        self.overview = Some(Side::new(format, pack, &self.opts));
    }

    fn retire(textures: &mut Textures, frame: u64, generation: Generation) {
        for slot in generation.cells.into_values() {
            if let Slot::Drawn { tex, .. } = slot {
                textures.retire(frame, tex);
            }
        }
    }

    /// One frame: draw what the budget allows and say what to put on screen.
    pub fn frame(&mut self, gpu: &Gpu, cam: &Camera) -> Frame {
        self.frame += 1;
        let frame = self.frame;
        let mut out = Frame::default();
        let (w, h) = (cam.size[0].max(1) as f64, cam.size[1].max(1) as f64);
        let cell = [(w / (w / CELL_MAX[0]).ceil()).ceil() as u32, (h / (h / CELL_MAX[1]).ceil()).ceil() as u32];
        self.textures.settle(frame, cell);
        let merc = Mercator { a: cam.mercator };
        let (screen, upp) = merc.view(w, h);
        self.overview_on = self.overview.is_some() && if self.overview_on { cam.zoom < MAIN_ABOVE } else { cam.zoom < OVERVIEW_BELOW };
        let overview_on = self.overview_on;
        out.overview = overview_on;
        let prev = self.last.replace(cam.mercator);
        // Still only once the host says so and a frame has repeated the camera.
        let still = !cam.moving && prev == Some(cam.mercator);
        out.more = !cam.moving && !still;
        let Layer { main, overview, gens, textures, opts, sealer, job, generations, hidden, heading, .. } = self;
        let side = match overview {
            Some(o) if overview_on => o,
            _ => main,
        };
        if upp > topo_view::widest(&side.header, w, h).min(side.max_upp) || affine::invert(&cam.mercator).is_none() {
            for g in gens.drain(..) {
                Self::retire(textures, frame, g);
            }
            out.state = State::TooWide;
            return out;
        }
        // Output pixels from a generation's.
        let rel = |g: &Generation| affine::compose(&cam.mercator, &affine::invert(&g.g).expect("generations start from a camera"));
        let visible = |g: &Generation| cell_range(view_box(&affine::invert(&rel(g)).expect("cameras invert"), w, h), g.cell);
        let stale = gens.last().is_none_or(|g| {
            let t = rel(g);
            let (s, turn) = (affine::scale(&t), affine::rotation(&t));
            let [x0, y0, x1, y1] = visible(g);
            g.overview != overview_on
                || g.cell != cell
                || (x1 - x0 + 1) * (y1 - y0 + 1) > MAX_CELLS
                || (opts.direct && g.g != cam.mercator)
                || if still { (s - 1.0).abs() > ALIGNED || turn.abs() > ALIGNED } else { !(MINIFY_MIN..=MAGNIFY_MAX).contains(&s) }
        });
        if stale {
            let zooming_out = !still && !opts.direct && gens.last().is_some_and(|g| g.overview == overview_on && affine::scale(&rel(g)) < 1.0);
            let g = if zooming_out { affine::zoom_about(&cam.mercator, AHEAD_OUT, [w / 2.0, h / 2.0]) } else { cam.mercator };
            // One older generation stays on show: the one with more of the view drawn.
            while gens.len() > 1 {
                let drawn = |g: &Generation| {
                    let [x0, y0, x1, y1] = visible(g);
                    g.cells
                        .iter()
                        .filter(|(k, s)| matches!(s, Slot::Drawn { .. }) && (x0..=x1).contains(&(k.0 as i64)) && (y0..=y1).contains(&(k.1 as i64)))
                        .count()
                };
                let worse = if drawn(&gens[0]) > drawn(&gens[1]) { 1 } else { 0 };
                Self::retire(textures, frame, gens.remove(worse));
            }
            *generations += 1;
            gens.push(Generation::new(*generations, g, overview_on, cell));
        }
        let has_older = gens.len() > 1;
        let target = gens.last_mut().expect("just ensured");
        let t = affine::compose(&cam.mercator, &affine::invert(&target.g).expect("generations start from a camera"));
        let range = cell_range(view_box(&affine::invert(&t).expect("cameras invert"), w, h), target.cell);
        let (cw, ch) = (target.cell[0] as f64, target.cell[1] as f64);
        let gen_merc = Mercator { a: target.g };
        // Which way the view is travelling over this generation, and whether it is widening (zooming out).
        let inv = affine::invert(&t).expect("cameras invert");
        let centre = affine::apply(&inv, [w / 2.0, h / 2.0]);
        let before = prev.and_then(|p| affine::invert(&affine::compose(&p, &affine::invert(&target.g)?))).filter(|_| !still);
        let widening = before.is_some_and(|b| affine::scale(&b) > affine::scale(&inv) * 1.002);
        *heading = travel(*heading, still, before.map(|b| affine::apply(&b, [w / 2.0, h / 2.0])), centre, [cw, ch]);
        let heading = *heading;
        // A cell of the ring that the view is heading for: worth drawing before it shows.
        let ahead = |k: &(i32, i32)| opts.ahead && (widening || heads_for(k, range, heading));
        // Tiles are wanted for every cell that shows, whole, and for the cells the view is heading into.
        let grow = |v: f64| if still { 0 } else { v.signum() as i64 * (v.abs() > 1e-4) as i64 };
        let (gx, gy) = if widening { (0, 0) } else { (grow(heading[0]), grow(heading[1])) };
        let pad = widening as i64;
        let reach = [range[0] + gx.min(0) - pad, range[1] + gy.min(0) - pad, range[2] + 1 + gx.max(0) + pad, range[3] + 1 + gy.max(0) + pad];
        let wanted = match target.wanted {
            Some((cells, ground)) if cells == reach => ground,
            _ => {
                let ground = gen_merc.ground_bounds([reach[0] as f64 * cw, reach[1] as f64 * ch, reach[2] as f64 * cw, reach[3] as f64 * ch]);
                target.wanted = Some((reach, ground));
                ground
            }
        };
        let upp_gen = upp * affine::scale(&t);
        let samples = if upp_gen <= opts.single_sample_upp { 1 } else { topo_gpu::renderer::SAMPLES };
        side.map.set_samples(samples);
        side.map.upload_time = if still { topo_view::UPLOAD_TIME_STILL } else { topo_view::UPLOAD_TIME_MOVING };
        // One level for the generation's whole life, chosen for the view and the ring round it:
        // a level that changed as the wanted area grew and shrank would redraw every cell each time.
        let level = *target.level.get_or_insert_with(|| {
            let ringed =
                gen_merc.ground_bounds([(range[0] - 1) as f64 * cw, (range[1] - 1) as f64 * ch, (range[2] + 2) as f64 * cw, (range[3] + 2) as f64 * ch]);
            side.map.choose_level(&ringed, upp_gen)
        });
        side.map.pin_level(Some(level));
        side.map.local_levels = self.local_levels;
        let loading = side.map.update_view(gpu, wanted, screen, upp_gen);
        out.detail = side.map.detail;
        out.more |= side.map.reselect;
        out.missing = side.map.shown_and_missing().1 as u32;

        // Cells on screen, nearest the middle first, then the ring round them: all of it at rest, the part ahead while moving.
        let distance = |k: &(i32, i32)| ((k.0 as f64 + 0.5) * cw - centre[0]).hypot((k.1 as f64 + 0.5) * ch - centre[1]);
        let on_screen = |k: &(i32, i32)| (range[0]..=range[2]).contains(&(k.0 as i64)) && (range[1]..=range[3]).contains(&(k.1 as i64));
        let mut order: Vec<(i32, i32)> = (range[1] - 1..=range[3] + 1).flat_map(|y| (range[0] - 1..=range[2] + 1).map(move |x| (x as i32, y as i32))).collect();
        order.sort_by(|a, b| (!on_screen(a), distance(a)).partial_cmp(&(!on_screen(b), distance(b))).unwrap_or(std::cmp::Ordering::Equal));
        let waited = target.born.elapsed() > WAIT;
        let slice = if opts.slice > 0 { opts.slice } else { SLICE };
        let urgent = if opts.urgent > 0 { opts.urgent } else { URGENT };
        let mut fresh: Vec<(i32, i32)> = Vec::new();
        // Cells waiting for tiles (their arrival brings a frame), and cells waiting only for a later frame's share of the GPU.
        let (mut pending, mut over_budget) = (false, false);
        // First the cell in hand: its next part, or its composition.
        let mut worked = false;
        if let Some(mut active) = job.take() {
            if active.generation != target.id || !order.contains(&active.key) {
                // No longer wanted: its generation went, or the view moved away.
                textures.retire(frame, active.tex);
            } else if active.printed {
                side.map.finish_cell(gpu, active.job, &active.tex.view);
                out.redrawn += target.put(textures, frame, active.key, active.tex, active.sig, active.complete) as u32;
                fresh.push(active.key);
                worked = true;
            } else {
                let before = active.job.slices.done;
                // A blank cell on screen is worth a longer frame; one drawn ahead is not.
                let share = if on_screen(&active.key) { slice * urgent } else { slice };
                match side.map.advance_cell(gpu, &mut active.job, share) {
                    Some(printed) => {
                        out.work += active.job.slices.done - before;
                        active.printed = printed;
                        worked = true;
                        if printed && on_screen(&active.key) {
                            // Blank on screen: composed in the same frame, not the next.
                            side.map.finish_cell(gpu, active.job, &active.tex.view);
                            out.redrawn += target.put(textures, frame, active.key, active.tex, active.sig, active.complete) as u32;
                            fresh.push(active.key);
                        } else {
                            *job = Some(active);
                        }
                    }
                    // A tile it draws was evicted; the cell is started again when wanted.
                    None => textures.retire(frame, active.tex),
                }
            }
        }
        let held: usize = target.cells.values().map(|s| if let Slot::Drawn { tex, .. } = s { tex.bytes() } else { 0 }).sum();
        let mut room = opts.cell_bytes.saturating_sub(held) / (target.cell[0] as usize * target.cell[1] as usize * 4).max(1);
        for key in &order {
            let shows = on_screen(key);
            // The ring is drawn ahead with tiles already here and within the memory budget:
            // all of it at rest, and while moving the cells the view is heading for.
            if !shows && (room == 0 || opts.direct || !(still || ahead(key))) {
                continue;
            }
            if job.as_ref().is_some_and(|a| a.key == *key) {
                over_budget = true;
                continue;
            }
            let cell_cam: Affine = {
                let mut a = target.g;
                a[2] -= key.0 as f64 * cw;
                a[5] -= key.1 as f64 * ch;
                a
            };
            let cell_merc = Mercator { a: cell_cam };
            if target.ground.len() > GROUND_KEPT {
                target.ground.clear();
            }
            let ground = *target.ground.entry(*key).or_insert_with(|| cell_merc.ground_bounds([0.0, 0.0, cw, ch]));
            let (keys, complete) = side.map.region(&ground);
            let sig = signature(&keys);
            let current = match target.cells.get(key) {
                Some(Slot::Empty) => keys.is_empty(),
                // A finished cell is redrawn only for a different finished set of tiles, never for a
                // lesser one: a tile of its evicted and coming back must not undo it.
                Some(Slot::Drawn { sig: s, complete: true, .. }) => !complete || *s == sig,
                // One drawn with tiles missing waits for them all: a redraw per arriving tile would
                // take the GPU from cells that have nothing to show.
                Some(Slot::Drawn { complete: false, .. }) => !complete,
                None => false,
            };
            if current {
                continue;
            }
            // A cell is worth drawing once its tiles are in; without them only
            // when nothing else is on show there, or the wait has been long.
            let ready = complete || (shows && (!has_older || waited) && !keys.is_empty());
            if !ready {
                pending |= shows;
                continue;
            }
            if keys.is_empty() {
                if let Some(Slot::Drawn { tex, .. }) = target.cells.insert(*key, Slot::Empty) {
                    textures.retire(frame, tex);
                }
                continue;
            }
            if !opts.direct && (worked || job.is_some()) {
                over_budget = true;
                break;
            }
            // A cell redrawn (more tiles came) stays on show until its replacement is done.
            room = room.saturating_sub(1);
            let tex = textures.take(gpu, target.cell);
            let fits = &side.fits;
            if fits.borrow().len() > 1024 {
                fits.borrow_mut().clear();
            }
            let place = |at: Pt| cell_merc.apply(fits.borrow_mut().entry([at.x.to_bits(), at.y.to_bits()]).or_insert_with(|| Fit::at(at)));
            if opts.direct {
                side.map.render_keys(gpu, &tex.view, target.cell, &place, &keys);
                out.redrawn += target.put(textures, frame, *key, tex, sig, complete) as u32;
                fresh.push(*key);
                continue;
            }
            let mut active =
                Active { generation: target.id, key: *key, tex, sig, complete, job: side.map.begin_cell(gpu, target.cell, &place, &keys), printed: false };
            worked = true;
            let share = if shows { slice * urgent } else { slice };
            match side.map.advance_cell(gpu, &mut active.job, share) {
                Some(printed) => {
                    out.work += active.job.slices.done;
                    active.printed = printed;
                    // A light cell, or one blank on screen, is printed and composed in the one frame.
                    if printed && (shows || active.job.slices.total <= share / 2) {
                        side.map.finish_cell(gpu, active.job, &active.tex.view);
                        out.redrawn += target.put(textures, frame, *key, active.tex, sig, complete) as u32;
                        fresh.push(*key);
                    } else {
                        *job = Some(active);
                    }
                }
                None => textures.retire(frame, active.tex),
            }
        }
        over_budget |= job.is_some();
        out.rendered = fresh.len() as u32;
        if opts.seal && !fresh.is_empty() {
            let sealer = sealer.get_or_insert_with(|| Sealer::new(gpu));
            let cells =
                target.cells.iter_mut().filter(|(k, _)| fresh.contains(k)).filter_map(|(_, s)| if let Slot::Drawn { tex, .. } = s { Some(tex) } else { None });
            sealer.seal(gpu, cells);
        }
        // Cells beyond the ring round the view go.
        let far: Vec<(i32, i32)> = target.cells.keys().copied().filter(|k| !order.contains(k)).collect();
        for key in far {
            if let Some(Slot::Drawn { tex, .. }) = target.cells.remove(&key) {
                textures.retire(frame, tex);
            }
        }
        // Once the new generation has every cell on screen, the old one goes.
        let covered = order.iter().filter(|k| on_screen(k)).all(|k| target.cells.contains_key(k));
        out.waiting = pending;
        out.generations = *generations;
        // With an older generation still up, its cells cover for the new one's.
        out.blank = if has_older { 0 } else { order.iter().filter(|k| on_screen(k) && !target.cells.contains_key(k)).count() as u32 };
        if covered && has_older {
            let newest = gens.pop().expect("the target");
            for g in gens.drain(..) {
                Self::retire(textures, frame, g);
            }
            gens.push(newest);
        }
        // The new generation below, the old one over it until it goes.
        for g in gens.iter().rev() {
            g.quads(&cam.mercator, [w, h], &mut out.quads);
        }
        let idle = still && !loading && !pending && !over_budget;
        if !loading && !pending && !over_budget && side.map.needs_samples() {
            // Settled: a good moment for the pipelines the next cells want.
            side.map.prepare_samples(gpu);
        }
        // Tiles held back behind visible ones need no frame of their own: the visible ones' arrival brings one.
        let ahead = side.map.uploading() || side.map.patterns_pending();
        // At rest with nothing to draw: ready the pack not on show, a step a frame,
        // so crossing to it mid-pinch does not stop for its pipelines.
        let other = match (overview_on, &mut *overview) {
            (true, _) => Some(&mut *main),
            (false, Some(o)) => Some(o),
            (false, None) => None,
        };
        let mut warmed = false;
        if let Some(o) = other {
            // A pack long off show gives its tiles' memory back; it reloads them from disk if it returns.
            *hidden = if hidden.0 == overview_on { (overview_on, hidden.1 + 1) } else { (overview_on, 0) };
            if hidden.1 == HIDDEN_FRAMES {
                o.map.drop_tiles();
            }
            warmed = idle && o.map.warm(gpu);
        }
        out.more |= over_budget || ahead || warmed;
        out
    }
}
