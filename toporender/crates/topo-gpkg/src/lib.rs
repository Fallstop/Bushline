//! GeoPackage reader: bbox queries through the R-tree, geometry reprojected to NZTM.

use anyhow::{Context, Result, anyhow, bail};
use rusqlite::{Connection, OpenFlags, types::ValueRef};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use topo_core::expr::Value;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::proj::{from_nztm, to_nztm};
use topo_core::scene::{Feature, FeatureSource, Table};

struct TableInfo {
    geom_col: String,
    pk: String,
    geographic: bool,
    columns: Vec<String>,
}

pub struct GpkgSource {
    root: PathBuf,
    paths: BTreeMap<String, String>,
    conns: BTreeMap<String, Connection>,
    tables: BTreeMap<(String, String), TableInfo>,
}

impl GpkgSource {
    /// `databases` maps an alias to a path relative to `root`.
    pub fn new(root: &Path, databases: &BTreeMap<String, String>) -> Self {
        Self { root: root.to_path_buf(), paths: databases.clone(), conns: BTreeMap::new(), tables: BTreeMap::new() }
    }

    fn conn(&mut self, db: &str) -> Result<&Connection> {
        if !self.conns.contains_key(db) {
            let rel = self.paths.get(db).ok_or_else(|| anyhow!("unknown database alias `{db}`"))?;
            let path = self.root.join(rel);
            let c = Connection::open_with_flags(&path, OpenFlags::SQLITE_OPEN_READ_ONLY).with_context(|| format!("opening {}", path.display()))?;
            self.conns.insert(db.to_string(), c);
        }
        Ok(&self.conns[db])
    }

    fn info(&mut self, db: &str, table: &str) -> Result<()> {
        let key = (db.to_string(), table.to_string());
        if self.tables.contains_key(&key) {
            return Ok(());
        }
        let c = self.conn(db)?;
        let (geom_col, srs): (String, i64) = c
            .query_row("select column_name, srs_id from gpkg_geometry_columns where table_name = ?1", [table], |r| Ok((r.get(0)?, r.get(1)?)))
            .with_context(|| format!("`{table}` is not a feature table in `{db}`"))?;
        let mut pk = None;
        let mut columns = Vec::new();
        let mut st = c.prepare(&format!("pragma table_info(\"{table}\")"))?;
        let mut rows = st.query([])?;
        while let Some(r) = rows.next()? {
            let name: String = r.get(1)?;
            if r.get::<_, i64>(5)? == 1 {
                pk = Some(name.clone());
            }
            if name != geom_col {
                columns.push(name);
            }
        }
        drop(rows);
        drop(st);
        // 2193 and LINZ's unregistered NZTM copy (206351) are already projected.
        let geographic = match srs {
            4167 | 4326 => true,
            2193 | 206351 => false,
            other => bail!("`{table}`: unsupported srs_id {other}"),
        };
        let pk = pk.ok_or_else(|| anyhow!("`{table}` has no primary key"))?;
        self.tables.insert(key, TableInfo { geom_col, pk, geographic, columns });
        Ok(())
    }
}

impl FeatureSource for GpkgSource {
    fn query(&mut self, db: &str, table: &str, bbox: BBox) -> Result<Table> {
        self.info(db, table)?;
        let info = &self.tables[&(db.to_string(), table.to_string())];
        let q = if info.geographic {
            // Meridians converge, so take the lon/lat envelope of all four corners.
            let c = [(bbox.min_x, bbox.min_y), (bbox.min_x, bbox.max_y), (bbox.max_x, bbox.min_y), (bbox.max_x, bbox.max_y)];
            BBox::of(c.iter().map(|&(x, y)| {
                let (lon, lat) = from_nztm(Pt::new(x, y));
                Pt::new(lon, lat)
            }))
        } else {
            bbox
        };
        let cols: Vec<String> = info.columns.iter().map(|c| format!("t.\"{c}\"")).collect();
        // Select the ids first: ordering the joined rows would make SQLite sort
        // the geometry blobs, spilling hundreds of MB per query to temp files.
        let sql = format!(
            "select t.\"{g}\", {cols} from \"{table}\" t where t.\"{pk}\" in \
             (select id from \"rtree_{table}_{g}\" where maxx >= ?1 and minx <= ?2 and maxy >= ?3 and miny <= ?4) order by t.\"{pk}\"",
            g = info.geom_col,
            cols = cols.join(", "),
            pk = info.pk,
        );
        // Some features are huge multi-part geometries (one contour level across
        // half the South Island); parts that cannot reach the query are left out
        // before reprojection. The margin covers the curvature of the box's edges
        // in longitude and latitude. Joins (`prep::anchor`) and text along lines
        // read a feature's first or every part; the tables they use are all
        // single-part today, so no part they read is ever dropped.
        let near = if info.geographic { q.grow(0.01) } else { q.grow(1000.0) };
        let (columns, geographic) = (info.columns.clone(), info.geographic);
        let c = &self.conns[db];
        let mut st = c.prepare_cached(&sql)?;
        let mut rows = st.query([q.min_x, q.max_x, q.min_y, q.max_y])?;
        let mut out = Vec::new();
        while let Some(r) = rows.next()? {
            let ValueRef::Blob(blob) = r.get_ref(0)? else { continue };
            let Some(mut geom) = parse_near(blob, Some(near))? else { continue };
            if geographic {
                geom.map_points(|p| to_nztm(p.x, p.y));
            }
            let mut values = Vec::with_capacity(columns.len());
            for i in 0..columns.len() {
                values.push(match r.get_ref(i + 1)? {
                    ValueRef::Null | ValueRef::Blob(_) => Value::Null,
                    ValueRef::Integer(n) => Value::Num(n as f64),
                    ValueRef::Real(n) => Value::Num(n),
                    ValueRef::Text(t) => Value::Text(String::from_utf8_lossy(t).into_owned()),
                });
            }
            out.push(Feature { geom, values });
        }
        Ok(Table { columns, rows: out })
    }
}

