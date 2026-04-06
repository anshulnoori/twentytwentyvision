#![forbid(unsafe_op_in_unsafe_fn)]

use core::ffi::c_void;
use lod_renderer::{CapabilityTier, Renderer, RendererConfig};
use mimalloc::MiMalloc;
use std::sync::{Mutex, OnceLock};
use tracy_client::span;

#[global_allocator]
static ALLOC: MiMalloc = MiMalloc;

#[repr(C)]
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RenderFrameResult {
    Ok = 0,
    FrameSkipped = 1,
}

#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct CameraUniforms {
    pub mvp: [f32; 16],
    pub cam_x: f64,
    pub cam_y: f64,
    pub cam_z: f64,
    pub fov: f32,
    pub _pad: u32,
}

fn renderer_slot() -> &'static Mutex<Option<Renderer>> {
    static RENDERER: OnceLock<Mutex<Option<Renderer>>> = OnceLock::new();
    RENDERER.get_or_init(|| Mutex::new(None))
}

#[unsafe(no_mangle)]
pub extern "C" fn lod_init(_instance: u64, _surface: u64, width: u32, height: u32) -> i32 {
    let config = RendererConfig {
        width,
        height,
        ..RendererConfig::default()
    };
    let renderer = Renderer::new(config, CapabilityTier::Baseline);

    if let Ok(mut slot) = renderer_slot().lock() {
        *slot = Some(renderer);
        return 0;
    }

    1
}

#[unsafe(no_mangle)]
pub extern "C" fn lod_render_frame(_camera_ptr: *const CameraUniforms, delta_time: f32) -> i32 {
    if let Ok(mut slot) = renderer_slot().lock()
        && let Some(renderer) = slot.as_mut()
    {
        return if renderer.render_frame(delta_time) {
            RenderFrameResult::Ok as i32
        } else {
            RenderFrameResult::FrameSkipped as i32
        };
    }

    RenderFrameResult::FrameSkipped as i32
}

#[unsafe(no_mangle)]
pub extern "C" fn lod_ingest_chunk(
    _ptr: *const u8,
    _len: usize,
    _cx: i32,
    _cz: i32,
    free_fn: extern "C" fn(*mut c_void),
    free_ctx: *mut c_void,
) {
    let _span = span!("lod_ingest_chunk");
    free_fn(free_ctx);
}

#[unsafe(no_mangle)]
pub extern "C" fn lod_set_render_distance(_blocks: u32) {}

#[unsafe(no_mangle)]
pub extern "C" fn lod_smoke_tracy_probe() -> i32 {
    let _span = span!("lod_smoke_tracy_probe");
    0
}

#[unsafe(no_mangle)]
pub extern "C" fn lod_shutdown() {
    if let Ok(mut slot) = renderer_slot().lock() {
        *slot = None;
    }
}
