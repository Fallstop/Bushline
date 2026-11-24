//! `topo`: render Topo50 vectors and compare the result with LINZ's raster sheets.

mod find;
mod image;
mod netcmd;
mod packarea;
mod packbuild;
mod packcmd;
mod relief;
mod report;
mod sheet;

use anyhow::{Context, Result, bail};
use clap::{Args, Parser, Subcommand};
use std::collections::BTreeMap;
use std::path::PathBuf;
use topo_core::build::{Inputs, build_scene};
use topo_core::geom::Pt;
use topo_core::scene::Scene;
use topo_core::style::Style;
use topo_gpkg::GpkgSource;
use topo_raster::{Mode, View};

#[derive(Parser)]
#[command(about = "Topo50 vector renderer and comparison harness")]
struct Cli {
    #[command(flatten)]
    env: Env,
    #[command(subcommand)]
    cmd: Cmd,
}

#[derive(Args, Clone)]
pub(crate) struct Env {
    /// The map series: picks the default style, data, raster sheets and relief.
    #[arg(long, global = true, value_enum, default_value = "topo50")]
    product: Product,
    /// Style directory (merged *.yaml). Default: style/<product>.
    #[arg(long, global = true)]
    style: Option<PathBuf>,
    /// Directory the style's database paths are relative to.
    #[arg(long, global = true, env = "TOPO_DATA")]
    data: Option<PathBuf>,
    /// Directory of the product's LINZ GeoTIFF sheets.
    #[arg(long, global = true, env = "TOPO_RASTERS")]
    rasters: Option<PathBuf>,
    /// Directory of LINZ relief shade TIFFs (<SHEET>_reliefshade.tiff).
    #[arg(long, global = true, env = "TOPO_RELIEF")]
    relief: Option<PathBuf>,
    /// Sub-pixel correction to the sheets' georeferencing, in pixels (east, south).
    /// The GeoTIFF tags put the sheet corner at a pixel centre; the artwork has it at the pixel corner.
    #[arg(long, global = true, value_delimiter = ',', default_value = "0.5,0.5", allow_hyphen_values = true)]
    registration: Vec<f64>,
    /// Directory of font files named by the style.
    #[arg(long, global = true, env = "TOPO_FONTS")]
    fonts: Option<PathBuf>,
    /// Directory of SVG symbols.
    #[arg(long, global = true, env = "TOPO_SYMBOLS")]
    symbols: Option<PathBuf>,
}

#[derive(clap::ValueEnum, Clone, Copy, Debug, PartialEq)]
pub(crate) enum Product {
    Topo50,
    Topo250,
}

impl Product {
    /// Default style directory, then data, raster sheets and relief under the
    /// sources directory.
    fn defaults(self) -> [&'static str; 4] {
        match self {
            Product::Topo50 => ["style/topo50", "topo-vector/work", "topo50", "topo-relief"],
            Product::Topo250 => ["style/topo250", "topo250-vector/work", "topo250", "topo250-relief"],
        }
    }
}

impl Env {
    pub(crate) fn style_dir(&self) -> PathBuf {
        self.style.clone().unwrap_or_else(|| PathBuf::from(self.product.defaults()[0]))
    }
}

#[derive(Args, Clone)]
pub(crate) struct Target {
    /// Sheet code, e.g. BP25.
    #[arg(long)]
    pub(crate) sheet: String,
    /// Window in sheet pixels at 300 dpi: x,y,width,height. Defaults to the whole sheet.
    #[arg(long, value_delimiter = ',', allow_hyphen_values = true)]
    pub(crate) window: Vec<u32>,
    /// Only draw layers whose id starts with one of these prefixes.
    #[arg(long, value_delimiter = ',')]
    pub(crate) layers: Vec<String>,
}

