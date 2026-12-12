//! Repeated, single-worker measurements on blocks from an existing pack.
//! Exclude I/O, header parsing and GPU setup. See PERFORMANCE.md.
use anyhow::{Context, Result, ensure};
use std::env;
use std::fs::File;
use std::hash::{DefaultHasher, Hasher};
use std::hint::black_box;
use std::io::{Read, Seek, SeekFrom};
use std::time::Instant;
use topo_core::geom::{BBox, Pt};
use topo_gpu::{Gpu, GpuTile, Renderer, View};
use topo_pack::{Entry, Header};
use topo_view::mercator::{Fit, Mercator};
use topo_view::{Prepared, prepare};

fn entry(header: &Header, key: &str) -> Result<Entry> {
    let parts: Vec<_> = key.split('/').collect();
    ensure!(parts.len() == 3, "expected level/column/row");
    header.entry(parts[0].parse()?, parts[1].parse()?, parts[2].parse()?).copied().with_context(|| format!("no tile {key}"))
}

fn median_ms(runs: usize, mut run: impl FnMut() -> Result<()>) -> Result<f64> {
    run()?;
    let mut ms = Vec::with_capacity(runs);
    for _ in 0..runs {
        let start = Instant::now();
        run()?;
        ms.push(start.elapsed().as_secs_f64() * 1e3);
    }
    ms.sort_unstable_by(f64::total_cmp);
    Ok(ms[runs / 2])
}

fn upload(gpu: &Gpu, renderer: &Renderer, tile: Prepared) -> Result<GpuTile> {
    let bytes = tile.bytes();
    let Prepared { mesh, scene, bulk } = tile;
    let uploaded = if let Some(source) = bulk {
        let mut pending = renderer.begin_upload_from(gpu, &mesh, &scene, source);
        while !pending.is_done() {
            pending.advance(gpu, 512 << 10);
        }
        pending.finish()
    } else {
        renderer.upload(gpu, &mesh, &scene)
    };
    ensure!(uploaded.bytes == bytes, "GPU budget disagrees with the upload");
    Ok(uploaded)
}

fn target(gpu: &Gpu, dims: [u32; 2]) -> wgpu::Texture {
    let size = wgpu::Extent3d { width: dims[0], height: dims[1], depth_or_array_layers: 1 };
    gpu.device.create_texture(&wgpu::TextureDescriptor {
        label: Some("cell"),
        size,
        mip_level_count: 1,
        sample_count: 1,
        dimension: wgpu::TextureDimension::D2,
        format: wgpu::TextureFormat::Rgba8Unorm,
        usage: wgpu::TextureUsages::RENDER_ATTACHMENT | wgpu::TextureUsages::COPY_SRC,
        view_formats: &[],
    })
}

fn read_pixels(gpu: &Gpu, output: &wgpu::Texture) -> Result<Vec<u8>> {
    let size = output.size();
    ensure!((size.width * 4).is_multiple_of(wgpu::COPY_BYTES_PER_ROW_ALIGNMENT), "unaligned readback");
    let buffer = gpu.device.create_buffer(&wgpu::BufferDescriptor {
        label: Some("cell readback"),
        size: u64::from(size.width * size.height * 4),
        usage: wgpu::BufferUsages::COPY_DST | wgpu::BufferUsages::MAP_READ,
        mapped_at_creation: false,
    });
    let mut enc = gpu.device.create_command_encoder(&Default::default());
    enc.copy_texture_to_buffer(
        output.as_image_copy(),
        wgpu::TexelCopyBufferInfo {
            buffer: &buffer,
            layout: wgpu::TexelCopyBufferLayout { offset: 0, bytes_per_row: Some(size.width * 4), rows_per_image: None },
        },
        size,
    );
    gpu.queue.submit([enc.finish()]);
    let slice = buffer.slice(..);
    slice.map_async(wgpu::MapMode::Read, |_| {});
    gpu.device.poll(wgpu::PollType::wait_indefinitely())?;
    Ok(slice.get_mapped_range()?.to_vec())
}

