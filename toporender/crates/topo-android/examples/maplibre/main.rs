//! Plays MapLibre to the layer on a desktop, under the Vulkan validation
//! layers where the loader finds them, and checks what it draws and says.
//!
//! `maplibre TOPO50.tpk TOPO250.tpk OUT`, which leaves its pictures in OUT as
//! RGBA rows. With the Blood renderer, TOPO_BLOOD_DIR and LD_LIBRARY_PATH name
//! the folder of `libbushline_topo_blood.so` and features are
//! `--no-default-features --features harness`. The Rust one does not pass
//! whole: it draws with more samples until it has been at rest, so pictures
//! meant to be equal are not, and the layers object to its shaders' version.

mod map;
mod player;

use anyhow::{Context, Result};
use bushline_topo::harness::{Detail, Host, Stats, TestLayer};
use map::{Camera, PackFile, TestApp};
use player::Player;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

const SIZE: [u32; 2] = [1080, 2028];
const TILE_BYTES: u64 = 256 << 20;
const CELL_BYTES: u64 = 128 << 20;
/// Topo50 inland from Nelson, and Topo250 over the same hills.
const NEAR: Camera = Camera { lon: 172.62, lat: -41.45, zoom: 12.6, turn: 0.0 };
const FAR: Camera = Camera { zoom: 9.0, ..NEAR };
/// Over `map::FLIPPED`, south of Cape Campbell.
const SEA: Camera = Camera { lon: 174.30, lat: -41.95, zoom: 13.0, turn: 0.0 };

struct Stage {
    app: Arc<TestApp>,
    player: Player,
    main: Arc<PackFile>,
    overview: Arc<PackFile>,
    out: PathBuf,
    failures: u32,
    next_source: i32,
}

/// One layer on the map, with the sources it was given.
struct Placed {
    layer: TestLayer,
    host: Host,
}

impl Stage {
    fn check(&mut self, what: &str, holds: bool) {
        println!("{} {what}", if holds { "ok  " } else { "FAIL" });
        self.failures += !holds as u32;
    }

    fn source(&mut self, pack: &Arc<PackFile>) -> i32 {
        self.next_source += 1;
        self.app.packs.lock().unwrap().insert(self.next_source, pack.clone());
        self.next_source
    }

    /// A layer with both packs, on the map.
    fn place(&mut self, cache: Option<&Path>) -> Placed {
        let layer = TestLayer::new(self.app.clone(), TILE_BYTES, CELL_BYTES, 2.625, cache.map(Path::to_path_buf));
        self.set_packs(&layer);
        let host = layer.host();
        (host.initialize)(host.user, &self.player.device());
        Placed { layer, host }
    }

    fn set_packs(&mut self, layer: &TestLayer) {
        let (main, overview) = (self.main.clone(), self.overview.clone());
        let (a, b) = (self.source(&main), self.source(&overview));
        assert!(layer.set_pack(0, a, Some(&main.head), f64::INFINITY) && layer.set_pack(1, b, Some(&overview.head), 640.0));
    }

    fn remove(&mut self, placed: Placed) {
        (placed.host.deinitialize)(placed.host.user);
        (placed.host.destroy)(placed.host.user);
    }

    /// Frames of a still camera until nothing asks for another one.
    fn settle(&mut self, hosts: &[&Host], camera: Camera, prerotation: f32) -> Result<()> {
        let [w, h] = self.player.size();
        let size = if prerotation.sin().abs() > 0.5 { [h, w] } else { [w, h] };
        let began = Instant::now();
        let mut quiet = 0;
        while quiet < 40 {
            quiet = if self.app.repaint.swap(false, Ordering::Relaxed) { 0 } else { quiet + 1 };
            self.player.frame(hosts, &camera.frame(size, prerotation))?;
            std::thread::sleep(Duration::from_millis(if quiet > 2 { 4 } else { 0 }));
            anyhow::ensure!(began.elapsed() < Duration::from_secs(60), "the map does not come to rest");
        }
        Ok(())
    }

    fn picture(&mut self, name: &str) -> Result<Vec<u8>> {
        let picture = self.player.picture()?;
        let [w, h] = self.player.size();
        std::fs::write(self.out.join(format!("{name}-{w}x{h}.rgba")), &picture)?;
        Ok(picture)
    }

