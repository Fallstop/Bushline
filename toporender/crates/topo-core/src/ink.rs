//! The print model. The map is a handful of inks, each on its own plate. A
//! plate holds a coverage per pixel; where two marks of one ink overlap the
//! heavier wins. Coloured inks add reciprocal-reflectance densities; neutral
//! inks and raster tints multiply the result.
//!
//! Styles name colours as RGB on white paper. Each colour is assigned to the
//! ink whose hue it shares, and each ink's coverage-to-colour ramp is made to
//! pass exactly through every style colour assigned to it.

use crate::style::Rgba;
use std::collections::BTreeMap;

pub const MAX_PLATES: usize = 6;

#[derive(Clone, Debug, Default)]
pub struct InkModel {
    /// Plate names: the style's inks, then one per tint raster.
    pub plates: Vec<String>,
    /// Colour of each plate at each coverage (0 = bare paper).
    pub ramps: Vec<Vec<[u8; 3]>>,
    mixed_plates: u8,
    assigned: BTreeMap<[u8; 3], (u8, u8)>,
}

fn flatten(c: Rgba) -> [u8; 3] {
    // Translucent colours are tints: blend with paper.
    let a = c.0[3] as f64 / 255.0;
    [0, 1, 2].map(|i| (255.0 * (1.0 - a) + c.0[i] as f64 * a).round() as u8)
}

impl InkModel {
    /// `inks`: name and full-strength colour. `colours`: every colour the
    /// scene paints with. `tints`: per-channel absorption of each tint raster.
    pub fn build(inks: &[(String, Rgba)], colours: impl IntoIterator<Item = Rgba>, tints: &[(String, [f64; 3])]) -> InkModel {
        let depth = |c: [u8; 3]| c.map(|v| 255.0 - v as f64);
        let mut per_ink: Vec<Vec<(f64, [u8; 3])>> = vec![Vec::new(); inks.len()];
        let mut seen = std::collections::BTreeSet::new();
        for c in colours.into_iter().map(flatten).filter(|c| *c != [255; 3]) {
            if !seen.insert(c) || inks.is_empty() {
                continue;
            }
            let d = depth(c);
            // Nearest hue: largest cosine between the colour's and the ink's absorption.
            let score = |ink: &Rgba| {
                let f = depth(flatten(*ink));
                let dot: f64 = (0..3).map(|i| d[i] * f[i]).sum();
                let (nd, nf) = (d.iter().map(|v| v * v).sum::<f64>().sqrt(), f.iter().map(|v| v * v).sum::<f64>().sqrt());
                (dot / (nd * nf).max(1e-9), dot / (nf * nf).max(1e-9))
            };
            let (best, (_, t)) = inks.iter().map(|(_, ink)| score(ink)).enumerate().max_by(|a, b| a.1.0.total_cmp(&b.1.0)).unwrap();
            per_ink[best].push((t.clamp(0.0, 1.0), c));
        }
        let mut model = InkModel::default();
        for ((name, ink), mut stops) in inks.iter().zip(per_ink) {
            stops.sort_by(|a, b| a.0.total_cmp(&b.0));
            // Coverage levels 1..=255, increasing so every colour keeps its own
            // (up to 255 colours per ink; beyond that the darkest share a level).
            let mut levels: Vec<(u8, [u8; 3])> = Vec::new();
            for (i, (t, c)) in stops.iter().enumerate() {
                let floor = levels.last().map_or(1, |l| l.0 as u32 + 1);
                let ceil = 255 - (stops.len() - 1 - i) as u32;
                levels.push((((t * 255.0).round() as u32).clamp(floor, ceil.max(floor)).min(255) as u8, *c));
            }
            let plate = model.plates.len() as u8;
            for (level, c) in &levels {
                model.assigned.insert(*c, (plate, *level));
            }
            let mut anchors = vec![(0u8, [255u8; 3])];
            anchors.extend(levels.iter().copied());
            if anchors.last().is_some_and(|a| a.0 < 255) {
                anchors.push((255, flatten(*ink)));
            }
            model.ramps.push(ramp(&anchors));
            model.plates.push(name.clone());
        }
        for (name, absorb) in tints {
            model.ramps.push((0..256).map(|v| absorb.map(|a| (255.0 * (1.0 - v as f64 / 255.0 * a)).round().clamp(0.0, 255.0) as u8)).collect());
            model.plates.push(name.clone());
        }
        assert!(model.plates.len() <= MAX_PLATES, "at most {MAX_PLATES} plates");
        model.update_mixed_plates();
        model
    }

    /// Plate and coverage for a style colour. White is no ink at all.
    pub fn assign(&self, c: Rgba) -> (u8, u8) {
        let c = flatten(c);
        if c == [255; 3] {
            return (0, 0);
        }
        self.assigned.get(&c).copied().unwrap_or((0, 255))
    }

