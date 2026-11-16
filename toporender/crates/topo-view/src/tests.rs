use super::*;
use std::time::{Duration, Instant};
use topo_core::{
    ink::InkModel,
    scene::{Item, Paint, Prim, Scene},
    style::{Blend, Rgba},
};
use topo_pack::{Grid, codec};

fn pack() -> Vec<u8> {
    let black = Rgba([0, 0, 0, 255]);
    let scene = Scene {
        metres_per_mm: 50.0,
        classes: vec!["test".into()],
        inks: InkModel::build(&[("black".into(), black)], [black], &[]),
        items: vec![Item {
            z: 0,
            class: 0,
            blend: Blend::Normal,
            bbox: BBox::new(0.0, 0.0, 1000.0, 1000.0),
            prim: Prim::Fill {
                polys: vec![vec![vec![Pt::new(0.0, 0.0), Pt::new(1000.0, 0.0), Pt::new(1000.0, 1000.0), Pt::new(0.0, 1000.0)]]],
                paint: Paint::Solid(black),
            },
        }],
        ..Scene::default()
    };
    let tiles: Vec<_> = (0..20)
        .map(|x| {
            let mut tile = scene.clone();
            if let Prim::Fill { polys, .. } = &mut tile.items[0].prim {
                for point in polys.iter_mut().flatten().flatten() {
                    point.x += x as f64 * 1000.0;
                }
            }
            ((0, x, 0), codec::encode_tile(&tile, Pt::new(x as f64 * 1000.0, 0.0)))
        })
        .collect();
    topo_pack::write(Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 }, &codec::StyleBlock::of(&scene, vec![]), &tiles).unwrap()
}

fn texture(gpu: &Gpu) -> wgpu::Texture {
    gpu.device.create_texture(&wgpu::TextureDescriptor {
        label: Some("loader test"),
        size: wgpu::Extent3d { width: 64, height: 64, depth_or_array_layers: 1 },
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: wgpu::TextureFormat::Rgba8Unorm,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    })
}

fn target(gpu: &Gpu) -> wgpu::TextureView {
    texture(gpu).create_view(&Default::default())
}

fn pixels(gpu: &Gpu, texture: &wgpu::Texture) -> Vec<u8> {
    let buffer = gpu.device.create_buffer(&wgpu::BufferDescriptor {
        label: Some("test readback"),
        size: 64 * 64 * 4,
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });
    let mut encoder = gpu.device.create_command_encoder(&Default::default());
    encoder.copy_texture_to_buffer(
        texture.as_image_copy(),
        wgpu::TexelCopyBufferInfo { buffer: &buffer, layout: wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(256), rows_per_image: None } },
        texture.size(),
    );
    gpu.queue.submit([encoder.finish()]);
    let slice = buffer.slice(..);
    slice.map_async(wgpu::MapMode::Read, |_| {});
    gpu.device.poll(wgpu::PollType::wait_indefinitely()).unwrap();
    slice.get_mapped_range().unwrap().to_vec()
}

fn settle(map: &mut MapView, gpu: &Gpu, target: &wgpu::TextureView) {
    let deadline = Instant::now() + Duration::from_secs(10);
    while map.draw(gpu, target, 64, 64, 1.0) {
        assert!(Instant::now() < deadline, "tile loading never settled");
        std::thread::sleep(Duration::from_millis(1));
    }
    assert!(!map.loader.pending());
    assert!(!map.draw(gpu, target, 64, 64, 1.0), "an idle view must stop requesting frames");
}

#[test]
fn loading_revisits_eviction_failures_and_crowding_settle() {
    let gpu = Gpu::headless().unwrap();
    let target = target(&gpu);
    let mut map = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, pack()).unwrap();
    map.units_per_px = 1.0;
    // Move away before accepting the first result: it must not enter the cache.
    map.center = Pt::new(500.0, 500.0);
    assert!(map.draw(&gpu, &target, 64, 64, 1.0));
    map.center = Pt::new(19_500.0, 500.0);
    settle(&mut map, &gpu, &target);
    assert!(!map.tiles.contains_key(&(0, 0, 0)));
    // Two passes exceed the spare cache and force previously evicted tiles to reload.
    for _ in 0..2 {
        for x in 0..20 {
            map.center = Pt::new(x as f64 * 1000.0 + 500.0, 500.0);
            settle(&mut map, &gpu, &target);
            assert!(map.tiles.contains_key(&(0, x, 0)), "tile {x} stayed blank");
            assert!(map.tiles.len() <= CACHE_SPARE + 1);
            assert!(map.failed.is_empty());
        }
    }
    // Charge a full cache budget to a visible tile without allocating 512 MB.
    map.tiles.retain(|k, _| *k == (0, 19, 0));
    map.tiles.get_mut(&(0, 19, 0)).unwrap().0.bytes = CACHE_BYTES;
    map.center = Pt::new(19_000.0, 500.0);
    settle(&mut map, &gpu, &target);
    assert!(map.crowded.contains(&(0, 18, 0)));
    assert!(!map.failed.contains(&(0, 18, 0)));
    map.center = Pt::new(18_500.0, 500.0);
    settle(&mut map, &gpu, &target);
    assert!(map.tiles.contains_key(&(0, 18, 0)));
    assert!(!map.tiles.contains_key(&(0, 19, 0)), "spare must be evicted to make room");

    let mut bytes = pack();
    let header = topo_pack::read_header(&bytes).unwrap();
    let entry = header.entry(0, 0, 0).unwrap();
    bytes[entry.offset as usize] ^= 0xff;
    let mut bad = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, bytes).unwrap();
    bad.center = Pt::new(500.0, 500.0);
    bad.units_per_px = 1.0;
    settle(&mut bad, &gpu, &target);
    assert_eq!(bad.tile_counts(), (0, 1));
    for _ in 0..10 {
        assert!(!bad.draw(&gpu, &target, 64, 64, 1.0));
    }
}

