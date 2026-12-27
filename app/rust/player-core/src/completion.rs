//! A completion notification and a later storage probe use the same decision.
//! Android supplies fresh playback flags at each step and performs all I/O.

const CURRENT: i32 = 1;
const WANT: i32 = 2;
const FOCUS_PAUSED: i32 = 4;
const LOCAL: i32 = 8;
const CLOSED: i32 = 16;
const READY: i32 = 32;
const REQUIRED: i32 = CURRENT | WANT | READY;
const BLOCKED: i32 = FOCUS_PAUSED | CLOSED;
const KNOWN: i32 = REQUIRED | BLOCKED | LOCAL;
const TOLERANCE_MS: i32 = 5_000;

/// Protocol 4: -1 rejects malformed input, 0 ignores a stale or blocked event,
/// 1 advances normally, 2 requests a local read probe and 3 preserves progress.
/// Availability is -1 before probing, 0 if unreadable and 1 if readable.
pub fn completion_action(flags: i32, position: i32, duration: i32, availability: i32) -> i32 {
    if flags & !KNOWN != 0 || !(-1..=1).contains(&availability) {
        return -1;
    }
    if flags & REQUIRED != REQUIRED || flags & BLOCKED != 0 {
        return 0;
    }
    // Subtract from a validated duration, never from an arbitrary signed position.
    let premature = flags & LOCAL != 0
        && duration > TOLERANCE_MS
        && position >= 0
        && position < duration - TOLERANCE_MS;
    if !premature {
        return 1;
    }
    match availability {
        -1 => 2,
        0 => 3,
        _ => 1,
    }
}
