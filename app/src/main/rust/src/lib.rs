// SPDX-License-Identifier: GPL-3.0-only
// Copyright (C) 2026 VerseBox contributors

//! The native timing contract for the VerseBox brand lockup.
//! Compose draws the returned frame with platform text and theme-aware colors.
//!
//! Timeline (milliseconds measured from t = 0):
//!
//! | channel    | start | duration | easing (x1, y1, x2, y2) |
//! |------------|-------|----------|--------------------------|
//! | underline  |   256 |      480 | (0.25, 0.10, 0.25, 1.0)  |
//! | head       |   384 |      416 | (0.25, 0.10, 0.25, 1.0)  |
//! | mark       |   800 |      352 | (0.20, 0.75, 0.25, 1.0)  |
//! | name       |  1024 |      320 | (0.20, 0.75, 0.25, 1.0)  |
//! | blink      |  1700 |      500 | see [`blink`]            |
//!
//! `INTRO_END` MUST equal `BLINK_START_MS + BLINK_TOTAL_MS`; the eye-blink is
//! the last thing to finish, and [`Frame::at`] clamps elapsed time to this
//! bound so the returned frame is bit-for-bit stable beyond the intro.

const INTRO_END: f32 = 2_200.0;

// --- Layout endpoints (initial offsets) -------------------------------------
/// Horizontal offset of the brand mark at t = 0 (slides to 0).
const MARK_SHIFT: f32 = 124.0;
/// Horizontal offset of the mark head at t = 0 (slides to 0).
const HEAD_SHIFT: f32 = 30.0;
/// Horizontal offset of the underline at t = 0 (slides to 0).
const UNDERLINE_SHIFT: f32 = -12.0;
/// Horizontal offset of the name at t = 0 (slides to 0).
const NAME_SHIFT: f32 = 12.0;
/// Final underline opacity once the intro has settled.
const UNDERLINE_ALPHA: f32 = 0.6;
/// Lower-lid amplitude as a fraction of the upper-lid blink.
const LOWER_LID_MAX: f32 = 0.55;

// --- Timeline constants (milliseconds) --------------------------------------
const UNDERLINE_START_MS: f32 = 256.0;
const UNDERLINE_DURATION_MS: f32 = 480.0;
const HEAD_START_MS: f32 = 384.0;
const HEAD_DURATION_MS: f32 = 416.0;
const MARK_START_MS: f32 = 800.0;
const MARK_DURATION_MS: f32 = 352.0;
const NAME_START_MS: f32 = 1_024.0;
const NAME_DURATION_MS: f32 = 320.0;

const BLINK_START_MS: f32 = 1_700.0;
const UPPER_CLOSE_AT_MS: f32 = 200.0;
const UPPER_REOPEN_AT_MS: f32 = 270.0;
const LOWER_CLOSE_AT_MS: f32 = 220.0;
const LOWER_REOPEN_AT_MS: f32 = 280.0;

/// Total blink length.  [`blink`] divides by `BLINK_TOTAL_MS - reopen_at`, so
/// every caller MUST pass `close_at < reopen_at < BLINK_TOTAL_MS`.  The current
/// call sites (upper: 200/270, lower: 220/280) satisfy this invariant.
const BLINK_TOTAL_MS: f32 = 500.0;

#[derive(Clone, Copy, Debug, PartialEq)]
struct Frame {
    mark_x: f32,
    head_x: f32,
    underline_x: f32,
    head_alpha: f32,
    underline_alpha: f32,
    name_alpha: f32,
    name_x: f32,
    upper_lid: f32,
    lower_lid: f32,
}

/// Frame returned when the user has requested reduced motion.  Every channel
/// is at its settled value; `upper_lid`/`lower_lid` are 0 so no blink fires.
const REDUCED_MOTION_FRAME: Frame = Frame {
    mark_x: 0.0,
    head_x: 0.0,
    underline_x: 0.0,
    head_alpha: 1.0,
    underline_alpha: UNDERLINE_ALPHA,
    name_alpha: 1.0,
    name_x: 0.0,
    upper_lid: 0.0,
    lower_lid: 0.0,
};

