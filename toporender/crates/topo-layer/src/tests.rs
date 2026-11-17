use crate::compose::Compositor;
use crate::{Camera, Layer, Options, Pack};
use std::sync::Arc;
use std::time::{Duration, Instant};
use topo_core::geom::{BBox, Pt};
use topo_core::{
    ink::InkModel,
    scene::{Item, Paint, Prim, Scene},
    style::{Blend, Rgba},
};
use topo_gpu::Gpu;
use topo_pack::{Grid, codec};
use topo_view::MapView;
use topo_view::mercator::Mercator;

const SIZE: [u32; 2] = [700, 900];
/// Wellington, NZTM: the pack's corner.
const ORIGIN: Pt = Pt { x: 1_748_000.0, y: 5_426_000.0 };
const TILE: f64 = 1000.0;

/// 8 x 8 tiles of 1 km, each with a black block and a bar, so every cell has edges to get wrong.
fn pack() -> Vec<u8> {
    let black = Rgba([0, 0, 0, 255]);
    let mut tiles = Vec::new();
    for ty in 0..8 {
        for tx in 0..8 {
            let o = Pt::new(ORIGIN.x + tx as f64 * TILE, ORIGIN.y + ty as f64 * TILE);
            let rect = |x0: f64, y0: f64, x1: f64, y1: f64| Item {
                z: 0,
                class: 0,
                blend: Blend::Normal,
                bbox: BBox::new(o.x + x0, o.y + y0, o.x + x1, o.y + y1),
                prim: Prim::Fill {
                    polys: vec![vec![vec![Pt::new(o.x + x0, o.y + y0), Pt::new(o.x + x1, o.y + y0), Pt::new(o.x + x1, o.y + y1), Pt::new(o.x + x0, o.y + y1)]]],
                    paint: Paint::Solid(black),
                },
            };
            let scene = Scene {
                metres_per_mm: 50.0,
                classes: vec!["test".into()],
                inks: InkModel::build(&[("black".into(), black)], [black], &[]),
                items: vec![rect(100.0, 150.0, 420.0 + 30.0 * tx as f64, 600.0), rect(600.0, 700.0 + 20.0 * ty as f64, 950.0, 760.0 + 20.0 * ty as f64)],
                ..Scene::default()
            };
            tiles.push(((0u8, tx, ty), codec::encode_tile(&scene, o)));
        }
    }
    let style =
        Scene { metres_per_mm: 50.0, classes: vec!["test".into()], inks: InkModel::build(&[("black".into(), black)], [black], &[]), ..Scene::default() };
    topo_pack::write(Grid { origin: ORIGIN, tile_size: TILE }, &codec::StyleBlock::of(&style, vec![]), &tiles).unwrap()
}

fn merc(lon: f64, lat: f64) -> (f64, f64) {
    let phi = lat.to_radians();
    ((lon + 180.0) / 360.0, (1.0 - (std::f64::consts::FRAC_PI_4 + phi / 2.0).tan().ln() / std::f64::consts::PI) / 2.0)
}

/// A camera centred on the ground point `at`, `world` pixels round the Earth, turned by `bearing` degrees.
fn camera(at: Pt, world: f64, bearing: f64) -> [f64; 6] {
    let (lon, lat) = topo_core::proj::from_nztm(at);
    let (cx, cy) = merc(lon, lat);
    let (s, c) = (-bearing.to_radians()).sin_cos();
    let (a, b, d, e) = (world * c, -world * s, world * s, world * c);
    [a, b, SIZE[0] as f64 / 2.0 - a * cx - b * cy, d, e, SIZE[1] as f64 / 2.0 - d * cx - e * cy]
}

fn target(gpu: &Gpu) -> wgpu::Texture {
    gpu.device.create_texture(&wgpu::TextureDescriptor {
        label: Some("layer test"),
        size: wgpu::Extent3d { width: SIZE[0], height: SIZE[1], depth_or_array_layers: 1 },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: wgpu::TextureFormat::Rgba8Unorm,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    })
}