#[test]
#[ignore = "requires a local pack: TOPO_TEST_PACK=/absolute/path/bp25.tpk"]
fn real_pack_two_flights_have_no_missing_tiles() {
    let bytes = std::fs::read(std::env::var("TOPO_TEST_PACK").expect("TOPO_TEST_PACK")).unwrap();
    let gpu = Gpu::headless().unwrap();
    let mut map = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, bytes.clone()).unwrap();
    let output = texture(&gpu);
    let target = output.create_view(&Default::default());
    let home = map.center;
    for step in 0..=160 {
        let t = step as f64 / 4.0;
        let (sn, cs) = (t * std::f64::consts::TAU / 20.0).sin_cos();
        map.center = Pt::new(home.x + 3000.0 * cs, home.y + 3000.0 * sn);
        map.units_per_px = 6.0 + 4.0 * (t * std::f64::consts::TAU / 13.0).sin();
        // Cover at least the 800x600 viewer's ground extent with a small target.
        map.units_per_px *= 800.0 / 64.0;
        settle(&mut map, &gpu, &target);
        for key in &map.covered {
            if map.entries.contains_key(key) {
                assert!(map.tiles.contains_key(key), "missing tile {key:?} at flight time {t}");
            }
        }
        assert!(map.failed.is_empty());
        assert!(map.crowded.is_empty());
    }
    let style = map.header.style.empty_scene();
    let mut renderer = Renderer::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, &style.inks);
    renderer.set_patterns(&gpu, &style);
    let tiles: Vec<_> = map
        .covered
        .iter()
        .filter_map(|k| map.entries.get(k))
        .map(|entry| {
            let scene = map.header.tile(map.header.slice(&bytes, entry).unwrap()).unwrap();
            let bbox = map.header.grid.at(entry.level).bbox(entry.tx, entry.ty);
            let mesh = topo_gpu::mesh::build(&scene, Pt::new(bbox.min_x, bbox.min_y), Some(bbox)).unwrap();
            renderer.upload(&gpu, &mesh, &scene)
        })
        .collect();
    let half = 32.0 * map.units_per_px;
    let view = View { origin: Pt::new(map.center.x - half, map.center.y + half), units_per_px: map.units_per_px, width: 64, height: 64, scale: 1.0 };
    let direct = topo_gpu::render_rgba(&gpu, &mut renderer, &view, &tiles.iter().collect::<Vec<_>>()).unwrap();
    assert_eq!(pixels(&gpu, &output), direct, "async uploads changed the rendered pixels");
    eprintln!("async MapView pixels exactly match synchronous uploads");
    eprintln!("two simulated 20-second flights: every covered tile uploaded, no failed or crowded tiles");
}

#[test]
fn prepared_tiles_preserve_paper_scale() {
    let bytes = pack();
    let header = Arc::new(topo_pack::read_header(&bytes).unwrap());
    let entry = *header.entry(0, 0, 0).unwrap();
    let mut loader = loader::Loader::new(header, bytes).unwrap();
    assert!(loader.load(vec![((0, 0, 0), entry)]).is_empty());
    let deadline = Instant::now() + Duration::from_secs(10);
    loop {
        let mut ready = loader.load(Vec::new());
        if let Some((key, result)) = ready.pop() {
            assert_eq!(key, (0, 0, 0));
            let tile = result.unwrap();
            assert_eq!(tile.scene.metres_per_mm, 50.0);
            assert!(tile.scene.items.is_empty());
            assert!(!tile.mesh.indices.is_empty());
            assert!(!loader.pending());
            break;
        }
        assert!(Instant::now() < deadline);
        std::thread::sleep(Duration::from_millis(1));
    }
}

#[test]
fn prepared_tiles_survive_the_worker_wire() {
    let bytes = pack();
    let header = topo_pack::read_header(&bytes).unwrap();
    let entry = *header.entry(0, 3, 0).unwrap();
    let mut tile = prepare(&header, header.slice(&bytes, &entry).unwrap(), entry).unwrap();
    tile.scene.rasters.push(topo_core::scene::RasterLayer { origin: Pt::new(1.0, 2.0), pixel: 10.0, width: 2, height: 1, data: vec![7, 9], plate: 3 });
    let back = Prepared::decode(&tile.encode()).unwrap();
    assert_eq!(back.encode(), tile.encode());
    assert_eq!(back.mesh.indices, tile.mesh.indices);
    assert_eq!(back.mesh.origin, tile.mesh.origin);
    assert_eq!(back.scene.metres_per_mm, 50.0);
    assert_eq!(back.scene.rasters[0].data, vec![7, 9]);
}