impl Frame {
    fn at(elapsed_ms: f32, reduced_motion: bool) -> Self {
        if reduced_motion {
            return REDUCED_MOTION_FRAME;
        }

        let t = elapsed_ms.clamp(0.0, INTRO_END);
        let mark_x = MARK_SHIFT
            * (1.0
                - eased(
                    (t - MARK_START_MS) / MARK_DURATION_MS,
                    0.2, 0.75, 0.25, 1.0,
                ));
        let head_progress = eased(
            (t - HEAD_START_MS) / HEAD_DURATION_MS,
            0.25, 0.1, 0.25, 1.0,
        );
        let underline_progress = eased(
            (t - UNDERLINE_START_MS) / UNDERLINE_DURATION_MS,
            0.25, 0.1, 0.25, 1.0,
        );
        let head_x = HEAD_SHIFT * (1.0 - head_progress);
        let underline_x = UNDERLINE_SHIFT * (1.0 - underline_progress);
        let head_alpha = head_progress;
        let underline_alpha = UNDERLINE_ALPHA * underline_progress;
        let name_progress = eased(
            (t - NAME_START_MS) / NAME_DURATION_MS,
            0.2, 0.75, 0.25, 1.0,
        );
        let upper_lid = blink(t, BLINK_START_MS, UPPER_CLOSE_AT_MS, UPPER_REOPEN_AT_MS, 1.0);
        let lower_lid =
            LOWER_LID_MAX * blink(t, BLINK_START_MS, LOWER_CLOSE_AT_MS, LOWER_REOPEN_AT_MS, 1.0);

        Self {
            mark_x,
            head_x,
            underline_x,
            head_alpha,
            underline_alpha,
            name_alpha: name_progress,
            name_x: NAME_SHIFT * (1.0 - name_progress),
            upper_lid,
            lower_lid,
        }
    }

    /// Pack a frame into the i64 returned by the JNI entry point.
    ///
    /// Channel layout (little-endian byte order):
    ///
    /// | byte | channel         | source                       |
    /// |------|-----------------|------------------------------|
    /// | 0    | mark_x          | `round(clamp(0, 255))`       |
    /// | 1    | head_alpha      | `unit_byte`                  |
    /// | 2    | underline_alpha | `unit_byte`                  |
    /// | 3    | name_alpha      | `unit_byte`                  |
    /// | 4    | name_x          | `round(clamp(0, 255))`       |
    /// | 5    | upper_lid       | `unit_byte`                  |
    /// | 6    | lower_lid       | `unit_byte`                  |
    ///
    /// Kotlin MUST decode with the same order.
    fn packed(self) -> i64 {
        let bytes = [
            self.mark_x.round().clamp(0.0, 255.0) as u8,
            unit_byte(self.head_alpha),
            unit_byte(self.underline_alpha),
            unit_byte(self.name_alpha),
            self.name_x.round().clamp(0.0, 255.0) as u8,
            unit_byte(self.upper_lid),
            unit_byte(self.lower_lid),
        ];
        bytes
            .iter()
            .enumerate()
            .fold(0i64, |packed, (index, byte)| {
                packed | ((*byte as i64) << (index * 8))
            })
    }

    /// Pack the "slide-in offsets" pair for the JNI entry point.
    ///
    /// Layout:  `head_x` in bits 0..=7, `underline_x` in bits 8..=15.
    ///
    /// - `head_x` is clamped to `[0, HEAD_SHIFT]` (30) then rounded.
    /// - `underline_x ∈ [UNDERLINE_SHIFT, 0] = [-12, 0]`; bias by 128 so it
    ///   lands in `[116, 128]`, then clamp to `[0, 255]` (defensive only).
    ///
    /// ⚠ `HEAD_SHIFT` here and `HEAD_SHIFT` in [`Frame::at`] must agree;
    /// otherwise mid-intro frames will be silently truncated.
    fn offsets_packed(self) -> i64 {
        (self.head_x.round().clamp(0.0, HEAD_SHIFT) as i64)
            | (((self.underline_x.round() + 128.0).clamp(0.0, 255.0) as i64) << 8)
    }
}

fn unit_byte(value: f32) -> u8 {
    (value.clamp(0.0, 1.0) * 255.0).round() as u8
}