fn pixels(gpu: &Gpu, texture: &wgpu::Texture) -> Vec<u8> {
    let row = (SIZE[0] * 4).next_multiple_of(256);
    let buffer = gpu.device.create_buffer(&wgpu::BufferDescriptor {
        label: Some("layer test readback"),
        size: (row * SIZE[1]) as u64,
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });
    let mut encoder = gpu.device.create_command_encoder(&Default::default());
    encoder.copy_texture_to_buffer(
        texture.as_image_copy(),
        wgpu::TexelCopyBufferInfo { buffer: &buffer, layout: wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(row), rows_per_image: None } },
        texture.size(),
    );
    gpu.queue.submit([encoder.finish()]);
    let slice = buffer.slice(..);
    slice.map_async(wgpu::MapMode::Read, |_| {});
    gpu.device.poll(wgpu::PollType::wait_indefinitely()).unwrap();
    let data = slice.get_mapped_range().unwrap();
    data.chunks(row as usize).flat_map(|r| r[..SIZE[0] as usize * 4].to_vec()).collect()
}

struct Rig {
    gpu: Gpu,
    layer: Layer,
    compositor: Compositor,
    reference: MapView,
    out: wgpu::Texture,
}

impl Rig {
    fn new() -> Rig {
        let gpu = Gpu::headless().unwrap();
        let bytes = pack();
        let header = Arc::new(topo_pack::read_header(&bytes).unwrap());
        let format = wgpu::TextureFormat::Rgba8Unorm;
        let source = topo_view::memory_source(header.clone(), bytes.clone()).unwrap();
        // A slice this small spreads every cell of the test pack over several frames.
        let opts = Options { tile_bytes: 64 << 20, cell_bytes: 64 << 20, single_sample_upp: 0.0, seal: true, direct: false, slice: 20, ahead: true, urgent: 0 };
        let layer = Layer::new(format, Pack { header: header.clone(), source, max_upp: f64::INFINITY }, opts);
        let mut reference = MapView::with_source(format, header.clone(), topo_view::memory_source(header, bytes).unwrap());
        reference.set_transparent(true);
        let compositor = Compositor::new(&gpu, format);
        let out = target(&gpu);
        Rig { gpu, layer, compositor, reference, out }
    }

    /// One frame of the layer, composed onto a clear target.
    fn frame(&mut self, cam: [f64; 6], moving: bool) -> crate::Frame {
        let frame = self.layer.frame(&self.gpu, &Camera { mercator: cam, size: SIZE, zoom: 14.0, moving });
        let view = self.out.create_view(&Default::default());
        self.compositor.draw(&self.gpu, &self.layer, &frame.quads, &view, SIZE, Some(wgpu::Color::TRANSPARENT));
        frame
    }

    /// Frames at rest until the layer has nothing more to do; returns how many cells that drew.
    fn settle(&mut self, cam: [f64; 6]) -> u32 {
        let deadline = Instant::now() + Duration::from_secs(20);
        let (mut drawn, mut quiet) = (0, 0);
        while quiet < 3 {
            let f = self.frame(cam, false);
            drawn += f.rendered;
            quiet = if f.more || f.rendered > 0 || f.missing > 0 { 0 } else { quiet + 1 };
            assert!(Instant::now() < deadline, "the layer never settled");
            std::thread::sleep(Duration::from_millis(2));
        }
        drawn
    }

    /// The same view drawn directly, every tile in one pass.
    fn direct(&mut self, cam: [f64; 6]) -> Vec<u8> {
        let texture = target(&self.gpu);
        let view = texture.create_view(&Default::default());
        let m = Mercator { a: cam };
        let (area, upp) = m.view(SIZE[0] as f64, SIZE[1] as f64);
        let deadline = Instant::now() + Duration::from_secs(20);
        while self.reference.draw_area(&self.gpu, &view, SIZE, 1.0, area, upp, &|at| m.placement(at)) {
            assert!(Instant::now() < deadline, "the reference never settled");
            std::thread::sleep(Duration::from_millis(2));
        }
        pixels(&self.gpu, &texture)
    }