fn camera(fit: &Fit, size: [u32; 2], metres: f64, angle: f64) -> Mercator {
    let identity = Mercator { a: [1., 0., 0., 0., 1., 0.] }.apply(fit);
    let (sin, cos) = angle.to_radians().sin_cos();
    let k = size[0] as f64 / (metres * identity.m[0][0].hypot(identity.m[1][0]));
    let mut camera = Mercator { a: [k * cos, -k * sin, 0., k * sin, k * cos, 0.] };
    let px = camera.apply(fit).px;
    camera.a[2] = f64::from(size[0]) / 2.0 - px[0];
    camera.a[5] = f64::from(size[1]) / 2.0 - px[1];
    camera
}

// Four adjacent tiles. Exercise seams, partial cells, rotation, minification
// and both app budgets. A sliced render must match an unrestricted one.
fn stress(file: &mut File, header: &Header, e: Entry, gpu: &Gpu, renderer: &mut Renderer) -> Result<()> {
    const SIZE: [u32; 2] = [512, 320];
    let key = format!("{}/{}/{}", e.level, e.tx, e.ty);
    let grid = header.grid.at(e.level);
    let b = grid.bbox(e.tx, e.ty);
    let mut tiles = Vec::new();
    for x in [e.tx, e.tx + 1] {
        for y in [e.ty, e.ty + 1] {
            let tile = *header.entry(e.level, x, y).context("need four adjacent tiles")?;
            let block = read_block(file, tile)?;
            tiles.push(upload(gpu, renderer, prepare(header, &block, tile)?.into_upload())?);
        }
    }
    let tiles: Vec<_> = tiles.iter().collect();
    let output = target(gpu, SIZE);
    let view = output.create_view(&Default::default());
    let mut frame = 0;
    for samples in [4, 1] {
        renderer.prepare_samples(gpu, samples);
        renderer.samples = samples;
        for (x, y) in [(1.0, 1.0), (0.0, 0.99), (0.5, 0.5), (0.915, 1.265)] {
            let centre = Pt::new(b.min_x + x * b.width(), b.min_y + y * b.width());
            for fraction in [0.03, 0.1, 0.25, 0.55, 1.0, 1.75, 2.7] {
                for angle in [0.0, 15.0, 45.0, -75.0, 170.0] {
                    let camera = camera(&Fit::at(centre), SIZE, b.width() * fraction, angle);
                    let place = |at| camera.placement(at);
                    renderer.render_placed(gpu, SIZE, 1.0, &place, &tiles, &view);
                    let direct = read_pixels(gpu, &output)?;
                    let mut job = renderer.begin_slices(gpu, SIZE, &place, &tiles);
                    let mut slices = 1;
                    let budget = [400_000, 3_200_000][frame % 2];
                    while !renderer.advance_slices(gpu, &mut job, &tiles, budget) {
                        slices += 1;
                    }
                    let work = job.total;
                    ensure!(work == job.done, "slice accounting");
                    renderer.finish_slices(gpu, job, &view);
                    ensure!(direct == read_pixels(gpu, &output)?, "{key} frame {frame} changed pixels");
                    let mut hash = DefaultHasher::new();
                    hash.write(&direct);
                    println!("{key},{frame},{:016x},{work},{slices}", hash.finish());
                    frame += 1;
                }
            }
        }
    }
    Ok(())
}