#[derive(Subcommand)]
enum Cmd {
    /// Render a window to a PNG.
    Render {
        #[command(flatten)]
        target: Target,
        /// Output pixels per sheet pixel (2 = 600 dpi).
        #[arg(long, default_value_t = 1.0)]
        zoom: f64,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// List sheet windows containing examples of a feature class, newest editions first.
    Find {
        /// `db.table`, e.g. topo.structure_line.
        #[arg(long)]
        source: String,
        /// Filter expression, e.g. "type = 'ski_lift'".
        #[arg(long = "where")]
        filter: Option<String>,
        #[arg(long, default_value_t = 6)]
        limit: usize,
        /// Window size in pixels: width,height.
        #[arg(long, value_delimiter = ',', default_value = "600,450")]
        size: Vec<u32>,
    },
    /// Render a window on the GPU and compare it with the CPU reference and the LINZ raster.
    Gpu {
        #[command(flatten)]
        target: Target,
        /// Output pixels per sheet pixel.
        #[arg(long, default_value_t = 1.0)]
        zoom: f64,
        /// Draw from this pack's tiles instead of straight from the GeoPackages.
        #[arg(long)]
        pack: Option<PathBuf>,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// Describe a pack: tiles, sizes and what each holds.
    PackInfo {
        pack: PathBuf,
        /// List every item of every tile.
        #[arg(long)]
        detail: bool,
    },
    /// Build a tile pack covering one sheet window or several whole sheets.
    Pack {
        #[command(flatten)]
        target: packarea::PackTarget,
        /// Tile edge in metres.
        #[arg(long, default_value_t = 8000.0)]
        tile_size: f64,
        /// Overview levels to store: level n has tiles 2^n times as wide and
        /// drops what cannot be seen at 2^n times the base scale. Level 1 saves
        /// nothing (the data is already generalised that far), so it is skipped.
        #[arg(long, value_delimiter = ',', default_values_t = [2, 3])]
        levels: Vec<u8>,
        #[arg(short, long)]
        out: PathBuf,
        /// Directory for finished blocks until the pack is assembled; a
        /// rerun resumes from them. Default: the output path with `.work`.
        #[arg(long)]
        work: Option<PathBuf>,
        /// Worker threads. Each holds one tile's scene, a few hundred MB on dense land.
        #[arg(long, default_value_t = std::thread::available_parallelism().map_or(4, |n| n.get()))]
        jobs: usize,
        /// Write a JSON summary of the build here.
        #[arg(long)]
        summary: Option<PathBuf>,
        /// Build every full-detail tile under the rectangle of top-level tiles
        /// the area touches, so every overview tile has all its children
        /// (offshore sea included) instead of paper where the area stops.
        #[arg(long)]
        whole_top_tiles: bool,
    },
    /// Score sample windows of several sheets and write an HTML report.
    Report {
        /// Sheet codes. Default: the ten most recently published sheets.
        #[arg(long, value_delimiter = ',')]
        sheets: Vec<String>,
        /// Sample windows per sheet, spread evenly over it.
        #[arg(long, default_value_t = 6)]
        windows: u32,
        /// Window size in pixels: width,height.
        #[arg(long, value_delimiter = ',', default_value = "800,600")]
        size: Vec<u32>,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// Build the walking network from LINZ roads and tracks and DOC's track records.
    Network {
        /// Bushline's doc-tracks.geojson. Without it the network is LINZ's lines alone.
        #[arg(long)]
        doc: Option<PathBuf>,
        /// Tile edge in metres.
        #[arg(long, default_value_t = 16000.0)]
        tile_size: f64,
        /// Lattice step in metres.
        #[arg(long, default_value_t = 0.5)]
        quantum: f64,
        /// Shape points this close to the simplified line are dropped, metres.
        #[arg(long, default_value_t = 1.0)]
        simplify: f64,
        /// What the header says the data is as of. Default: the DOC snapshot's date, from its directory.
        #[arg(long)]
        stamp: Option<String>,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// Describe a network file, decoding every tile.
    NetInfo { net: PathBuf },
    /// The walking way between two points: "lat,lon" or NZTM "east,north".
    Route {
        #[arg(long)]
        net: PathBuf,
        #[arg(long, allow_hyphen_values = true)]
        from: String,
        #[arg(long, allow_hyphen_values = true)]
        to: String,
        /// Walk lines their source marks closed at no extra cost.
        #[arg(long)]
        closed: bool,
        /// Write the way here as GeoJSON, one feature per kind of line.
        #[arg(long)]
        geojson: Option<PathBuf>,
    },
    /// Render a window and compare it with the LINZ raster.
    Compare {
        #[command(flatten)]
        target: Target,
        /// Output directory for ours/theirs/heat/panel PNGs and metrics.json.
        #[arg(short, long)]
        out: PathBuf,
        /// Enlarge panel.png by this whole factor (nearest neighbour) for close inspection.
        #[arg(long, default_value_t = 1)]
        magnify: usize,
        /// Print the dominant raster colours under style classes whose name contains this text.
        #[arg(long)]
        probe: Option<String>,
        /// Anti-alias our render instead of imitating the rasters' bilevel 600 dpi artwork.
        #[arg(long)]
        smooth: bool,
    },
}

pub(crate) struct Session {
    pub(crate) style: Style,
    pub(crate) source: GpkgSource,
    symbols: PathBuf,
    pub(crate) rasters: PathBuf,
    relief: relief::Relief,
    registration: [f64; 2],
    pub(crate) fonts: BTreeMap<String, Vec<u8>>,
    /// Where the GeoPackages and fonts were read from.
    pub(crate) data: PathBuf,
    pub(crate) font_dir: PathBuf,
    /// What the session was opened with, so worker threads can open their own.
    pub(crate) env: Env,
}

impl Session {
    pub(crate) fn new(env: &Env) -> Result<Session> {
        let home = std::env::var("HOME").unwrap_or_default();
        let sources = PathBuf::from(home).join(".local/share/bushline/sources");
        let [_, data_dir, raster_dir, relief_dir] = env.product.defaults();
        let style = Style::load_dir(&env.style_dir())?;
        let data = env.data.clone().unwrap_or_else(|| sources.join(data_dir));
        let font_dir = env.fonts.clone().unwrap_or_else(|| sources.join("topo-fonts/urw-core35-2.00"));
        let mut fonts = BTreeMap::new();
        for (key, file) in &style.fonts {
            let path = font_dir.join(file);
            fonts.insert(key.clone(), std::fs::read(&path).with_context(|| format!("reading font {}", path.display()))?);
        }
        Ok(Session {
            source: GpkgSource::new(&data, &style.databases),
            data,
            font_dir,
            symbols: env.symbols.clone().unwrap_or_else(|| sources.join("topo-vector/qgis/topographic-qgis/map-series/nztopo50/symbol")),
            rasters: env.rasters.clone().unwrap_or_else(|| sources.join(raster_dir)),
            fonts,
            registration: [env.registration.first().copied().unwrap_or(0.0), env.registration.get(1).copied().unwrap_or(0.0)],
            relief: relief::Relief::new(env.relief.clone().unwrap_or_else(|| sources.join(relief_dir))),
            style,
            env: env.clone(),
        })
    }

    pub(crate) fn sheet(&self, target: &Target) -> Result<(sheet::Sheet, [u32; 4])> {
        let mut s = sheet::Sheet::open(&sheet::find(&self.rasters, &target.sheet)?)?;
        s.origin = Pt::new(s.origin.x + self.registration[0] * s.pixel, s.origin.y - self.registration[1] * s.pixel);
        let win = match target.window.as_slice() {
            [] => [0, 0, s.width, s.height],
            [x, y, w, h] => [*x, *y, *w, *h],
            _ => bail!("--window takes x,y,width,height"),
        };
        Ok((s, win))
    }

    pub(crate) fn scene(&mut self, target: &Target, view: &View) -> Result<Scene> {
        let bbox = view.ground_bbox(self.style.metres_per_mm());
        self.scene_for(target, bbox)
    }

    pub(crate) fn scene_for(&mut self, target: &Target, bbox: topo_core::geom::BBox) -> Result<Scene> {
        let (style, symbols) = (&self.style, &self.symbols);
        let svg = |def: &topo_core::style::SymbolDef| topo_raster::svg::load(style, symbols, def);
        let only = |id: &str| target.layers.iter().any(|p| id.starts_with(p.as_str()));
        let filter: Option<&dyn Fn(&str) -> bool> = if target.layers.is_empty() { None } else { Some(&only) };
        let inputs = Inputs { source: &mut self.source, rasters: &mut self.relief, svg: &svg, fonts: &self.fonts, only: filter };
        build_scene(style, bbox, inputs)
    }
}

pub(crate) fn view_for(s: &sheet::Sheet, win: [u32; 4], zoom: f64, mpm: f64) -> View {
    View {
        origin: Pt::new(s.origin.x + win[0] as f64 * s.pixel, s.origin.y - win[1] as f64 * s.pixel),
        px_per_mm: mpm / s.pixel * zoom,
        width: (win[2] as f64 * zoom).round() as u32,
        height: (win[3] as f64 * zoom).round() as u32,
    }
}

fn main() -> Result<()> {
    let cli = Cli::parse();
    // The network commands need no style, fonts or rasters.
    match &cli.cmd {
        Cmd::Network { doc, tile_size, quantum, simplify, stamp, out } => {
            let home = std::env::var("HOME").unwrap_or_default();
            let data = cli.env.data.clone().unwrap_or_else(|| PathBuf::from(home).join(".local/share/bushline/sources").join(cli.env.product.defaults()[1]));
            return netcmd::build(&netcmd::Build {
                data,
                doc: doc.clone(),
                tile: *tile_size,
                quantum: *quantum,
                simplify: *simplify,
                stamp: stamp.clone(),
                out: out.clone(),
            });
        }
        Cmd::NetInfo { net } => return netcmd::info(net),
        Cmd::Route { net, from, to, closed, geojson } => return netcmd::route(net, from, to, *closed, geojson.as_deref()),
        _ => {}
    }
    let mut ses = Session::new(&cli.env)?;
    let mpm = ses.style.metres_per_mm();
    match &cli.cmd {
        Cmd::Render { target, zoom, out } => {
            let (s, win) = ses.sheet(target)?;
            let view = view_for(&s, win, *zoom, mpm);
            let t = std::time::Instant::now();
            let scene = ses.scene(target, &view)?;
            let built = t.elapsed();
            let rgba = topo_raster::render(&scene, &view, Mode::Color, &ses.fonts);
            image::write_png(out, view.width, view.height, &image::rgba_to_rgb(&rgba), 3)?;
            eprintln!("{} items; scene {:.2?}, raster {:.2?} -> {}", scene.items.len(), built, t.elapsed() - built, out.display());
        }
        Cmd::Network { .. } | Cmd::NetInfo { .. } | Cmd::Route { .. } => unreachable!("handled above"),
        Cmd::Gpu { target, zoom, pack, out } => packcmd::gpu(&mut ses, target, *zoom, pack.as_deref(), out)?,
        Cmd::PackInfo { pack, detail } => packcmd::info(pack, *detail)?,
        Cmd::Pack { target, tile_size, levels, out, work, jobs, summary, whole_top_tiles } => {
            let opt = packbuild::Options {
                tile_size: *tile_size,
                levels,
                out,
                work: work.as_deref(),
                jobs: *jobs,
                summary: summary.as_deref(),
                whole_top_tiles: *whole_top_tiles,
            };
            packbuild::pack(&mut ses, target, &opt)?
        }
        Cmd::Find { source, filter, limit, size } => {
            let size = [size.first().copied().unwrap_or(600), size.get(1).copied().unwrap_or(450)];
            for h in find::find(&mut ses.source, &ses.rasters, source, filter.as_deref(), size, *limit)? {
                println!("--sheet {} --window {}   # edition {}, at {:.0},{:.0}", h.sheet, h.window.map(|v| v.to_string()).join(","), h.year, h.at.x, h.at.y);
            }
        }
        Cmd::Compare { target, out, magnify, probe, smooth } => {
            let c = report::compare(&mut ses, target, out, *magnify, true, *smooth)?;
            println!("{} {} [{}]", target.sheet, c.edition, c.window.map(|v| v.to_string()).join(","));
            println!("mae {:.2}  bad>32 {:.2}%  bad>64 {:.2}%", c.metrics.mae, c.metrics.bad32 * 100.0, c.metrics.bad64 * 100.0);
            for class in c.metrics.worst_classes.iter().take(12) {
                println!("  {:5.1}%  {}", class.share * 100.0, class.class);
            }
            if let Some(needle) = probe {
                c.probe(needle).iter().for_each(|line| println!("{line}"));
            }
        }
        Cmd::Report { sheets, windows, size, out } => report::report(&mut ses, sheets, *windows, size, out)?,
    }
    Ok(())
}