    /// Pan, zoom and turn as fingers would, `frames` long.
    fn wander(&mut self, placed: &Placed, from: Camera, frames: u32) -> Result<()> {
        placed.layer.set_moving(true);
        for i in 0..frames {
            let t = i as f64 / 60.0;
            let camera = Camera {
                lon: from.lon + 0.06 * (t * 0.9).sin(),
                lat: from.lat + 0.04 * (t * 0.7).sin(),
                zoom: from.zoom + 0.9 * (t * 0.8).sin(),
                turn: 25.0 * (t * 0.5).sin(),
            };
            self.player.frame(&[&placed.host], &camera.frame(self.player.size(), 0.0))?;
            std::thread::sleep(Duration::from_millis(2));
        }
        placed.layer.set_moving(false);
        Ok(())
    }

    fn last_detail(&self) -> Option<Detail> {
        self.app.details.lock().unwrap().last().copied()
    }
}

/// Pixels that differ in some channel by more than `limit`.
fn differing(a: &[u8], b: &[u8], limit: u8) -> usize {
    if a.len() != b.len() {
        return usize::MAX;
    }
    a.as_chunks::<4>().0.iter().zip(b.as_chunks::<4>().0).filter(|(a, b)| a.iter().zip(*b).any(|(a, b)| a.abs_diff(*b) > limit)).count()
}

/// `picture` of `size`, drawn a quarter clockwise, as it was before.
fn turned_back(picture: &[u8], [w, h]: [u32; 2]) -> Vec<u8> {
    let (w, h) = (w as usize, h as usize);
    let mut out = vec![0; picture.len()];
    for y in 0..h {
        for x in 0..w {
            let from = (x * h + (h - 1 - y)) * 4;
            out[(y * w + x) * 4..][..4].copy_from_slice(&picture[from..][..4]);
        }
    }
    out
}

fn drawn(picture: &[u8]) -> usize {
    picture.as_chunks::<4>().0.iter().filter(|p| **p != player::BACKDROP).count()
}

fn run() -> Result<u32> {
    let args: Vec<PathBuf> = std::env::args_os().skip(1).map(PathBuf::from).collect();
    let [main, overview, out] = args.as_slice() else { anyhow::bail!("usage: maplibre TOPO50.tpk TOPO250.tpk OUT") };
    std::fs::create_dir_all(out)?;
    let mut s = Stage {
        app: Arc::default(),
        player: Player::new(SIZE)?,
        main: Arc::new(PackFile::open(main).context("the first pack")?),
        overview: Arc::new(PackFile::open(overview).context("the second pack")?),
        out: out.clone(),
        failures: 0,
        next_source: 100,
    };
    let still = pictures(&mut s)?;
    changes(&mut s, &still)?;
    failures(&mut s, &still)?;
    pipelines(&mut s, &still)?;
    leaving(&mut s, &still)?;
    // The device goes with the player, and the layers say then what is left on it.
    s.player = Player::new(SIZE)?;
    let complaints = player::complaints();
    s.check(&format!("{complaints} validation messages"), complaints == 0);
    #[cfg(not(feature = "rust-renderer"))]
    {
        lost(&mut s, &still)?;
        trap(&mut s, &still)?;
    }
    Ok(s.failures)
}

/// Both packs, a quarter turn of the surface, and another render pass. Answers the Topo50 picture.
fn pictures(s: &mut Stage) -> Result<Vec<u8>> {
    let p = s.place(None);
    s.settle(&[&p.host], NEAR, 0.0)?;
    let near = s.picture("topo50")?;
    let stats = p.layer.stats();
    println!("     NEAR {:?} {stats:?}", NEAR.to_px(SIZE).map(|v| format!("{v:.17e}")));
    s.check("Topo50 covers the screen", drawn(&near) == near.len() / 4 && stats.missing == 0 && !stats.overview);
    s.settle(&[&p.host], FAR, 0.0)?;
    let far = s.picture("topo250")?;
    let stats = p.layer.stats();
    println!("     FAR {:?} {stats:?}", FAR.to_px(SIZE).map(|v| format!("{v:.17e}")));
    s.check("Topo250 shows when zoomed out", drawn(&far) > far.len() / 8 && stats.overview);
    s.settle(&[&p.host], Camera { zoom: 3.0, ..FAR }, 0.0)?;
    s.check("too wide a view draws nothing", drawn(&s.player.picture()?) == 0 && p.layer.stats().too_wide);
    s.settle(&[&p.host], Camera { turn: 33.0, ..NEAR }, 0.0)?;
    s.picture("topo50-turned")?;

    s.player.resize([SIZE[1], SIZE[0]])?;
    s.settle(&[&p.host], NEAR, std::f32::consts::FRAC_PI_2)?;
    let quarter = s.picture("topo50-quarter")?;
    let off = differing(&near, &turned_back(&quarter, SIZE), 1);
    s.check(&format!("a surface turned a quarter shows the same map ({off} pixels differ by more than 1)"), off < 50);
    s.settle(&[&p.host], NEAR, 0.0)?;
    let wide = s.picture("topo50-wide")?;
    s.check("a sideways map covers the screen", drawn(&wide) == wide.len() / 4);
    s.player.resize(SIZE)?;
    s.settle(&[&p.host], NEAR, 0.0)?;
    let again = s.player.picture()?;
    s.check("another render pass shows the same map", differing(&near, &again, 0) == 0);

    s.player.frame(&[&p.host], &NEAR.frame(SIZE, 0.0))?;
    s.wander(&p, NEAR, 600)?;
    let stats: Stats = p.layer.stats();
    println!("     wandering near: worst prepare {:.1} ms, {} cells in {} frames", stats.worst_prepare_ms, stats.cells, stats.frames);
    s.wander(&p, Camera { zoom: 11.2, ..NEAR }, 600)?;
    println!("     wandering between the packs: worst prepare {:.1} ms", p.layer.stats().worst_prepare_ms);
    s.settle(&[&p.host], NEAR, 0.0)?;
    let after = s.player.picture()?;
    s.check("and so does the map after wandering", differing(&near, &after, 0) == 0);
    s.remove(p);
    Ok(near)
}

