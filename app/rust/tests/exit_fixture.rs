//! Host-only fixture for QueueExitCheck. The handshake terminates only its child JVM.
use std::ffi::c_void;

#[cfg(target_os = "android")]
compile_error!("The JNI exit fixture must never be built for Android");

#[no_mangle]
pub extern "system" fn Java_car_salt_player_RustBridge_protocolVersion(
    _: *mut c_void,
    _: *mut c_void,
) -> i32 {
    std::process::exit(86)
}
