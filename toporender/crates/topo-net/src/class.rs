//! What an edge is, and what walking it costs.

/// The kind of line an edge follows. The numbers are the file format.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
#[repr(u8)]
pub enum Class {
    /// A formed foot track.
    FootTrack = 0,
    /// Marked but not formed: poles or cairns over natural ground.
    Route = 1,
    /// A track only bikes may use; walkable, and drawn as a track.
    CycleTrack = 2,
    /// A vehicle track: farm, forestry or four-wheel drive.
    VehicleTrack = 3,
    RoadUnmetalled = 4,
    RoadMetalled = 5,
    RoadSealed = 6,
    /// A state highway that is an ordinary road.
    Highway = 7,
    /// A motorway or one of its ramps: never walked.
    Motorway = 8,
    Ferry = 9,
    /// Not in the file: the straight stretch between a point and the network.
    Off = 10,
}

pub const CLASSES: usize = 11;

impl Class {
    pub fn from_u8(v: u8) -> Option<Class> {
        use Class::*;
        [FootTrack, Route, CycleTrack, VehicleTrack, RoadUnmetalled, RoadMetalled, RoadSealed, Highway, Motorway, Ferry].get(usize::from(v)).copied()
    }
    pub fn name(self) -> &'static str {
        use Class::*;
        match self {
            FootTrack => "foot track",
            Route => "route",
            CycleTrack => "cycle track",
            VehicleTrack => "vehicle track",
            RoadUnmetalled => "unmetalled road",
            RoadMetalled => "metalled road",
            RoadSealed => "sealed road",
            Highway => "highway",
            Motorway => "motorway",
            Ferry => "ferry",
            Off => "off the network",
        }
    }
}

/// Bits of `Attr::flags`.
pub mod flag {
    /// The line comes from LINZ Topo50.
    pub const LINZ: u8 = 1;
    /// A DOC track runs here: the name and category are DOC's.
    pub const DOC: u8 = 1 << 1;
    /// Closed by its source.
    pub const CLOSED: u8 = 1 << 2;
    /// On a mapped bridge.
    pub const BRIDGE: u8 = 1 << 3;
    /// In a mapped tunnel.
    pub const TUNNEL: u8 = 1 << 4;
    /// DOC's category, two bits: 0 none, 1 formed walk, 2 tramping track, 3 route.
    pub const DOC_CATEGORY_SHIFT: u8 = 5;
    pub const DOC_CATEGORY_MASK: u8 = 0b11 << DOC_CATEGORY_SHIFT;
}

/// What a tile says about a group of its edges.
#[derive(Clone, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct Attr {
    pub class: Class,
    pub flags: u8,
    /// Index into the tile's names, or `u32::MAX` for none.
    pub name: u32,
}

/// The cost of a metre of each class, relative to a foot track, and how far a
/// point may sit from the network.
#[derive(Clone, Debug)]
pub struct Profile {
    /// Infinite for a class that is never used.
    pub factor: [f32; CLASSES],
    /// Whether closed edges may be used.
    pub closed: bool,
    /// Every edge this close to a point is a place the leg may join the network.
    pub reach: f64,
    /// With nothing inside `reach`, the single nearest edge this close is used.
    pub far_reach: f64,
    /// Most edges considered at each end.
    pub candidates: usize,
}

impl Profile {
    /// On foot. A track beats a road going the same way; a road is still used
    /// when it is the only link; leaving the lines costs five times a track,
    /// so a short straight hop wins only where the network makes a real detour.
    pub fn foot() -> Profile {
        let mut factor = [1.0f32; CLASSES];
        factor[Class::Route as usize] = 1.15;
        factor[Class::VehicleTrack as usize] = 1.1;
        factor[Class::RoadUnmetalled as usize] = 1.15;
        factor[Class::RoadMetalled as usize] = 1.2;
        factor[Class::RoadSealed as usize] = 1.3;
        factor[Class::Highway as usize] = 2.5;
        factor[Class::Motorway as usize] = f32::INFINITY;
        factor[Class::Ferry as usize] = f32::INFINITY;
        factor[Class::Off as usize] = 5.0;
        Profile { factor, closed: false, reach: 250.0, far_reach: 2000.0, candidates: 8 }
    }
    pub fn off(&self) -> f64 {
        f64::from(self.factor[Class::Off as usize])
    }
    /// Cost per metre of an edge with these attributes; infinite if unusable.
    pub fn cost(&self, a: &Attr) -> f64 {
        if a.flags & flag::CLOSED != 0 && !self.closed {
            return f64::INFINITY;
        }
        f64::from(self.factor[a.class as usize])
    }
}
