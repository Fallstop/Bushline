//! Fixed JPEG-LS median-edge predictor, with zero neighbours at tile edges.

fn med(left: u8, up: u8, corner: u8) -> u8 {
    let (a, b, c) = (i16::from(left), i16::from(up), i16::from(corner));
    (a + b - c).clamp(a.min(b), a.max(b)) as u8
}

pub(crate) fn encode(data: &[u8], width: usize) -> Vec<u8> {
    if width == 0 {
        return data.to_vec();
    }
    data.iter()
        .enumerate()
        .map(|(i, v)| {
            let left = if i % width > 0 { data[i - 1] } else { 0 };
            let up = if i >= width { data[i - width] } else { 0 };
            let corner = if i >= width && i % width > 0 { data[i - width - 1] } else { 0 };
            v.wrapping_sub(med(left, up, corner))
        })
        .collect()
}

/// Dimensions and sample count must pass `check::tile` before reconstruction.
pub(crate) fn decode(data: &mut [u8], width: usize) {
    let mut left = 0u8;
    for sample in &mut data[..width] {
        *sample = sample.wrapping_add(left);
        left = *sample;
    }
    for start in (width..data.len()).step_by(width) {
        let (before, after) = data.split_at_mut(start);
        let up = &before[start - width..];
        let row = &mut after[..width];
        let (mut left, mut corner) = (0, 0);
        for (sample, &above) in row.iter_mut().zip(up) {
            *sample = sample.wrapping_add(med(left, above, corner));
            left = *sample;
            corner = above;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn med_edges_and_wraparound() {
        assert_eq!(med(10, 30, 0), 30);
        assert_eq!(med(10, 30, 255), 10);
        assert_eq!(med(10, 30, 20), 20);
        let data = [0, 255, 0, 255, 255, 0];
        let mut coded = encode(&data, 3);
        decode(&mut coded, 3);
        assert_eq!(coded, data);
    }
}
