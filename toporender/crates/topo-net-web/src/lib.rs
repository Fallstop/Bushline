//! Run the Android walking engine in a dedicated browser worker. Both hosts drive
//! the same incremental search and read the same immutable tile ranges.

use topo_net::Session;
use wasm_bindgen::prelude::*;

#[wasm_bindgen]
pub struct WalkSession(Session);

#[wasm_bindgen]
impl WalkSession {
    #[wasm_bindgen(constructor)]
    pub fn open(head: &[u8]) -> Result<WalkSession, JsError> {
        Session::open(head).map(Self).map_err(|e| JsError::new(&e.to_string()))
    }

    pub fn insert(&mut self, tile: u32, block: &[u8]) -> Result<(), JsError> {
        self.0.insert(tile, block).map_err(|e| JsError::new(&e.to_string()))
    }

    /// The JS host uses GeoJSON coordinate order throughout.
    pub fn snap(&mut self, lon: f64, lat: f64, radius: f64) -> Vec<u8> {
        self.0.snap((lon, lat), radius)
    }

    pub fn begin(&mut self, from_lon: f64, from_lat: f64, to_lon: f64, to_lat: f64) {
        self.0.begin((from_lon, from_lat), (to_lon, to_lat))
    }

    pub fn step(&mut self) -> Option<Vec<u8>> {
        self.0.step()
    }
}
