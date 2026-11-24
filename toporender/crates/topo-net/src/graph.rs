//! The tiles a device holds at the moment, addressed by the header's index.

use crate::Q;
use crate::file::Header;
use crate::tile::Tile;
use anyhow::Result;

/// A junction: a tile of the file and a junction of that tile.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub struct NodeId {
    pub tile: u32,
    pub node: u32,
}

pub struct Graph {
    pub header: Header,
    tiles: Vec<Option<Tile>>,
}

impl Graph {
    pub fn new(header: Header) -> Graph {
        let tiles = (0..header.tiles.len()).map(|_| None).collect();
        Graph { header, tiles }
    }
    /// Decodes a tile's block (the bytes at `header.tiles[index]`) and keeps it.
    pub fn insert(&mut self, index: u32, block: &[u8]) -> Result<()> {
        let tile = Tile::decode(&self.header, index, block)?;
        self.tiles[index as usize] = Some(tile);
        Ok(())
    }
    pub fn tile(&self, index: u32) -> Option<&Tile> {
        self.tiles.get(index as usize)?.as_ref()
    }
    pub fn loaded(&self) -> usize {
        self.tiles.iter().flatten().count()
    }
    /// Drops every decoded tile.
    pub fn clear(&mut self) {
        self.tiles.iter_mut().for_each(|t| *t = None);
    }
    /// Tiles touching the box that are in the file but not yet loaded.
    pub fn missing(&self, min: Q, max: Q) -> Vec<u32> {
        self.header.tiles_in(min, max).into_iter().filter(|&i| self.tile(i).is_none()).collect()
    }
    pub fn at(&self, n: NodeId) -> Option<Q> {
        self.tile(n.tile)?.nodes.get(n.node as usize).copied()
    }
}