/// Packs that change while their tiles load, and a layer that leaves the map and returns.
fn changes(s: &mut Stage, still: &[u8]) -> Result<()> {
    let p = s.place(None);
    for round in 0..6 {
        s.wander(&p, NEAR, 5 + 7 * round)?;
        if round % 3 == 2 {
            p.layer.set_pack(0, 0, None, 0.0);
            s.wander(&p, NEAR, 3)?;
            s.check("no main pack draws nothing", drawn(&s.player.picture()?) == 0);
        }
        s.set_packs(&p.layer);
    }
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("packs changed in use show the same map", differing(still, &picture, 0) == 0);

    s.wander(&p, NEAR, 20)?;
    (p.host.deinitialize)(p.host.user);
    s.player.frame(&[&p.host], &NEAR.frame(SIZE, 0.0))?;
    s.check("a released layer draws nothing", drawn(&s.player.picture()?) == 0);
    (p.host.initialize)(p.host.user, &s.player.device());
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("a layer that returns shows the same map", differing(still, &picture, 0) == 0);

    // The next layer comes before the last one has gone, over the same handle.
    let second = p.layer.host();
    (second.initialize)(second.user, &s.player.device());
    s.player.frame(&[&p.host, &second], &NEAR.frame(SIZE, 0.0))?;
    (p.host.deinitialize)(p.host.user);
    (p.host.destroy)(p.host.user);
    (second.initialize)(second.user, &s.player.device());
    drop(p.layer);
    s.settle(&[&second], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("a second host outlives the first and the app's handle", differing(still, &picture, 0) == 0);
    (second.deinitialize)(second.user);
    (second.destroy)(second.user);
    Ok(())
}

/// A network that fails and returns, and tiles that do not decode.
fn failures(s: &mut Stage, still: &[u8]) -> Result<()> {
    s.app.details.lock().unwrap().clear();
    s.app.refuse.store(true, Ordering::Relaxed);
    let p = s.place(None);
    s.settle(&[&p.host], NEAR, 0.0)?;
    s.check("without a network the detail is Missing", s.last_detail() == Some(Detail::Missing));
    s.check("and nothing is drawn or rejected", s.app.rejected.load(Ordering::Relaxed) == 0);
    s.app.refuse.store(false, Ordering::Relaxed);
    p.layer.retry();
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("a retry shows the whole map", differing(still, &picture, 0) == 0 && s.last_detail() == Some(Detail::Normal));

    s.app.spoil.store(true, Ordering::Relaxed);
    s.set_packs(&p.layer);
    s.settle(&[&p.host], NEAR, 0.0)?;
    let rejected = s.app.rejected.load(Ordering::Relaxed);
    s.check(&format!("{rejected} spoilt blocks were rejected"), rejected > 0 && s.last_detail() == Some(Detail::Missing));
    s.app.spoil.store(false, Ordering::Relaxed);
    p.layer.retry();
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("their repair shows the whole map", differing(still, &picture, 0) == 0 && s.last_detail() == Some(Detail::Normal));

    s.app.flip.store(true, Ordering::Relaxed);
    let rejected = s.app.rejected.load(Ordering::Relaxed);
    s.set_packs(&p.layer);
    s.settle(&[&p.host], SEA, 0.0)?;
    s.check("a damaged block that decodes in part is rejected once", s.app.rejected.load(Ordering::Relaxed) == rejected + 1);
    p.layer.retry();
    s.settle(&[&p.host], SEA, 0.0)?;
    s.check("and the layer goes on without a gap", s.last_detail() == Some(Detail::Normal) && !p.layer.stats().failed);
    let head = s.main.head.clone();
    s.check("a pack's half header is refused", !p.layer.set_pack(0, 1, Some(&head[..head.len() / 2]), 0.0));
    s.check("so is no pack at all", !p.layer.set_pack(0, 1, Some(b"nothing of the kind"), 0.0));
    s.remove(p);
    Ok(())
}

/// A bug in the renderer stops its layer and nothing else.
#[cfg(not(feature = "rust-renderer"))]
fn trap(s: &mut Stage, still: &[u8]) -> Result<()> {
    let p = s.place(None);
    s.settle(&[&p.host], NEAR, 0.0)?;
    let before = p.layer.stats();
    p.layer.sabotage();
    for _ in 0..5 {
        s.player.frame(&[&p.host], &NEAR.frame(SIZE, 0.0))?;
    }
    let stats = p.layer.stats();
    s.check("a trap stops the layer", stats.failed && stats.frames == before.frames && s.last_detail() == Some(Detail::Missing));
    s.check("which draws nothing more", drawn(&s.player.picture()?) == 0);
    p.layer.retry();
    s.set_packs(&p.layer);
    s.wander(&p, NEAR, 5)?;
    s.remove(p);
    let p = s.place(None);
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("another layer on the device draws the map", differing(still, &picture, 0) == 0);
    s.remove(p);
    s.player = Player::new(SIZE)?;
    let left = player::complaints();
    s.check(&format!("{left} validation message, on what the trap left on the device"), left <= 1);
    Ok(())
}

/// Compiled pipelines are kept from one launch to the next, in a folder that may not be there.
fn pipelines(s: &mut Stage, still: &[u8]) -> Result<()> {
    let dir = s.out.join("cache");
    let _ = std::fs::remove_dir_all(&dir);
    for launch in 0..3 {
        let began = Instant::now();
        let p = s.place(Some(&dir));
        let opened = began.elapsed();
        s.settle(&[&p.host], NEAR, 0.0)?;
        let picture = s.player.picture()?;
        s.check(&format!("launch {launch} opens in {:.1} ms", opened.as_secs_f64() * 1e3), differing(still, &picture, 0) == 0);
        s.remove(p);
        std::thread::sleep(Duration::from_millis(300));
        let files: Vec<_> = std::fs::read_dir(&dir).into_iter().flatten().filter_map(|f| f.ok()).collect();
        let sizes: Vec<u64> = files.iter().filter_map(|f| Some(f.metadata().ok()?.len())).collect();
        s.check(&format!("pipelines are in one file ({sizes:?} bytes)"), sizes.len() == 1 && sizes[0] > 8);
        if launch == 1 {
            std::fs::write(files[0].path(), vec![7; sizes[0] as usize / 2])?;
        }
    }
    Ok(())
}

/// MapLibre takes its device away, by turns politely and not.
fn leaving(s: &mut Stage, still: &[u8]) -> Result<()> {
    let p = s.place(None);
    s.settle(&[&p.host], NEAR, 0.0)?;
    (p.host.deinitialize)(p.host.user);
    s.player = Player::new(SIZE)?;
    (p.host.initialize)(p.host.user, &s.player.device());
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("another device shows the same map", differing(still, &picture, 0) == 0);
    s.remove(p);
    Ok(())
}

/// A device that goes without a goodbye takes the layer's objects with it, so there is one message for them.
#[cfg(not(feature = "rust-renderer"))]
fn lost(s: &mut Stage, still: &[u8]) -> Result<()> {
    let p = s.place(None);
    s.wander(&p, NEAR, 20)?;
    (p.host.context_lost)(p.host.user);
    s.player.frame(&[&p.host], &NEAR.frame(SIZE, 0.0))?;
    s.check("a layer that lost its device draws nothing", drawn(&s.player.picture()?) == 0);
    s.player = Player::new(SIZE)?;
    let left = player::complaints();
    s.check(&format!("{left} validation message, on what it left on the device"), left <= 1);
    (p.host.initialize)(p.host.user, &s.player.device());
    s.settle(&[&p.host], NEAR, 0.0)?;
    let picture = s.player.picture()?;
    s.check("on the next device it shows the same map", differing(still, &picture, 0) == 0);
    s.remove(p);
    Ok(())
}

fn main() -> Result<()> {
    let failures = run()?;
    println!("{failures} failed");
    std::process::exit((failures > 0) as i32)
}
