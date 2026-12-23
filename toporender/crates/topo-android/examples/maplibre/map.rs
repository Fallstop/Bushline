//! The app's part: tiles from pack files, and a camera.

use bushline_topo::harness::{App, Detail, FrameInfo, TileRef};
use std::collections::HashMap;
use std::os::unix::fs::FileExt;
use std::path::Path;
use std::sync::Mutex;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};

pub struct PackFile {
    file: std::fs::File,
    pub head: Vec<u8>,
}

impl PackFile {
    pub fn open(path: &Path) -> anyhow::Result<PackFile> {
        let file = std::fs::File::open(path)?;
        let mut head = vec![0; 12];
        file.read_exact_at(&mut head, 0)?;
        head.resize(topo_pack::header_len(&head)?, 0);
        file.read_exact_at(&mut head, 0)?;
        Ok(PackFile { file, head })
    }
}

/// An app whose network can fail and whose tiles can be spoilt.
#[derive(Default)]
pub struct TestApp {
    /// Packs by the source numbers the layer knows them by.
    pub packs: Mutex<HashMap<i32, std::sync::Arc<PackFile>>>,
    pub refuse: AtomicBool,
    pub spoil: AtomicBool,
    /// One bit of `FLIPPED` is wrong until it has been rejected.
    pub flip: AtomicBool,
    pub served: AtomicU32,
    pub rejected: AtomicU32,
    pub repaint: AtomicBool,
    pub details: Mutex<Vec<Detail>>,
}

/// A tile of Topo50 at level 0, and the byte and bits of it whose damage decodes to an ink there is no plate for.
pub const FLIPPED: ([i32; 2], usize, u8) = ([213, 669], 40, 0x40);

impl App for TestApp {
    fn block(&self, tile: &TileRef) -> Result<Vec<u8>, String> {
        if self.refuse.load(Ordering::Relaxed) {
            return Err("no network".into());
        }
        let pack = self.packs.lock().unwrap().get(&tile.source).cloned().ok_or("no such pack")?;
        let mut block = vec![0; tile.len as usize];
        pack.file.read_exact_at(&mut block, tile.offset).map_err(|e| e.to_string())?;
        if self.spoil.load(Ordering::Relaxed) {
            block.iter_mut().skip(4).for_each(|b| *b ^= 0x5a);
        }
        let (at, byte, bits) = FLIPPED;
        if self.flip.load(Ordering::Relaxed) && tile.level == 0 && [tile.x, tile.y] == at {
            block[byte] ^= bits;
        }
        self.served.fetch_add(1, Ordering::Relaxed);
        Ok(block)
    }

    fn reject(&self, _tile: &TileRef, _block: &[u8]) {
        self.flip.store(false, Ordering::Relaxed);
        self.rejected.fetch_add(1, Ordering::Relaxed);
    }

    fn repaint(&self) {
        self.repaint.store(true, Ordering::Relaxed);
    }

    fn detail(&self, detail: Detail) {
        self.details.lock().unwrap().push(detail);
    }
}

/// Output pixels to one of MapLibre's.
const RATIO: f64 = 2.625;

#[derive(Clone, Copy)]
pub struct Camera {
    pub lon: f64,
    pub lat: f64,
    pub zoom: f64,
    /// Degrees that north is turned by, clockwise on screen.
    pub turn: f64,
}

impl Camera {
    /// The centre in Web Mercator world units.
    fn centre(&self) -> (f64, f64) {
        let y = (std::f64::consts::FRAC_PI_4 + self.lat.to_radians() / 2.0).tan().ln();
        (self.lon / 360.0 + 0.5, 0.5 - y / std::f64::consts::TAU)
    }

    /// World units to pixels of an output of `size`: x = m0 mx + m1 my + m2, and y the same from m3.
    pub fn to_px(self, size: [u32; 2]) -> [f64; 6] {
        let k = 512.0 * 2f64.powf(self.zoom) * RATIO;
        let (sin, cos) = self.turn.to_radians().sin_cos();
        let (x, y) = self.centre();
        let (w, h) = (size[0] as f64 / 2.0, size[1] as f64 / 2.0);
        [k * cos, -k * sin, w - k * (cos * x - sin * y), k * sin, k * cos, h - k * (sin * x + cos * y)]
    }

    /// The frame MapLibre would describe for an output of `size`, drawn turned by `prerotation`.
    pub fn frame(self, size: [u32; 2], prerotation: f32) -> FrameInfo {
        let world = 512.0 * 2f64.powf(self.zoom);
        let m = self.to_px(size);
        let (w, h) = (size[0] as f64, size[1] as f64);
        // Clip space with y up, and all of it times some number, as a perspective matrix has it.
        let s = 1.5;
        let mut p = [0.0; 16];
        (p[0], p[4], p[12]) = (s * m[0] * 2.0 / w / world, s * m[1] * 2.0 / w / world, s * (m[2] * 2.0 / w - 1.0));
        (p[1], p[5], p[13]) = (-s * m[3] * 2.0 / h / world, -s * m[4] * 2.0 / h / world, s * (1.0 - m[5] * 2.0 / h));
        (p[10], p[15]) = (1.0, s);
        FrameInfo {
            projection: p,
            width: w / RATIO,
            height: h / RATIO,
            zoom: self.zoom,
            framebuffer_width: 0,
            framebuffer_height: 0,
            prerotation,
            reserved: 0,
            command_buffer: 0,
            render_pass: 0,
        }
    }
}
