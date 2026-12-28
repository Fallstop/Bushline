//! What the Topo50 style prints that the watch's renderer goes by, but for what told.rs holds. A change here has to go into
//! blood/watch/kinds.blood and its tests too: see "What print hides" in style/README.md.

use std::collections::BTreeMap;
use topo_core::scene::Symbol;
use topo_core::style::{Draw, Style};

/// Places in the stack that the renderer reads. Nothing else may print there.
const READ: [i32; 13] = [100, 110, 120, 130, 195, 196, 320, 480, 481, 482, 510, 512, 514];

/// A place, what is drawn there and the rules, or layers of one rule, that draw it. Patterns go by the width of their tile and
/// symbols by their radius, in mm. How wide a line is does not matter.
const MARKS: [(&str, &str); 19] = [
    ("100 fill e1ebc3", "native"),
    ("100 fill ebf1d9", "exotic_broadleaf exotic_conifer scrub"),
    ("110 pattern 2.0395", "exotic_broadleaf exotic_conifer"),
    ("110 pattern 3.1199", "scattered_scrub"),
    ("120 fill c9c6c4", "residential"),
    ("130 pattern 4.6771", "swamp"),
    ("195 fill d1e7f5", "moana"),
    ("196 fill d1e7f5", "area"),
    ("320 line 008bca", "water_coastline water_island"),
    ("480 fill 000000", "building_poly"),
    ("481 line 000000", "greenhouse"),
    ("482 symbol 0.3797", "building"),
    ("482 symbol 0.5812", "hut"),
    ("482 symbol 0.6055", "silo"),
    ("482 symbol 1.2300", "church"),
    ("510 line ffffff", "metalled1 metalled2 metalled4 unmetalled1 unmetalled2 unmetalled4"),
    ("512 line f19100", "sealed1 sealed2 sealed4"),
    ("512 line f19100 dashed", "metalled1 metalled2 metalled4"),
    ("514 line ea6300", "hwy1 hwy2 hwy4"),
];

fn mark(style: &Style, d: &Draw) -> String {
    let hex = |name: &str| {
        let [r, g, b, a] = style.color(name).unwrap().0;
        assert_eq!(a, 255, "{name}");
        format!("{r:02x}{g:02x}{b:02x}")
    };
    let what = match (&d.fill, &d.line, &d.marker) {
        (Some(f), _, _) => match (&f.color, &f.pattern) {
            (Some(c), _) => format!("fill {}", hex(c)),
            (_, p) => format!("pattern {:.4}", style.patterns[p.as_ref().unwrap()].tile[0]),
        },
        (_, Some(l), _) => format!("line {}{}", hex(&l.color), if l.dash.is_empty() { "" } else { " dashed" }),
        (_, _, Some(m)) => {
            let symbol = Symbol::from_def(style, &style.symbols[&m.symbol], &|_| Ok(Symbol::default())).unwrap();
            format!("symbol {:.4}", symbol.radius())
        }
        _ => "other".into(),
    };
    format!("{} {what}", d.z)
}

#[test]
fn what_the_watch_goes_by_prints_as_it_did() {
    let style = Style::load_dir(&std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../../style/topo50")).unwrap();
    let mut found: BTreeMap<String, Vec<&str>> = BTreeMap::new();
    for (layer, rule) in style.layers.iter().flat_map(|l| l.rules.iter().map(move |r| (l, r))) {
        for d in rule.draw.iter().filter(|d| READ.contains(&d.z)) {
            found.entry(mark(&style, d)).or_default().push(rule.name.as_deref().unwrap_or(&layer.id));
        }
    }
    // Wide roads have their rules twice, for bridges.
    let found: Vec<_> = found
        .iter_mut()
        .map(|(mark, rules)| {
            rules.sort();
            rules.dedup();
            (mark.as_str(), rules.join(" "))
        })
        .collect();
    assert_eq!(found, MARKS.map(|(mark, rules)| (mark, rules.to_string())));
}
