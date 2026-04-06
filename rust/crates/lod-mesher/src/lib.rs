#![forbid(unsafe_op_in_unsafe_fn)]

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Quad {
    pub face: u8,
    pub x: u32,
    pub y: u32,
    pub z: u32,
    pub width: u32,
    pub height: u32,
}

pub fn mesh_binary_greedy(_blocks: &[u64]) -> Vec<Quad> {
    Vec::new()
}
