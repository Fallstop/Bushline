//! A tessellation sink with a vertex cap. Checks on a pack's contents cannot
//! predict how many vertices a path tessellates to (self-crossing fills grow
//! quadratically, wide round joins fan out), so the limit is enforced where
//! the vertices are made: past the cap the tessellator is told to stop.

use lyon::tessellation::{
    FillGeometryBuilder, FillVertex, GeometryBuilder, GeometryBuilderError, StrokeGeometryBuilder, StrokeVertex, VertexBuffers, VertexId,
};

pub(crate) type Mesh = VertexBuffers<[f32; 2], u32>;

/// Most vertices one fill or stroke may produce. A coastline polygon cut to a
/// tile is a few tens of thousands.
pub(crate) const SHAPE_CAP: usize = 200_000;

/// Most vertices one tile build may tessellate in total, drawn or not:
/// cached shapes that are never drawn count too.
pub(crate) const BUILD_CAP: usize = 6_000_000;

pub(crate) struct Sink<'a> {
    pub mesh: &'a mut Mesh,
    /// Set when the build has outgrown its limits; once set, nothing more is tessellated.
    pub overflow: &'a mut bool,
    /// Vertices tessellated so far in this build.
    pub total: &'a mut usize,
    /// When the build must stop. Checked here, inside tessellation, because
    /// one hostile shape can take seconds while staying under every size cap.
    pub deadline: web_time::Instant,
}

impl Sink<'_> {
    fn vertex(&mut self, p: [f32; 2]) -> Result<VertexId, GeometryBuilderError> {
        // Reading the clock for every vertex would cost more than the tessellation.
        let late = self.total.is_multiple_of(256) && web_time::Instant::now() > self.deadline;
        if *self.overflow || late || self.mesh.vertices.len() >= SHAPE_CAP || *self.total >= BUILD_CAP {
            *self.overflow = true;
            return Err(GeometryBuilderError::TooManyVertices);
        }
        *self.total += 1;
        self.mesh.vertices.push(p);
        Ok(VertexId(self.mesh.vertices.len() as u32 - 1))
    }
}

impl GeometryBuilder for Sink<'_> {
    fn add_triangle(&mut self, a: VertexId, b: VertexId, c: VertexId) {
        self.mesh.indices.extend([a.0, b.0, c.0]);
    }
    fn abort_geometry(&mut self) {
        self.mesh.vertices.clear();
        self.mesh.indices.clear();
    }
}

impl FillGeometryBuilder for Sink<'_> {
    fn add_fill_vertex(&mut self, v: FillVertex) -> Result<VertexId, GeometryBuilderError> {
        self.vertex(v.position().to_array())
    }
}

impl StrokeGeometryBuilder for Sink<'_> {
    fn add_stroke_vertex(&mut self, v: StrokeVertex) -> Result<VertexId, GeometryBuilderError> {
        self.vertex(v.position().to_array())
    }
}