// A cell of a rotated Mercator view, cached by the Android layer. Count the
// work the host budgets, and time all its submissions through composition.
fn cell(gpu: &Gpu, renderer: &mut Renderer, tile: &GpuTile, bbox: BBox, runs: usize, key: &str) -> Result<()> {
    const SIZE: [u32; 2] = [1088, 576];
    let output = target(gpu, SIZE);
    let target = output.create_view(&Default::default());
    let mid = Pt::new(bbox.min_x + bbox.width() / 2.0, bbox.min_y + bbox.width() / 2.0);
    let fit = Fit::at(mid);
    let budget = env::var("TOPO_BUDGET").map_or(Ok(400_000), |s| s.parse())?;
    for fraction in [1.0, 0.25] {
        let camera = camera(&fit, SIZE, bbox.width() * fraction, 15.0);
        let place = |_| camera.apply(&fit);
        let (mut work, mut slices) = (0, 0);
        let ms = median_ms(runs, || {
            for _ in 0..24 {
                let mut job = renderer.begin_slices(gpu, SIZE, &place, &[tile]);
                work = job.total;
                slices = 1;
                while !renderer.advance_slices(gpu, &mut job, &[tile], budget) {
                    slices += 1;
                }
                ensure!(work == job.done, "slice accounting");
                renderer.finish_slices(gpu, job, &target);
                gpu.device.poll(wgpu::PollType::wait_indefinitely())?;
            }
            Ok(())
        })?;
        println!("{key},{fraction},{work},{slices},{:.4}", ms / 24.0);
        if let Some(dir) = env::var_os("TOPO_DUMP") {
            let path = std::path::Path::new(&dir).join(format!("cell-{}-{fraction}.rgba", key.replace('/', "-")));
            std::fs::write(path, read_pixels(gpu, &output)?)?;
        }
    }
    Ok(())
}

// Compare the *ordered* vertices drawn, including inks and repetitions.
// A shared glyph fill can have a different vertex number. Everything else
// (commands, scale, grid, rasters, strokes, dashes) is hashed as encoded,
// ignoring only the unused dash phase on solid strokes.
fn fingerprint(mut p: Prepared) -> u64 {
    let mut hash = DefaultHasher::new();
    let vertices = std::mem::take(&mut p.mesh.verts);
    for i in std::mem::take(&mut p.mesh.indices) {
        hash.write(bytemuck::bytes_of(&vertices[i as usize]));
    }
    for line in &mut p.mesh.lines {
        if line.style >> 18 == 0 {
            line.dist0 = 0.0;
        }
    }
    hash.write(&p.encode());
    hash.finish()
}

fn inspect(file: &mut File, header: &Header, keys: Vec<String>, sizes: bool) -> Result<()> {
    let entries = if keys.is_empty() { header.tiles.clone() } else { keys.iter().map(|k| entry(header, k)).collect::<Result<_>>()? };
    if sizes {
        println!("key,offset,compressed_bytes,gpu_bytes");
    } else {
        println!("key,hash,gpu_bytes");
    }
    let wires = env::var_os("TOPO_WIRE");
    for e in entries {
        let key = format!("{}/{}/{}", e.level, e.tx, e.ty);
        if sizes {
            let block = read_block(file, e)?;
            let prepared = prepare(header, &block, e).with_context(|| key.clone())?.into_upload();
            println!("{key},{},{},{}", e.offset, e.len, prepared.bytes());
            continue;
        }
        let bytes = if let Some(dir) = &wires {
            std::fs::read(std::path::Path::new(dir).join(format!("{}.bin", key.replace('/', "-"))))?
        } else {
            let block = read_block(file, e)?;
            prepare(header, &block, e).with_context(|| key.clone())?.into_upload().encode()
        };
        let tile = Prepared::decode(&bytes).with_context(|| key.clone())?;
        let payload = bytes.len() - 4 - Prepared::head_len(bytes[..4].try_into()?);
        println!("{key},{:016x},{payload}", fingerprint(tile));
    }
    Ok(())
}

fn read_block(file: &mut File, e: Entry) -> Result<Vec<u8>> {
    ensure!(e.offset.saturating_add(u64::from(e.len)) <= file.metadata()?.len(), "tile outside file");
    let mut block = vec![0; e.len as usize];
    file.seek(SeekFrom::Start(e.offset))?;
    file.read_exact(&mut block)?;
    Ok(block)
}

