pub fn tile_id(z: u8, mut x: u32, mut y: u32) -> u64 {
    let n = 1u32 << z;
    let mut d = 0u64;
    let mut s = n / 2;
    while s > 0 {
        let rx = u32::from(x & s != 0);
        let ry = u32::from(y & s != 0);
        d += u64::from(s) * u64::from(s) * u64::from((3 * rx) ^ ry);
        if ry == 0 {
            if rx == 1 {
                x = n - 1 - x;
                y = n - 1 - y;
            }
            std::mem::swap(&mut x, &mut y);
        }
        s /= 2;
    }
    ((1u64 << (2 * z)) - 1) / 3 + d
}
pub fn zxy(id: u64) -> (u8, u32, u32) {
    let mut z = 0;
    while z < 31 && id >= ((1u64 << (2 * (z + 1))) - 1) / 3 {
        z += 1;
    }
    let mut t = id - ((1u64 << (2 * z)) - 1) / 3;
    let (mut x, mut y, mut s) = (0, 0, 1);
    while s < 1u32 << z {
        let rx = ((t / 2) & 1) as u32;
        let ry = ((t ^ u64::from(rx)) & 1) as u32;
        if ry == 0 {
            if rx == 1 {
                x = s - 1 - x;
                y = s - 1 - y;
            }
            std::mem::swap(&mut x, &mut y);
        }
        x += s * rx;
        y += s * ry;
        t /= 4;
        s *= 2;
    }
    (z, x, y)
}
#[test]
fn hilbert() {
    assert_eq!(tile_id(12, 3423, 1763), 19078479);
    for id in 0..100000 {
        let (z, x, y) = zxy(id);
        assert_eq!(tile_id(z, x, y), id);
    }
}
