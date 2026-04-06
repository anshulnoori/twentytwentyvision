#![forbid(unsafe_op_in_unsafe_fn)]

use bitflags::bitflags;

pub const SECTION_SIZE: u32 = 32;
pub const MAX_LOD_LEVELS: u32 = 9;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct SectionKey(u64);

impl SectionKey {
    const LOD_SHIFT: u64 = 60;
    const Y_SHIFT: u64 = 52;
    const Z_SHIFT: u64 = 26;
    const AXIS_BITS: u64 = 26;
    const AXIS_MASK: u64 = (1 << Self::AXIS_BITS) - 1;

    pub fn encode(lod: u8, x: i32, y: u8, z: i32) -> Self {
        let packed_lod = (u64::from(lod) & 0x0f) << Self::LOD_SHIFT;
        let packed_y = (u64::from(y) & 0xff) << Self::Y_SHIFT;
        let packed_z = (Self::pack_axis(z) & Self::AXIS_MASK) << Self::Z_SHIFT;
        let packed_x = Self::pack_axis(x) & Self::AXIS_MASK;
        Self(packed_lod | packed_y | packed_z | packed_x)
    }

    pub fn packed(self) -> u64 {
        self.0
    }

    pub fn lod(self) -> u8 {
        ((self.0 >> Self::LOD_SHIFT) & 0x0f) as u8
    }

    pub fn y(self) -> u8 {
        ((self.0 >> Self::Y_SHIFT) & 0xff) as u8
    }

    pub fn z(self) -> i32 {
        Self::unpack_axis((self.0 >> Self::Z_SHIFT) & Self::AXIS_MASK)
    }

    pub fn x(self) -> i32 {
        Self::unpack_axis(self.0 & Self::AXIS_MASK)
    }

    fn pack_axis(value: i32) -> u64 {
        (value as i64 & Self::AXIS_MASK as i64) as u64
    }

    fn unpack_axis(bits: u64) -> i32 {
        let raw = (bits & Self::AXIS_MASK) as i64;
        let sign_bit = 1_i64 << (Self::AXIS_BITS - 1);
        let extended = if raw & sign_bit != 0 {
            raw | !((1_i64 << Self::AXIS_BITS) - 1)
        } else {
            raw
        };
        extended as i32
    }
}

bitflags! {
    #[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
    pub struct SectionFlags: u8 {
        const HAS_MESH = 1 << 0;
        const DIRTY_MIP = 1 << 1;
    }
}

#[derive(Debug, Clone)]
pub struct WorldSection {
    pub key: SectionKey,
    pub flags: SectionFlags,
}

impl WorldSection {
    pub fn new(key: SectionKey) -> Self {
        Self {
            key,
            flags: SectionFlags::empty(),
        }
    }
}