/// A pack of `keys`, each tile a black square over its whole box.
fn pack_of(keys: &[Key]) -> Vec<u8> {
    let black = Rgba([0, 0, 0, 255]);
    let grid = Grid { origin: Pt::new(0.0, 0.0), tile_size: 1000.0 };
    let scene = |b: BBox| Scene {
        metres_per_mm: 50.0,
        classes: vec!["test".into()],
        inks: InkModel::build(&[("black".into(), black)], [black], &[]),
        items: vec![Item {
            z: 0,
            class: 0,
            blend: Blend::Normal,
            bbox: b,
            prim: Prim::Fill {
                polys: vec![vec![vec![Pt::new(b.min_x, b.min_y), Pt::new(b.max_x, b.min_y), Pt::new(b.max_x, b.max_y), Pt::new(b.min_x, b.max_y)]]],
                paint: Paint::Solid(black),
            },
        }],
        ..Scene::default()
    };
    let tiles: Vec<_> = keys
        .iter()
        .map(|&(level, x, y)| {
            let b = grid.at(level).bbox(x, y);
            ((level, x, y), codec::encode_tile(&scene(b), Pt::new(b.min_x, b.min_y)))
        })
        .collect();
    topo_pack::write(grid, &codec::StyleBlock::of(&scene(BBox::new(0.0, 0.0, 1.0, 1.0)), vec![]), &tiles).unwrap()
}

#[test]
fn a_level_change_needing_more_tiles_than_spare_slots_completes() {
    let gpu = Gpu::headless().unwrap();
    let size = 1024;
    let target = gpu
        .device
        .create_texture(&wgpu::TextureDescriptor {
            label: Some("level test"),
            size: wgpu::Extent3d { width: size, height: size, depth_or_array_layers: 1 },
            mip_level_count: 1,
            sample_count: 1,
            dimension: wgpu::TextureDimension::D2,
            format: wgpu::TextureFormat::Rgba8Unorm,
            usage: wgpu::TextureUsages::RENDER_ATTACHMENT,
            view_formats: &[],
        })
        .create_view(&Default::default());
    let mut keys: Vec<Key> = (0..4).flat_map(|x| (0..4).map(move |y| (0, x, y))).collect();
    keys.push((2, 0, 0));
    let mut map = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, pack_of(&keys)).unwrap();
    let settle = |map: &mut MapView| {
        let deadline = Instant::now() + Duration::from_secs(10);
        while map.draw(&gpu, &target, size, size, 1.0) {
            assert!(Instant::now() < deadline, "tile loading never settled");
            std::thread::sleep(Duration::from_millis(1));
        }
    };
    // The overview tile first, then level 0 over a view that needs more of its
    // tiles than the spare cache holds while the overview is still shown.
    map.center = Pt::new(2000.0, 2000.0);
    map.units_per_px = 3.0;
    settle(&mut map);
    assert_eq!(map.shown, vec![(2, 0, 0)]);
    map.units_per_px = 2.4;
    settle(&mut map);
    assert!(map.shown.len() > CACHE_SPARE, "{:?}", map.shown);
    assert!(map.shown.iter().all(|k| k.0 == 0 && map.tiles.contains_key(k)));
}

#[test]
fn single_sampled_plates_differ_only_on_triangle_edges() {
    let gpu = Gpu::headless().unwrap();
    let output = texture(&gpu);
    let target = output.create_view(&Default::default());
    let mut map = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, pack()).unwrap();
    // The pack's west edge (x = 0) 0.4 of the way across pixel column 20.
    map.units_per_px = 7.3;
    map.center = Pt::new(11.6 * 7.3, 500.0);
    settle(&mut map, &gpu, &target);
    let msaa = pixels(&gpu, &output);
    map.set_samples(1);
    map.draw(&gpu, &target, 64, 64, 1.0);
    assert_eq!(pixels(&gpu, &output), msaa, "until its pipelines are built, frames keep the default");
    assert!(map.needs_samples());
    map.prepare_samples(&gpu);
    assert!(!map.needs_samples());
    map.draw(&gpu, &target, 64, 64, 1.0);
    let single = pixels(&gpu, &output);
    let differing: Vec<usize> = (0..64 * 64).filter(|i| single[i * 4..i * 4 + 4] != msaa[i * 4..i * 4 + 4]).collect();
    assert_eq!(differing.len(), 64, "only the edge column differs");
    assert!(differing.iter().all(|i| i % 64 == 20));
    // Its pixel centres are inside the fill: solid without multisampling, partial with it.
    assert_eq!(&single[20 * 4..20 * 4 + 3], &[0, 0, 0]);
    assert!(msaa[20 * 4] > 0 && msaa[20 * 4] < 255);
}
