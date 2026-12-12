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
    assert_eq!(bad.visible_failures(), 1);
    bad.failed.insert((0, 18, 0));
    assert_eq!(bad.visible_failures(), 1);
    for _ in 0..10 {
        assert!(!bad.draw(&gpu, &target, 64, 64, 1.0));
    }
    bad.forget_failed();
    assert_eq!(bad.visible_failures(), 0);
    assert_eq!(bad.tile_counts(), (0, 0));
}

#[test]
#[ignore = "requires a local pack: TOPO_TEST_PACK=/absolute/path/bp25.tpk"]
fn real_pack_two_flights_have_no_missing_tiles() {
    let path = std::path::PathBuf::from(std::env::var("TOPO_TEST_PACK").expect("TOPO_TEST_PACK"));
    let (_, file) = topo_pack::PackFile::open(&path).unwrap();
    let gpu = Gpu::headless().unwrap();
    let mut map = MapView::from_file(&gpu, wgpu::TextureFormat::Rgba8Unorm, std::fs::File::open(&path).unwrap()).unwrap();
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
            let scene = map.header.tile(&file.block(entry).unwrap()).unwrap();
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
            assert!(tile.bulk.as_ref().unwrap().len(1) > 0);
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
fn app_downloads_and_prefetch_stop_at_the_same_overview_level() {
    let pack = pack_of(&[(0, 0, 0), (2, 0, 0), (4, 0, 0), (5, 0, 0), (6, 0, 0)]);
    assert_eq!(topo_pack::read_header(&pack).unwrap().top_level(), 6);
    let app = map_header(&pack).unwrap();
    assert_eq!(app.levels, [0, 2, 4]);
    assert_eq!(app.level_for(1e4), 4);
    assert_eq!(app.tiles.len(), 3);
    assert!(app.tiles.iter().all(|entry| entry.level <= 4 && app.slice(&pack, entry).is_ok()));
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

/// Two visible triangles over 65,535 vertices apart, with a long offscreen
/// run between. Includes an odd triangle count, a line and a tint raster.
fn large_tile() -> Prepared {
    use topo_gpu::mesh::{Cmd, CmdKind, LineInst, TileMesh, TriVertex};
    let mut verts = vec![TriVertex { pos: [200, 200], ink: 255 }; 70_003];
    for (i, p) in [[4, 4], [24, 4], [4, 24]].into_iter().enumerate() {
        verts[i].pos = p;
        verts[70_000 + i].pos = p.map(|x| x + 32);
    }
    verts[4].pos = [250, 200];
    verts[5].pos = [200, 250];
    let mut indices = vec![0, 1, 2];
    indices.extend([3, 4, 5].repeat(24_001));
    indices.extend([70_000, 70_001, 70_002]);
    let cmds = vec![
        Cmd { kind: CmdKind::Tris, mode: 0, start: 0, count: indices.len() as u32 },
        Cmd { kind: CmdKind::Lines, mode: 0, start: 0, count: 1 },
        Cmd { kind: CmdKind::Raster(0), mode: 0, start: 0, count: 1 },
    ];
    let lines = vec![LineInst { p0: [2, 32], p1: [62, 32], dist0: 1.0, width: 0.05, style: 255 | (1 << 18) }];
    let mesh = TileMesh { verts, indices, cmds, lines, quant: [1.0, 0.0, 0.0], clip: [0.0, 0.0, 256.0, 256.0], dashes: vec![[0.1; 4]], ..Default::default() };
    let rasters = vec![topo_core::scene::RasterLayer { origin: Pt::new(0.0, 64.0), pixel: 8.0, width: 2, height: 1, data: vec![7, 9], plate: 0 }];
    Prepared { mesh, scene: Scene { metres_per_mm: 50.0, rasters, ..Default::default() }, bulk: None }
}

#[test]
fn compact_worker_wire_round_trips_and_rejects_corrupt_ranges() {
    let tile = large_tile();
    let raw = tile.encode();
    let expected = tile.mesh.indices.len().next_multiple_of(2) * 2;
    let packed = tile.into_upload().into_upload();
    let encoded = packed.encode();
    let head = Prepared::head_len(encoded[..4].try_into().unwrap()) + 4;
    let (metadata, sizes, windows) = Prepared::decode_upload_head(&encoded[4..head]).unwrap();
    assert_eq!(windows.len(), 2);
    assert_eq!(sizes[1], expected);
    assert_eq!(sizes.iter().sum::<usize>(), packed.bytes());
    assert!(metadata.mesh.verts.is_empty() && metadata.scene.rasters[0].data.is_empty());
    assert_eq!(Prepared::decode(&encoded).unwrap().encode(), raw);
    assert!(Prepared::decode(&encoded[..encoded.len() - 1]).is_err());
    assert!(Prepared::decode_upload_head(&encoded[4..head - 1]).is_err());

    let mut corrupt = encoded.clone();
    corrupt[head + sizes[0]..][..2].copy_from_slice(&u16::MAX.to_le_bytes());
    assert!(Prepared::decode(&corrupt).is_err());

    let mut bad = large_tile();
    bad.mesh.cmds[0].count = u32::MAX;
    assert!(Prepared::decode(&bad.into_upload().encode()).is_err());
    let mut bad = large_tile();
    // An isolated wide triangle forces the u32 fallback.
    bad.mesh.indices[1] = 70_000;
    let raw = bad.encode();
    let fallback = bad.into_upload();
    assert!(fallback.bulk.as_ref().unwrap().index_windows().is_empty());
    assert_eq!(raw, fallback.encode());
}

#[test]
fn worker_bounds_are_optional_checked_and_round_trip_both_index_formats() {
    for wide in [false, true] {
        let mut tile = large_tile();
        if wide {
            tile.mesh.indices[1] = 70_000;
        }
        let logical = tile.encode();
        let tile = tile.into_upload();
        let old = tile.encode();
        let old_head = Prepared::head_len(old[..4].try_into().unwrap()) + 4;
        let (_, layout) = Prepared::decode_worker_head(&old[4..old_head]).unwrap();
        assert!(layout.bounds.is_none());
        let buf = tile.worker_parts().concat();
        let end = Prepared::head_len(buf[..4].try_into().unwrap()) + 4;
        let (decoded, layout) = Prepared::decode_worker_head(&buf[4..end]).unwrap();
        assert!(decoded.mesh.verts.is_empty());
        assert_eq!(layout.windows.is_empty(), wide);
        let b = layout.bounds.unwrap();
        let expected = tile.bulk.as_ref().unwrap().bounds().unwrap();
        assert_eq!(b.parts(), expected.parts());
        assert_eq!(&old[old_head..], &buf[end..]);
        assert_eq!(Prepared::decode(&buf).unwrap().encode(), logical);
        assert!(Prepared::decode_worker_head(&buf[4..end - 1]).is_err());
        let mut corrupt = buf[4..end].to_vec();
        let width_at = old_head - 4 + usize::from(wide);
        corrupt[width_at..width_at + 4].copy_from_slice(&f32::NAN.to_le_bytes());
        assert!(Prepared::decode_worker_head(&corrupt).is_err());
    }
}

#[test]
fn sliced_rebased_and_culled_upload_matches_u32_draw() {
    // Emulate a legacy source holding the arrays outside the logical mesh.
    struct Raw(Vec<Vec<u8>>);
    impl topo_gpu::TileBytes for Raw {
        fn len(&self, part: usize) -> usize {
            self.0[part].len()
        }
        fn copy(&self, part: usize, offset: usize, mut dst: wgpu::WriteOnly<'_, [u8]>) {
            let end = offset + dst.len();
            dst.copy_from_slice(&self.0[part][offset..end]);
        }
    }

    let gpu = Gpu::headless().unwrap();
    let header = topo_pack::read_header(&pack()).unwrap();
    let mut renderer = Renderer::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, &header.style.inks);
    let tile = large_tile();
    let raw = Raw(tile.encode_parts().into_iter().skip(1).map(|part| part.into_owned()).collect());
    let mut old = renderer.begin_upload_from(&gpu, &tile.mesh, &tile.scene, Box::new(raw));
    old.advance(&gpu, usize::MAX);
    let wide = old.finish();
    let tile = tile.into_upload();
    let bytes = tile.bytes();
    let mut pending = renderer.begin_upload_from(&gpu, &tile.mesh, &tile.scene, tile.bulk.unwrap());
    let mut written = 0;
    while !pending.is_done() {
        written += pending.advance(&gpu, 77_777);
    }
    let compact = pending.finish();
    assert_eq!(written, bytes);
    assert_eq!(compact.bytes, bytes);
    assert!(wide.bytes > compact.bytes);
    let view = View { origin: Pt::new(0.0, 64.0), units_per_px: 1.0, width: 64, height: 64, scale: 1.0 };
    let output = texture(&gpu);
    for samples in [4, 1] {
        renderer.prepare_samples(&gpu, samples);
        renderer.samples = samples;
        let reference = topo_gpu::render_rgba(&gpu, &mut renderer, &view, &[&wide]).unwrap();
        for (x, y) in [(8, 8), (40, 40)] {
            assert_eq!(reference[4 * ((63 - y) * 64 + x)], 0, "missing triangle at {x}, {y}");
        }
        for scale in [1.0, 0.7] {
            let screen = View { scale, ..view };
            let expected = topo_gpu::render_rgba(&gpu, &mut renderer, &screen, &[&wide]).unwrap();
            let culled = topo_gpu::render_rgba(&gpu, &mut renderer, &screen, &[&compact]).unwrap();
            assert_eq!(expected, culled);
        }
        let mut job = renderer.begin_slices(&gpu, [64, 64], &|at| view.placement(at), &[&compact]);
        assert!(job.total < 5000, "offscreen blocks submitted: {}", job.total);
        while !renderer.advance_slices(&gpu, &mut job, &[&compact], 1) {}
        assert_eq!(job.done, job.total);
        renderer.finish_slices(&gpu, job, &output.create_view(&Default::default()));
        assert_eq!(pixels(&gpu, &output), reference);
    }
}

#[test]
fn file_workers_load_by_range_and_a_short_read_fails_cleanly() {
    use std::io::Seek;
    let path = std::env::temp_dir().join(format!("topo-view-{}-ranges.tpk", std::process::id()));
    let bytes = pack();
    std::fs::write(&path, &bytes).unwrap();
    let (header, file) = topo_pack::PackFile::open(&path).unwrap();
    let e = *header.entry(0, 3, 0).unwrap();
    assert_eq!(file.block(&e).unwrap(), header.slice(&bytes, &e).unwrap());
    assert!(file.block(&Entry { offset: u64::MAX, ..e }).is_err());

    let gpu = Gpu::headless().unwrap();
    let mut handle = std::fs::File::open(&path).unwrap();
    handle.seek(std::io::SeekFrom::Start(e.offset)).unwrap();
    let mut map = MapView::from_file(&gpu, wgpu::TextureFormat::Rgba8Unorm, handle).unwrap();
    let target = target(&gpu);
    map.units_per_px = 1.0;
    map.center = Pt::new(3500.0, 500.0);
    settle(&mut map, &gpu, &target);
    assert!(map.tiles.contains_key(&(0, 3, 0)));
    std::fs::write(&path, &bytes[..topo_pack::PREFIX]).unwrap();
    assert!(file.block(&e).is_err());
    assert!(topo_pack::PackFile::open(&path).is_err());
    std::fs::remove_file(&path).unwrap();
}

#[test]
fn a_visible_upload_can_evict_an_unwanted_partial_upload() {
    // A source is allowed to return the logical mesh. Its u32 CPU indices
    // would put even one tile over this GPU budget.
    struct Immediate(Arc<Header>, Vec<u8>);
    impl TileSource for Immediate {
        fn load(&mut self, requests: Vec<(Key, Entry)>) -> Vec<(Key, Result<Prepared>)> {
            requests.into_iter().map(|(k, e)| (k, prepare(&self.0, self.0.slice(&self.1, &e).unwrap(), e))).collect()
        }
        fn pending(&self) -> bool {
            false
        }
    }
    let bytes = pack();
    let header = Arc::new(topo_pack::read_header(&bytes).unwrap());
    let old = *header.entry(0, 19, 0).unwrap();
    let stale = prepare(&header, header.slice(&bytes, &old).unwrap(), old).unwrap();
    let wide = stale.bytes();
    let gpu = Gpu::headless().unwrap();
    let mut map = MapView::with_source(wgpu::TextureFormat::Rgba8Unorm, header.clone(), Box::new(Immediate(header, bytes)));
    map.load_ahead = false;
    map.center = Pt::new(500.0, 500.0);
    map.units_per_px = 1.0;
    while map.warm(&gpu) {}
    let pending = map.renderer.as_ref().unwrap().begin_upload(&gpu, stale.mesh, stale.scene);
    map.cache_bytes = pending.bytes();
    assert!(map.cache_bytes < wide);
    map.uploading.push(((0, 19, 0), pending, 0));
    settle(&mut map, &gpu, &target(&gpu));
    assert!(map.tiles.contains_key(&(0, 0, 0)));
    assert!(map.failed.is_empty() && map.crowded.is_empty());
    assert!(map.uploading.is_empty());
}

#[test]
fn a_reconnect_retries_only_late_failures() {
    let mut pending = PendingTiles::default();
    let [old, good, new] = [(0, 0, 1), (0, 1, 2), (0, 1, 3)];
    pending.start(old);
    pending.start(good);
    pending.retry_pending();
    pending.retry_pending();
    assert!(pending.contains(&old));
    pending.start(new);
    assert!(pending.finish(&new, false));
    assert!(pending.finish(&good, true));
    assert!(!pending.finish(&old, false));
    assert!(pending.is_empty());
    pending.start(old);
    assert!(pending.finish(&old, false), "a failed retry must not start an endless loop");
}

#[test]
fn offline_draws_a_cached_level_only_after_the_whole_view_fails_then_retries() {
    let gpu = Gpu::headless().unwrap();
    let target = target(&gpu);
    let mut bytes = pack_of(&[(0, 0, 0), (0, 1, 0), (2, 0, 0), (3, 0, 0)]);
    let header = topo_pack::read_header(&bytes).unwrap();
    for level in [0, 2] {
        let entry = header.entry(level, 0, 0).unwrap();
        bytes[entry.offset as usize] ^= 0xff;
    }
    let mut map = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, bytes).unwrap();
    map.pin_level(Some(0));
    map.units_per_px = 1.0;
    map.center = Pt::new(500.0, 500.0);
    settle(&mut map, &gpu, &target);
    assert_eq!(map.detail, Detail::Missing);
    assert!(map.drawn.is_empty());
    map.local_levels = true;
    settle(&mut map, &gpu, &target);
    assert_eq!(map.detail, Detail::Reduced);
    assert_eq!(map.drawn, vec![(3, 0, 0)]);
    // A mixture of good and missing tiles must keep the matching full detail.
    map.center.x = 1_000.0;
    settle(&mut map, &gpu, &target);
    assert_eq!(map.detail, Detail::Partial);
    assert_eq!(map.drawn, vec![(0, 1, 0)]);
    // The previous failure in the prefetch margin must not affect the next screen.
    map.center.x = 1_500.0;
    settle(&mut map, &gpu, &target);
    assert_eq!(map.detail, Detail::Normal);
    assert_eq!(map.drawn, vec![(0, 1, 0)]);
    map.loader = memory_source(map.header.clone(), pack_of(&[(0, 0, 0), (0, 1, 0), (2, 0, 0), (3, 0, 0)])).unwrap();
    map.local_levels = false;
    map.forget_failed();
    map.center.x = 500.0;
    settle(&mut map, &gpu, &target);
    assert_eq!(map.detail, Detail::Normal);
    assert_eq!(map.drawn, vec![(0, 0, 0)]);
}

#[test]
fn offline_does_not_spin_on_all_missing_levels_or_expand_a_wide_view() {
    let gpu = Gpu::headless().unwrap();
    let target = target(&gpu);
    let mut map = MapView::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, pack_of(&[(0, 0, 0), (2, 0, 0), (5, 0, 0)])).unwrap();
    map.local_levels = true;
    map.failed.insert((2, 0, 0));
    let view = BBox::new(100.0, 100.0, 900.0, 900.0);
    assert_eq!(map.local_level(2, &view, &view), 0);
    assert_eq!(map.local_level(2, &view, &BBox::new(-9_000.0, -9_000.0, 9_000.0, 9_000.0)), 2);
    map.failed.insert((0, 0, 0));
    map.pin_level(Some(0));
    map.center = Pt::new(500.0, 500.0);
    map.units_per_px = 1.0;
    settle(&mut map, &gpu, &target);
    assert_eq!(map.detail, Detail::Missing);
    assert!(map.drawn.is_empty());
}