fn main() -> Result<()> {
    let mut args = env::args().skip(1);
    let mut file = File::open(args.next().context("usage: tile_bench PACK RUNS|verify|sizes|stress LEVEL/X/Y ...")?)?;
    let mode = args.next().context("missing run count")?;
    let mut head = vec![0; topo_pack::PREFIX];
    file.read_exact(&mut head)?;
    let size = topo_pack::header_len(&head)?;
    ensure!(size >= head.len() && size as u64 <= file.metadata()?.len(), "bad header size");
    head.resize(size, 0);
    file.read_exact(&mut head[topo_pack::PREFIX..])?;
    let header = topo_pack::read_header(&head)?;
    if mode == "verify" || mode == "sizes" {
        return inspect(&mut file, &header, args.collect(), mode == "sizes");
    }
    ensure!(args.len() > 0, "supply tile keys");
    let cells = env::var_os("TOPO_CELLS").is_some();
    let mut gpu = if mode == "stress" || cells || env::var_os("TOPO_GPU").is_some() {
        let gpu = Gpu::headless()?;
        let mut renderer = Renderer::new(&gpu, wgpu::TextureFormat::Rgba8Unorm, &header.style.inks);
        renderer.set_patterns(&gpu, &header.style.empty_scene());
        renderer.transparent = true;
        Some((gpu, renderer))
    } else {
        None
    };
    if mode == "stress" {
        let (gpu, renderer) = gpu.as_mut().unwrap();
        println!("key,frame,hash,work,slices");
        for key in args {
            stress(&mut file, &header, entry(&header, &key)?, gpu, renderer)?;
        }
        return Ok(());
    }
    let runs = mode.parse()?;
    ensure!(runs > 0, "supply a positive run count");
    if cells {
        println!("key,fraction,work,slices,cell_ms");
    } else {
        println!("key,offset,compressed_bytes,gpu_bytes,prepare_ms,decode_ms,mesh_ms,full_ms,close_ms");
    }
    for key in args {
        let e = entry(&header, &key)?;
        let block = read_block(&mut file, e)?;
        let bbox = header.grid.at(e.level).bbox(e.tx, e.ty);
        if cells {
            let (gpu, renderer) = gpu.as_mut().unwrap();
            let uploaded = upload(gpu, renderer, prepare(&header, &block, e)?.into_upload())?;
            cell(gpu, renderer, &uploaded, bbox, runs, &key)?;
            continue;
        }
        let origin = Pt::new(bbox.min_x, bbox.min_y);
        let total = median_ms(runs, || {
            black_box(prepare(&header, &block, e)?.into_upload());
            Ok(())
        })?;
        let decode = median_ms(runs, || {
            black_box(header.tile(&block)?);
            Ok(())
        })?;
        let scene = header.tile(&block)?;
        let mesh = median_ms(runs, || {
            black_box(topo_gpu::mesh::build(&scene, origin, Some(bbox))?);
            Ok(())
        })?;
        drop(scene);
        let tile = prepare(&header, &block, e)?.into_upload();
        let bytes = tile.bytes();
        print!("{key},{},{},{bytes},{total:.3},{decode:.3},{mesh:.3}", e.offset, e.len);
        if let Some((gpu, renderer)) = &mut gpu {
            let uploaded = upload(gpu, renderer, tile)?;
            for fraction in [1.0, 0.25] {
                let units_per_px = bbox.width() * fraction / 768.0;
                let inset = (bbox.width() - units_per_px * 768.0) / 2.0;
                let view = View { origin: Pt::new(bbox.min_x + inset, bbox.max_y - inset), units_per_px, width: 768, height: 768, scale: 1.0 };
                let pixels = topo_gpu::render_rgba(gpu, renderer, &view, &[&uploaded])?;
                if let Some(dir) = env::var_os("TOPO_DUMP") {
                    let path = std::path::Path::new(&dir).join(format!("{}-{fraction}.rgba", key.replace('/', "-")));
                    std::fs::write(path, pixels)?;
                }
                let ms = median_ms(runs, || {
                    topo_gpu::time_frames(gpu, renderer, &view, &[&uploaded], 40)?;
                    Ok(())
                })?;
                print!(",{:.4}", ms / 40.0);
            }
        } else {
            print!(",,");
        }
        println!();
    }
    Ok(())
}