    /// Colour -> (plate, coverage) pairs, for serialising the model.
    pub fn assignments(&self) -> impl Iterator<Item = ([u8; 3], (u8, u8))> + '_ {
        self.assigned.iter().map(|(c, a)| (*c, *a))
    }

    /// Rebuild a model from its serialised parts.
    pub fn from_parts(plates: Vec<String>, ramps: Vec<Vec<[u8; 3]>>, assigned: impl IntoIterator<Item = ([u8; 3], (u8, u8))>) -> InkModel {
        let mut model = InkModel { plates, ramps, assigned: assigned.into_iter().collect(), mixed_plates: 0 };
        model.update_mixed_plates();
        model
    }

    pub fn plate(&self, name: &str) -> Option<u8> {
        self.plates.iter().position(|p| p == name).map(|p| p as u8)
    }

    fn update_mixed_plates(&mut self) {
        // Raster tints have no style-colour assignments. Neutral inks retain
        // ordinary multiplication, including screened black.
        for &(plate, _) in self.assigned.values() {
            if let Some(c) = self.ramps.get(plate as usize).and_then(|r| r.last())
                && (c[0] != c[1] || c[1] != c[2])
            {
                self.mixed_plates |= 1u8.checked_shl(plate as u32).unwrap_or(0);
            }
        }
    }

    /// Whether this plate contributes coloured-ink density rather than a multiplier.
    pub fn mixes(&self, plate: usize) -> bool {
        self.mixed_plates & 1u8.checked_shl(plate as u32).unwrap_or(0) != 0
    }

    /// Final colour for a pixel's plate coverages.
    pub fn compose(&self, coverage: &[u8]) -> [u8; 3] {
        let mut product = [1.0f64; 3];
        let mut density = [0.0f64; 3];
        for (p, (ramp, cov)) in self.ramps.iter().zip(coverage).enumerate() {
            let c = ramp[*cov as usize];
            for i in 0..3 {
                let v = c[i] as f64 / 255.0;
                if self.mixes(p) {
                    // Reciprocal reflectance density: white adds zero and a
                    // single ink reconstructs exactly. Zero stays absorbing.
                    density[i] += 1.0 / v.max(1e-10) - 1.0;
                } else {
                    product[i] *= v;
                }
            }
        }
        [0, 1, 2].map(|i| (255.0 * product[i] / (1.0 + density[i])).round() as u8)
    }
}

/// Piecewise-linear ramp through `anchors` (coverage, colour), sorted by coverage.
fn ramp(anchors: &[(u8, [u8; 3])]) -> Vec<[u8; 3]> {
    (0..256)
        .map(|v| {
            let hi = anchors.iter().position(|a| a.0 as usize >= v).unwrap_or(anchors.len() - 1);
            let lo = hi.saturating_sub(1);
            let (a, b) = (anchors[lo], anchors[hi]);
            let t = if b.0 == a.0 { 0.0 } else { (v as f64 - a.0 as f64) / (b.0 as f64 - a.0 as f64) };
            [0, 1, 2].map(|i| (a.1[i] as f64 + (b.1[i] as f64 - a.1[i] as f64) * t.clamp(0.0, 1.0)).round() as u8)
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn colours_keep_their_ink_and_value() {
        let inks =
            vec![("blue".to_string(), Rgba([0, 139, 202, 255])), ("orange".to_string(), Rgba([241, 145, 0, 255])), ("black".to_string(), Rgba([0, 0, 0, 255]))];
        let sea = Rgba([209, 231, 245, 255]);
        let grey = Rgba([200, 200, 200, 255]);
        let m = InkModel::build(&inks, [sea, inks[0].1, inks[1].1, grey, inks[2].1], &[("relief".to_string(), [0.76, 0.65, 0.79])]);
        let (p, c) = m.assign(sea);
        assert_eq!(m.plates[p as usize], "blue");
        assert_eq!(m.ramps[p as usize][c as usize], [209, 231, 245]);
        assert_eq!(m.plates[m.assign(grey).0 as usize], "black");
        // Sea tint alone, then under a full blue line: the line hides the tint.
        let mut cov = [0u8; 4];
        cov[p as usize] = c;
        assert_eq!(m.compose(&cov), [209, 231, 245]);
        cov[p as usize] = c.max(m.assign(inks[0].1).1);
        assert_eq!(m.compose(&cov), [0, 139, 202]);
        // Flat relief (sample 230 -> coverage 25) over bare paper.
        let mut cov = [0u8; 4];
        cov[3] = 25;
        assert_eq!(m.compose(&cov), [236, 239, 235]);
    }

    #[test]
    fn single_inks_and_relief_keep_every_ramp_value() {
        let inks = vec![("blue".into(), Rgba([0, 139, 202, 255])), ("green".into(), Rgba([164, 190, 92, 255]))];
        let m = InkModel::build(&inks, inks.iter().map(|i| i.1), &[("shade".into(), [0.76, 0.65, 0.79])]);
        for p in 0..3 {
            for level in 0..256 {
                let mut cov = [0; 3];
                cov[p] = level as u8;
                assert_eq!(m.compose(&cov), m.ramps[p][level]);
                if p < 2 {
                    for shade in [1, 25, 128, 255] {
                        cov[2] = shade;
                        let expected = [0, 1, 2].map(|ch| (m.ramps[p][level][ch] as f64 * m.ramps[2][shade as usize][ch] as f64 / 255.0).round() as u8);
                        assert_eq!(m.compose(&cov), expected);
                    }
                }
            }
        }
    }

    #[test]
    fn crossings_survive_pack_reconstruction_and_plate_order() {
        let blue = Rgba([0, 139, 202, 255]);
        let forest = Rgba([225, 235, 195, 255]);
        let inks = vec![("forest".into(), forest), ("blue".into(), blue), ("black".into(), Rgba([0, 0, 0, 255]))];
        let m = InkModel::build(&inks, inks.iter().map(|i| i.1), &[("shade".into(), [0.76, 0.65, 0.79])]);
        let restored = InkModel::from_parts(m.plates.clone(), m.ramps.clone(), m.assignments());
        let cov = [255, 255, 0, 24];
        assert_eq!(m.compose(&cov), [0, 125, 150]);
        assert_eq!(restored.compose(&cov), m.compose(&cov));
        assert_eq!(restored.compose(&[255, 255, 255, 24]), [0; 3]);
        assert!(restored.mixes(0));
        assert!(restored.mixes(1));
        assert!(!restored.mixes(2));
        assert!(!restored.mixes(3));
    }
}