    /// Pixels of the last composed frame that differ from the direct render by more than `levels`.
    fn differing(&mut self, cam: [f64; 6], levels: u8) -> usize {
        let (got, want) = (pixels(&self.gpu, &self.out), self.direct(cam));
        assert!(want.chunks(4).any(|p| p[3] > 0 && p[0] < 128), "the reference drew nothing");
        got.chunks(4).zip(want.chunks(4)).filter(|(g, w)| g.iter().zip(*w).any(|(a, b)| a.abs_diff(*b) > levels)).count()
    }
}

/// Pixels per turn of the Earth for about 4 m per pixel at Wellington.
const WORLD: f64 = 7.5e6;

#[test]
fn a_map_at_rest_matches_a_direct_render() {
    let mut rig = Rig::new();
    let at = Pt::new(ORIGIN.x + 3_800.0, ORIGIN.y + 4_100.0);
    let cam = camera(at, WORLD, 0.0);
    assert!(rig.settle(cam) >= 2, "a screen is several cells");
    rig.frame(cam, false);
    assert_eq!(rig.differing(cam, 2), 0, "cells at rest are the direct render, texel for pixel");

    // A pan by whole pixels reuses the generation: only the cells that came into view are drawn.
    let mut panned = cam;
    (panned[2], panned[5]) = (cam[2] + 341.0, cam[5] - 607.0);
    let moving = rig.frame(panned, true);
    assert!(moving.rendered <= 1, "a moving frame draws one cell at most");
    assert!(!moving.quads.is_empty(), "cells already drawn stay on screen");
    let drawn = rig.settle(panned);
    rig.frame(panned, false);
    assert_eq!(rig.differing(panned, 2), 0);
    // Six cells show after the pan; the ring round them is drawn ahead while at rest.
    assert!(drawn <= 20, "panning drew {drawn} cells");

    // Turned and zoomed, the view at rest gets a generation of its own.
    let turned = camera(at, WORLD * 1.7, 33.0);
    let stretched = rig.frame(turned, true);
    assert!(!stretched.quads.is_empty(), "the old cells are stretched over the new view while it moves");
    rig.settle(turned);
    rig.frame(turned, false);
    assert_eq!(rig.differing(turned, 2), 0);
}

#[test]
fn zooming_out_keeps_the_screen_covered_and_bounded() {
    let mut rig = Rig::new();
    let at = Pt::new(ORIGIN.x + 4_000.0, ORIGIN.y + 4_000.0);
    rig.settle(camera(at, WORLD * 2.0, 0.0));
    let mut most = 0;
    // The test pack has one level, which draws to about 6 m per pixel: stop short of it.
    for step in 0..30 {
        let cam = camera(at, WORLD * 2.0 * 0.97f64.powi(step), 0.0);
        let f = rig.frame(cam, true);
        assert!(f.rendered <= 1);
        assert!(!f.quads.is_empty(), "step {step} drew nothing");
        most = most.max(f.quads.len());
        std::thread::sleep(Duration::from_millis(3));
    }
    assert!(most <= 40, "{most} quads in one frame");
    let (_, cells) = rig.layer.held();
    assert!(cells <= 64 << 20, "cells hold {cells} bytes");
    let end = camera(at, WORLD * 2.0 * 0.97f64.powi(29), 0.0);
    rig.settle(end);
    rig.frame(end, false);
    assert_eq!(rig.differing(end, 2), 0);
}

#[test]
fn panning_a_turned_map_never_redraws_a_finished_cell() {
    let mut rig = Rig::new();
    let at = Pt::new(ORIGIN.x + 4_000.0, ORIGIN.y + 4_000.0);
    let home = camera(at, WORLD, 276.0);
    rig.settle(home);
    let (mut redrawn, mut drawn) = (0, 0);
    // Out and back, a few times, as a hand drags a map: sixty pixels a frame.
    for step in 0..240 {
        let swing = ((step % 80) as f64 - 40.0).abs() - 20.0;
        let mut cam = home;
        (cam[2], cam[5]) = (home[2] + swing * 30.0, home[5] + swing * 60.0);
        let f = rig.frame(cam, true);
        redrawn += f.redrawn;
        drawn += f.rendered;
        std::thread::sleep(Duration::from_millis(1));
    }
    assert!(drawn > 0, "the pan drew nothing new");
    assert_eq!(redrawn, 0, "{redrawn} of {drawn} cells drawn replaced a finished one");
}