/// Shape the blink curve.
///
/// Four segments, all relative to `start`:
///
/// ```text
/// [0, start)                          -> 0
/// [start, start + close_at)           -> ease-in to `maximum`
/// [start + close_at, start+reopen_at) -> hold at `maximum`
/// [start + reopen_at, start + TOTAL)  -> ease-out back to 0
/// ```
///
/// Callers MUST pass `close_at < reopen_at < BLINK_TOTAL_MS` (the last segment
/// divides by `BLINK_TOTAL_MS - reopen_at`).
fn blink(t: f32, start: f32, close_at: f32, reopen_at: f32, maximum: f32) -> f32 {
    if t < start {
        0.0
    } else if t < start + close_at {
        eased((t - start) / close_at, 0.45, 0.0, 0.55, 1.0) * maximum
    } else if t < start + reopen_at {
        maximum
    } else {
        (1.0 - eased(
            (t - start - reopen_at) / (BLINK_TOTAL_MS - reopen_at),
            0.3,
            0.0,
            0.3,
            1.0,
        )) * maximum
    }
}

fn eased(progress: f32, x1: f32, y1: f32, x2: f32, y2: f32) -> f32 {
    let x = progress.clamp(0.0, 1.0);
    if x == 0.0 || x == 1.0 {
        return x;
    }
    let mut low = 0.0;
    let mut high = 1.0;
    for _ in 0..16 {
        let t = (low + high) * 0.5;
        if cubic(t, x1, x2) < x {
            low = t;
        } else {
            high = t;
        }
    }
    cubic((low + high) * 0.5, y1, y2)
}

fn cubic(t: f32, p1: f32, p2: f32) -> f32 {
    3.0 * (1.0 - t).powi(2) * t * p1 + 3.0 * (1.0 - t) * t.powi(2) * p2 + t.powi(3)
}

#[no_mangle]
pub extern "system" fn Java_me_kanadex_versebox_brand_NativeVerseBoxLogo_frame(
    _env: *mut core::ffi::c_void,
    _receiver: *mut core::ffi::c_void,
    elapsed_ms: i64,
    reduced_motion: u8,
) -> i64 {
    Frame::at(elapsed_ms as f32, reduced_motion != 0).packed()
}

#[no_mangle]
pub extern "system" fn Java_me_kanadex_versebox_brand_NativeVerseBoxLogo_offsets(
    _env: *mut core::ffi::c_void,
    _receiver: *mut core::ffi::c_void,
    elapsed_ms: i64,
    reduced_motion: u8,
) -> i64 {
    Frame::at(elapsed_ms as f32, reduced_motion != 0).offsets_packed()
}

#[cfg(test)]
mod tests {
    use super::{blink, eased, Frame};

    #[test]
    fn lockup_enters_before_name_and_settles_on_the_html_timeline() {
        let start = Frame::at(0.0, false);
        assert_eq!(start.mark_x, 124.0);
        assert_eq!(start.head_alpha, 0.0);
        assert_eq!(start.head_x, 30.0);
        assert_eq!(start.underline_x, -12.0);
        assert_eq!(start.name_alpha, 0.0);

        let settled = Frame::at(1_400.0, false);
        assert_eq!(settled.mark_x, 0.0);
        assert_eq!(settled.head_alpha, 1.0);
        assert_eq!(settled.head_x, 0.0);
        assert_eq!(settled.underline_x, 0.0);
        assert_eq!(settled.name_alpha, 1.0);
    }

    #[test]
    fn eye_covers_close_once_after_the_lockup_enters() {
        assert_eq!(Frame::at(1_699.0, false).upper_lid, 0.0);
        assert_eq!(Frame::at(1_900.0, false).upper_lid, 1.0);
        assert_eq!(Frame::at(1_970.0, false).upper_lid, 1.0);
        assert_eq!(Frame::at(2_200.0, false).upper_lid, 0.0);
    }

    #[test]
    fn packed_offsets_keep_the_mark_parts_independent() {
        let start = Frame::at(0.0, false).offsets_packed() as u64;
        let settled = Frame::at(1_400.0, false).offsets_packed() as u64;
        assert_eq!(start & 0xff, 30);
        assert_eq!((start >> 8) & 0xff, 116);
        assert_eq!(settled & 0xff, 0);
        assert_eq!((settled >> 8) & 0xff, 128);
    }

