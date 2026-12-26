//! Stateless JNI boundary. No Android object or thread-local JNIEnv is retained.
#![deny(unsafe_op_in_unsafe_fn)]

use jni_sys::{jboolean, jclass, jint, jintArray, JNIEnv, JNI_FALSE};
use std::{panic::catch_unwind, ptr};

// Limit diagnostics on pathological snapshots. Java playback remains independent.
const MAX_ENTRIES: jint = 1_000_000;

#[no_mangle]
pub extern "system" fn Java_car_salt_player_RustBridge_protocolVersion(
    _: *mut JNIEnv,
    _: jclass,
) -> jint {
    1
}

/// Returns [cursor, manual next, natural next], or null on invalid input.
///
/// # Safety
/// Invoked by the JVM with a valid environment for this thread and a local
/// reference to a Java int[] (possibly null). No JNI call follows a pending
/// exception. The VM retains ownership of the input and the result.
#[no_mangle]
pub unsafe extern "system" fn Java_car_salt_player_RustBridge_preview(
    env: *mut JNIEnv,
    _: jclass,
    size: jint,
    index: jint,
    mode: jint,
    pending: jboolean,
    revision_hash: jint,
    order: jintArray,
) -> jintArray {
    if order.is_null() || !(0..=MAX_ENTRIES).contains(&size) || index < 0 {
        return ptr::null_mut();
    }
    catch_unwind(|| {
        // SAFETY: the JVM provides a valid JNI function table for this call.
        let jni = unsafe { &**env };
        let exception = jni.ExceptionCheck?;
        let len = jni.GetArrayLength?;
        let read = jni.GetIntArrayRegion?;
        let create = jni.NewIntArray?;
        let write = jni.SetIntArrayRegion?;
        // SAFETY: order is non-null. Check the actual length before copying.
        if unsafe { len(env, order) } != size {
            return None;
        }
        let mut snapshot = Vec::<i32>::new();
        snapshot.try_reserve_exact(size as usize).ok()?;
        snapshot.resize(size as usize, 0);
        if size != 0 {
            // SAFETY: the vector contains exactly size initialized elements.
            unsafe {
                read(env, order, 0, size, snapshot.as_mut_ptr());
                if exception(env) != JNI_FALSE {
                    return None;
                }
            }
        }
        let result = player_core::preview(
            snapshot.len(),
            index as usize,
            mode,
            pending != JNI_FALSE,
            revision_hash,
            &snapshot,
        )
        .ok()?;
        let count = result.len() as jint;
        // SAFETY: the result stays live for the duration of the copy.
        unsafe {
            let output = create(env, count);
            if output.is_null() {
                return None;
            }
            write(env, output, 0, count, result.as_ptr());
            (exception(env) == JNI_FALSE).then_some(output)
        }
    })
    .ok()
    .flatten()
    .unwrap_or(ptr::null_mut())
}
