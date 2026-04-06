#![forbid(unsafe_op_in_unsafe_fn)]

use lod_data::MAX_LOD_LEVELS;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CapabilityTier {
    Baseline,
    Modern,
    Maximum,
}

#[derive(Debug, Clone)]
pub struct RendererConfig {
    pub width: u32,
    pub height: u32,
    pub max_lod_levels: u32,
}

impl Default for RendererConfig {
    fn default() -> Self {
        Self {
            width: 1,
            height: 1,
            max_lod_levels: MAX_LOD_LEVELS,
        }
    }
}

#[derive(Debug)]
pub struct Renderer {
    pub config: RendererConfig,
    pub tier: CapabilityTier,
}

impl Renderer {
    pub fn new(config: RendererConfig, tier: CapabilityTier) -> Self {
        Self { config, tier }
    }

    pub fn render_frame(&mut self, _delta_time: f32) -> bool {
        true
    }
}