    #[test]
    fn reduced_motion_skips_the_intro_and_blink() {
        let frame = Frame::at(0.0, true);
        assert_eq!(frame.mark_x, 0.0);
        assert_eq!(frame.head_alpha, 1.0);
        assert_eq!(frame.name_alpha, 1.0);
        assert_eq!(frame.upper_lid, 0.0);
    }

    // 保留原测试名与断言（对外契约）。下方新增的 `packed_frame_covers_all_seven_channels_exactly`
    // 才真正覆盖全部 7 个通道，且不修改此测试，避免破坏既有测试契约。
    #[test]
    fn packed_frame_preserves_all_seven_visual_channels() {
        let frame = Frame::at(1_920.0, false);
        let packed = frame.packed() as u64;
        assert_eq!((packed >> 40) & 0xff, 255);
        assert_eq!((packed >> 48) & 0xff, 140);
    }

    // ----------------------------------------------------------------------
    // New tests below — do NOT modify existing ones above.
    // ----------------------------------------------------------------------

    #[test]
    fn packed_frame_covers_all_seven_channels_exactly() {
        // t = 1920 is inside the upper-lid hold window; every channel is at a
        // well-defined value that exercises its byte.
        let frame = Frame::at(1_920.0, false);
        let packed = frame.packed() as u64;
        assert_eq!(packed & 0xff, 0, "mark_x");                       // 124 -> 0 by 1152ms
        assert_eq!((packed >> 8) & 0xff, 255, "head_alpha");          // 1.0
        assert_eq!((packed >> 16) & 0xff, 153, "underline_alpha");    // round(0.6 * 255)
        assert_eq!((packed >> 24) & 0xff, 255, "name_alpha");         // 1.0
        assert_eq!((packed >> 32) & 0xff, 0, "name_x");               // 12 -> 0 by 1344ms
        assert_eq!((packed >> 40) & 0xff, 255, "upper_lid");          // 1.0 (hold)
        assert_eq!((packed >> 48) & 0xff, 140, "lower_lid");          // round(0.55 * 255)
    }

    #[test]
    fn offsets_packed_encodes_mid_intro_values() {
        // t = 400 is inside the head / underline in-flight windows.
        let frame = Frame::at(400.0, false);
        let packed = frame.offsets_packed() as u64;
        let head_byte = (packed & 0xff) as u8;
        let under_byte = ((packed >> 8) & 0xff) as u8;
        // head_x ∈ [0, HEAD_SHIFT = 30]
        assert!(head_byte <= 30, "head byte = {head_byte}");
        // underline_x ∈ [-12, 0] -> biased byte ∈ [116, 128]
        assert!((116..=128).contains(&under_byte), "underline byte = {under_byte}");
    }

    #[test]
    fn blink_is_silent_before_start_and_zero_after_total() {
        // Before start: 0.
        assert_eq!(blink(0.0, 1_700.0, 200.0, 270.0, 1.0), 0.0);
        assert_eq!(blink(1_699.9, 1_700.0, 200.0, 270.0, 1.0), 0.0);
        // At start + BLINK_TOTAL_MS (== 2200): fully reopened.
        let end = blink(2_200.0, 1_700.0, 200.0, 270.0, 1.0);
        assert!(end.abs() < 1e-6, "blink at end = {end}");
    }

    #[test]
    fn eased_is_identity_for_linear_cubic_bezier() {
        // cubic-bezier(0, 0, 1, 1) is mathematically the identity.
        for i in 0..=100 {
            let x = i as f32 / 100.0;
            let y = eased(x, 0.0, 0.0, 1.0, 1.0);
            assert!((y - x).abs() < 2e-3, "eased({x}) = {y}, expected ≈ {x}");
        }
    }

    #[test]
    fn frame_is_bit_stable_past_intro_end() {
        // INTRO_END clamps elapsed time, so any t >= 2200 collapses to t = 2200.
        let a = Frame::at(2_200.0, false);
        let b = Frame::at(99_999.0, false);
        assert_eq!(a, b);
    }
}