/// GeoPackage binary header followed by ISO WKB. Returns `None` for empty geometry.
pub fn parse_gpkg_geometry(b: &[u8]) -> Result<Option<Geometry>> {
    parse_near(b, None)
}

/// `parse_gpkg_geometry`, leaving out the parts of a multi-part geometry that
/// lie wholly outside `near` (in the table's own coordinates).
fn parse_near(b: &[u8], near: Option<BBox>) -> Result<Option<Geometry>> {
    if b.len() < 8 || &b[0..2] != b"GP" {
        bail!("not a GeoPackage geometry blob");
    }
    let flags = b[3];
    if flags & 0x10 != 0 {
        return Ok(None);
    }
    let env = match (flags >> 1) & 7 {
        0 => 0,
        1 => 32,
        2 | 3 => 48,
        4 => 64,
        e => bail!("bad envelope code {e}"),
    };
    let mut r = Wkb { b, i: 8 + env, le: true, near, depth: 0 };
    let mut out = Collect::default();
    r.geometry(&mut out)?;
    Ok(out.finish())
}

#[derive(Default)]
struct Collect {
    points: Vec<Pt>,
    lines: Vec<Vec<Pt>>,
    polys: Vec<Vec<Vec<Pt>>>,
}

impl Collect {
    fn finish(self) -> Option<Geometry> {
        if !self.polys.is_empty() {
            Some(Geometry::Polygons(self.polys))
        } else if !self.lines.is_empty() {
            Some(Geometry::Lines(self.lines))
        } else if !self.points.is_empty() {
            Some(Geometry::Points(self.points))
        } else {
            None
        }
    }
}

struct Wkb<'a> {
    b: &'a [u8],
    i: usize,
    le: bool,
    near: Option<BBox>,
    /// Nesting inside multi-part geometries.
    depth: usize,
}

impl Wkb<'_> {
    fn bytes<const N: usize>(&mut self) -> Result<[u8; N]> {
        let s = self.b.get(self.i..self.i + N).ok_or_else(|| anyhow!("truncated WKB"))?;
        self.i += N;
        Ok(s.try_into().unwrap())
    }
    fn u32(&mut self) -> Result<u32> {
        let v = self.bytes::<4>()?;
        Ok(if self.le { u32::from_le_bytes(v) } else { u32::from_be_bytes(v) })
    }
    fn f64(&mut self) -> Result<f64> {
        let v = self.bytes::<8>()?;
        Ok(if self.le { f64::from_le_bytes(v) } else { f64::from_be_bytes(v) })
    }
    fn point(&mut self, dims: usize) -> Result<Pt> {
        let p = Pt::new(self.f64()?, self.f64()?);
        for _ in 2..dims {
            self.f64()?;
        }
        Ok(p)
    }
    fn ring(&mut self, dims: usize) -> Result<Vec<Pt>> {
        let n = self.u32()? as usize;
        (0..n).map(|_| self.point(dims)).collect()
    }
    /// Whether a part (a line, or a polygon's outer ring) can reach `near`.
    /// A whole feature always can: the R-tree chose it.
    fn wanted(&self, pts: &[Pt]) -> bool {
        let (Some(near), true) = (self.near, self.depth > 0) else { return true };
        let b = BBox::of(pts.iter().copied());
        b.max_x >= near.min_x && b.min_x <= near.max_x && b.max_y >= near.min_y && b.min_y <= near.max_y
    }
    fn geometry(&mut self, out: &mut Collect) -> Result<()> {
        self.le = self.bytes::<1>()?[0] == 1;
        let code = self.u32()?;
        // ISO WKB adds 1000/2000/3000 for Z/M/ZM; EWKB uses high flag bits.
        // EWKB carries an SRID after the type when this flag is set.
        if code & 0x2000_0000 != 0 {
            self.u32()?;
        }
        let (kind, dims) = if code & 0xE000_0000 != 0 {
            (code & 0xFF, 2 + (code >> 31 & 1) as usize + (code >> 30 & 1) as usize)
        } else {
            (code % 1000, [2, 3, 3, 4][(code / 1000) as usize % 4])
        };
        match kind {
            1 => {
                let p = self.point(dims)?;
                if p.x.is_finite() {
                    out.points.push(p);
                }
            }
            2 => {
                let line = self.ring(dims)?;
                if self.wanted(&line) {
                    out.lines.push(line);
                }
            }
            3 => {
                let n = self.u32()? as usize;
                let rings: Vec<Vec<Pt>> = (0..n).map(|_| self.ring(dims)).collect::<Result<_>>()?;
                if rings.first().is_none_or(|outer| self.wanted(outer)) {
                    out.polys.push(rings);
                }
            }
            4..=7 => {
                self.depth += 1;
                for _ in 0..self.u32()? {
                    self.geometry(out)?;
                }
                self.depth -= 1;
            }
            k => bail!("unsupported WKB geometry type {k}"),
        }
        Ok(())
    }
}
