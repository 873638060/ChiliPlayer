//! Host-only fixture. A version mismatch must stop diagnostics before any preview call.
use std::ffi::c_void;

#[no_mangle]
pub extern "system" fn Java_car_salt_player_RustBridge_protocolVersion(
    _: *mut c_void,
    _: *mut c_void,
) -> i32 {
    if cfg!(protocol4) { 4 } else { 2 }
}
