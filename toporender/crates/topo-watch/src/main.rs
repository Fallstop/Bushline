//! `topo-watch`: builds Bushline's map tiles for a watch.

mod build;
mod contours;
mod source;

use anyhow::{Context, Result, bail};
use clap::{Parser, Subcommand};
use source::Source;
use std::io::BufWriter;
use std::path::{Path, PathBuf};
use topo_core::geom::{BBox, Pt};
use topo_core::proj::to_nztm;
use topo_watch::grid::NZ;
use topo_watch::{base, theme};

#[derive(Parser)]
#[command(about = "Bushline's map tiles for a watch")]
struct Cli {
    #[command(flatten)]
    dirs: source::Dirs,
    #[command(subcommand)]
    cmd: Cmd,
}

#[derive(Subcommand)]
enum Cmd {
    /// Draw one screen as the watch would show it.
    Preview {
        /// The middle: "lat,lon" or NZTM "east,north".
        #[arg(long, allow_hyphen_values = true)]
        at: String,
        /// Metres per pixel.
        #[arg(long, default_value_t = 8)]
        level: u32,
        #[arg(long, default_value_t = 260)]
        size: i32,
        /// Enlarge by this whole factor.
        #[arg(long, default_value_t = 1)]
        magnify: usize,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// Build the map for the whole country, or for an area.
    Build {
        /// NZTM "west,south,east,north" in metres. Default: everything.
        #[arg(long)]
        area: Option<String>,
        /// The date to put in the file, YYYY-MM-DD.
        #[arg(long)]
        date: String,
        /// The phone's places.json, for huts and campsites. Default: LINZ's huts.
        #[arg(long)]
        places: Option<PathBuf>,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// Make the base from a finished map: the wide levels whole, and only the names of the close ones.
    Base {
        map: PathBuf,
        #[arg(short, long)]
        out: PathBuf,
    },
    /// Learn new starting chances for the coder. Only for a new version of the format.
    Learn {
        #[arg(short, long)]
        out: PathBuf,
    },
}

fn main() -> Result<()> {
    let cli = Cli::parse();
    match &cli.cmd {
        Cmd::Preview { at, level, size, magnify, out } => {
            let p = place(at)?;
            let mpp = *level as f64;
            let half = *size as i64 / 2;
            let c = Source::open(&cli.dirs, *level, None)?.draw((p.x / mpp) as i64 - half, (-p.y / mpp) as i64 - half, *size, *size)?;
            write_png(out, *size as usize, &theme::colours(&c, &theme::DAY), *magnify)
        }
        Cmd::Build { area, date, places, out } => {
            let area = match area.as_deref().map(numbers).transpose()?.as_deref() {
                None => NZ,
                Some([w, s, e, n]) => BBox::new(*w, *s, *e, *n),
                Some(_) => bail!("an area is west,south,east,north"),
            };
            build::national(&cli.dirs, &area, date, places.as_deref(), out)
        }
        Cmd::Base { map, out } => {
            println!("{} bytes in {}", base::make(map, out)?, out.display());
            Ok(())
        }
        Cmd::Learn { out } => build::learn(&cli.dirs, out),
    }
}

/// "lat,lon" in degrees, or "east,north" in NZTM metres.
fn place(s: &str) -> Result<Pt> {
    match numbers(s)?[..] {
        [lat, lon] if lat.abs() <= 90.0 => Ok(to_nztm(lon, lat)),
        [x, y] => Ok(Pt::new(x, y)),
        _ => bail!("`{s}` is not two numbers"),
    }
}

fn numbers(s: &str) -> Result<Vec<f64>> {
    s.split(',').map(|v| v.trim().parse()).collect::<Result<_, _>>().with_context(|| format!("`{s}` is not a list of numbers"))
}

fn write_png(path: &Path, width: usize, rgb: &[u8], k: usize) -> Result<()> {
    let big: Vec<u8> = rgb
        .chunks_exact(width * 3)
        .flat_map(|row| {
            let wide: Vec<u8> = row.as_chunks::<3>().0.iter().flat_map(|p| std::iter::repeat_n(*p, k).flatten()).collect();
            std::iter::repeat_n(wide, k).flatten()
        })
        .collect();
    let w = width * k;
    let mut enc = png::Encoder::new(BufWriter::new(std::fs::File::create(path)?), w as u32, (big.len() / 3 / w) as u32);
    enc.set_color(png::ColorType::Rgb);
    enc.write_header()?.write_image_data(&big)?;
    Ok(())
}
