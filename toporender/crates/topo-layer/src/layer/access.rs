//! What a host reads from the layer between frames.

use super::Layer;
use crate::generation::Slot;

impl Layer {
    /// The view of a quad's texture.
    pub fn texture(&self, id: u64) -> Option<&wgpu::TextureView> {
        self.textures.view(id)
    }

    /// Textures freed since the last call: a host drops what it kept for them.
    pub fn take_freed(&mut self) -> Vec<u64> {
        std::mem::take(&mut self.textures.freed)
    }

    /// Ask again for tiles that could not be read, as when a network returns.
    pub fn retry(&mut self) {
        self.main.map.forget_failed();
        if let Some(o) = &mut self.overview {
            o.map.forget_failed();
        }
    }

    /// GPU bytes held: the packs' tiles, then cells (on screen and spare).
    pub fn held(&self) -> (usize, usize) {
        let tiles = self.main.map.holding().gpu_bytes + self.overview.as_ref().map_or(0, |o| o.map.holding().gpu_bytes);
        (tiles, self.cell_bytes() + self.textures.idle_bytes())
    }

    fn cell_bytes(&self) -> usize {
        self.gens.iter().flat_map(|g| g.cells.values()).map(|s| if let Slot::Drawn { tex, .. } = s { tex.bytes() } else { 0 }).sum()
    }
}
