//! Stateless JNI boundary. No Android object or thread-local JNIEnv is retained.
#![deny(unsafe_op_in_unsafe_fn)]

use jni_sys::{jboolean, jclass, jint, jintArray, jlong, JNIEnv, JNI_FALSE};
use std::{
    ops::RangeInclusive,
    panic::{catch_unwind, UnwindSafe},
    ptr,
};

// Bound copies of live orders before allocating native memory.
const MAX_ENTRIES: jint = 1_000_000;

#[no_mangle]
pub extern "system" fn Java_car_salt_player_RustBridge_protocolVersion(
    _: *mut JNIEnv,
    _: jclass,
) -> jint {
    5
}

/// Pure scalar decision. Android retains the player and any storage probe.
#[no_mangle]
pub extern "system" fn Java_car_salt_player_RustBridge_completionAction(
    _: *mut JNIEnv,
    _: jclass,
    flags: jint,
    position: jint,
    duration: jint,
    availability: jint,
) -> jint {
    player_core::completion_action(flags, position, duration, availability)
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
    // SAFETY: this native method receives its arguments directly from the JVM.
    unsafe {
        map_order(env, size, index, order, |snapshot, current| {
            player_core::preview(
                snapshot.len(),
                current,
                mode,
                pending != JNI_FALSE,
                revision_hash,
                snapshot,
            )
            .ok()
        })
    }
}

/// Returns [cursor, manual next, natural next, previous], or null on invalid input.
///
/// # Safety
/// The JVM supplies the current thread's environment and a local int[] or null.
/// Neither is retained.
#[no_mangle]
pub unsafe extern "system" fn Java_car_salt_player_RustBridge_navigation(
    env: *mut JNIEnv,
    _: jclass,
    size: jint,
    index: jint,
    mode: jint,
    pending: jboolean,
    revision_hash: jint,
    order: jintArray,
    history_tail: jint,
) -> jintArray {
    // SAFETY: this native method receives its arguments directly from the JVM.
    unsafe {
        map_order(env, size, index, order, |snapshot, current| {
            player_core::navigation(
                snapshot.len(),
                current,
                mode,
                pending != JNI_FALSE,
                revision_hash,
                snapshot,
                history_tail,
            )
            .ok()
        })
    }
}

/// # Safety
/// The caller must meet the JNI reference requirements of map_array.
unsafe fn map_order<T: AsRef<[jint]>>(
    env: *mut JNIEnv,
    size: jint,
    index: jint,
    order: jintArray,
    run: impl FnOnce(&[jint], usize) -> Option<T> + UnwindSafe,
) -> jintArray {
    if !(0..=MAX_ENTRIES).contains(&size) || index < 0 {
        return ptr::null_mut();
    }
    // SAFETY: pass through the same environment and reference, requiring exact length.
    unsafe {
        map_array(env, order, size..=size, move |input| {
            run(input, index as usize)
        })
    }
}

/// Returns a new packed snapshot, or null for malformed or unsupported steps.
///
/// # Safety
/// Invoked by the JVM with the current thread's environment and a valid local
/// int[] reference or null. Neither is retained.
#[no_mangle]
pub unsafe extern "system" fn Java_car_salt_player_RustBridge_transition(
    env: *mut JNIEnv,
    _: jclass,
    op: jint,
    argument: jint,
    revision_hash: jint,
    before: jintArray,
) -> jintArray {
    let lengths = 5..=player_core::MAX_TRANSITION_WORDS as jint;
    // SAFETY: this native method receives its arguments directly from the JVM.
    unsafe {
        map_array(env, before, lengths, |snapshot| {
            player_core::transition(op, argument, revision_hash, snapshot)
        })
    }
}

/// Returns the result of a seeded shuffle or replacement on a live snapshot.
///
/// # Safety
/// Invoked by the JVM with the current thread's environment and a valid local
/// int[] reference or null. Neither is retained.
#[no_mangle]
pub unsafe extern "system" fn Java_car_salt_player_RustBridge_reorder(
    env: *mut JNIEnv,
    _: jclass,
    op: jint,
    argument: jint,
    new_size: jint,
    revision_hash: jint,
    seed: jlong,
    before: jintArray,
) -> jintArray {
    let lengths = 5..=player_core::MAX_TRANSITION_WORDS as jint;
    // SAFETY: this native method receives its arguments directly from the JVM.
    unsafe {
        map_array(env, before, lengths, |snapshot| {
            player_core::reorder(op, argument, new_size, revision_hash, seed, snapshot)
        })
    }
}

/// # Safety
/// The caller must supply a thread-local JNI environment and a valid int[]
/// reference, or null. Copy the input before running any queue logic.
unsafe fn map_array<T: AsRef<[jint]>>(
    env: *mut JNIEnv,
    input: jintArray,
    lengths: RangeInclusive<jint>,
    run: impl FnOnce(&[jint]) -> Option<T> + UnwindSafe,
) -> jintArray {
    if env.is_null() || input.is_null() {
        return ptr::null_mut();
    }
    catch_unwind(move || {
        // SAFETY: the JVM provides a valid JNI function table for this call.
        let jni = unsafe { (*env).as_ref()? };
        let exception = jni.ExceptionCheck?;
        let len = jni.GetArrayLength?;
        let read = jni.GetIntArrayRegion?;
        let create = jni.NewIntArray?;
        let write = jni.SetIntArrayRegion?;
        // SAFETY: input is a non-null array. Bound allocation before copying.
        let size = unsafe {
            if exception(env) != JNI_FALSE {
                return None;
            }
            len(env, input)
        };
        if unsafe { exception(env) } != JNI_FALSE || !lengths.contains(&size) {
            return None;
        }
        let mut snapshot = Vec::<i32>::new();
        snapshot.try_reserve_exact(size as usize).ok()?;
        snapshot.resize(size as usize, 0);
        if size != 0 {
            // SAFETY: the vector contains exactly size initialized elements.
            unsafe {
                read(env, input, 0, size, snapshot.as_mut_ptr());
                if exception(env) != JNI_FALSE {
                    return None;
                }
            }
        }
        let result = run(&snapshot)?;
        let result = result.as_ref();
        let count = jint::try_from(result.len()).ok()?;
        // SAFETY: the result stays live for the duration of the copy.
        unsafe {
            let output = create(env, count);
            if output.is_null() || exception(env) != JNI_FALSE {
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
