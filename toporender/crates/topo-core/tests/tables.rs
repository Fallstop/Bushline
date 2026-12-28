//! Layers that draw one table share one reading of it, as it was read.

use anyhow::Result;
use std::collections::BTreeMap;
use topo_core::build::{Inputs, build_scene};
use topo_core::expr::Value;
use topo_core::geom::{BBox, Geometry, Pt};
use topo_core::scene::*;
use topo_core::style::Style;

/// `z: 1` lengthens its line of 100 m to 200 m, and `z: 4` reads from further off.
const STYLE: &str = "
scale: 50000
palette: {black: '#000000'}
layers:
  - {id: a, source: db.lines, min_length: 4, rules: [{draw: [{z: 1, line: {color: black, width: 0.1}}]}]}
  - {id: b, source: db.lines, rules: [{draw: [{z: 2, line: {color: black, width: 0.1}}]}]}
  - {id: c, source: db.others, rules: [{draw: []}]}
  - {id: d, source: db.lines, rules: [{draw: [{z: 3, line: {color: black, width: 0.1}}]}]}
  - {id: e, source: db.lines, reach: 1, rules: [{draw: [{z: 4, line: {color: black, width: 0.1}}]}]}
";

/// Every reading: the table, and how far west of the scene it starts.
#[derive(Default)]
struct Readings(Vec<(String, f64)>);

impl FeatureSource for Readings {
    fn query(&mut self, _: &str, table: &str, bbox: BBox) -> Result<Table> {
        self.0.push((table.into(), -bbox.min_x));
        let geom = Geometry::Lines(vec![vec![Pt::new(450.0, 500.0), Pt::new(550.0, 500.0)]]);
        Ok(Table { columns: vec!["type".into()], rows: vec![Feature { geom, values: vec![Value::Null] }] })
    }
}

struct NoRasters;

impl RasterSource for NoRasters {
    fn load(&mut self, _: &str, _: BBox) -> Result<Option<TintData>> {
        Ok(None)
    }
}

#[test]
fn a_table_is_read_once_for_the_layers_that_draw_it_as_it_is() {
    let style: Style = serde_yaml_ng::from_str(STYLE).unwrap();
    let mut source = Readings::default();
    let bbox = BBox { min_x: 0.0, min_y: 0.0, max_x: 1000.0, max_y: 1000.0 };
    let svg = |_: &_| Ok(Symbol::default());
    let inputs = Inputs { source: &mut source, rasters: &mut NoRasters, svg: &svg, fonts: &BTreeMap::new(), only: None };
    let scene = build_scene(&style, bbox, inputs).unwrap();
    let drawn: Vec<_> = scene
        .items
        .iter()
        .map(|i| match &i.prim {
            Prim::Stroke { lines, .. } => (i.z, lines[0][lines[0].len() - 1].x - lines[0][0].x),
            other => panic!("{other:?}"),
        })
        .collect();
    assert_eq!(drawn, [(1, 200.0), (2, 100.0), (3, 100.0), (4, 100.0)]);
    let read: Vec<_> = source.0.iter().map(|(table, west)| (table.as_str(), *west)).collect();
    assert_eq!(read, [("lines", 400.0), ("lines", 400.0), ("others", 400.0), ("lines", 450.0)]);
}
