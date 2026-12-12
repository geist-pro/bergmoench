// Copyright: Kartei contributors
// License: GNU AGPL, version 3 or later; http://www.gnu.org/licenses/agpl.html

//! C interface to Anki's backend. Every call is a protobuf message in and a
//! protobuf message out, addressed by (service, method) index, exactly as
//! Anki's own Python bridge does it.

pub mod exam;

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::slice;

use prost::Message;

use anki::backend::init_backend;
use anki::backend::Backend;

/// Bytes owned by Rust. Free with `kartei_free`. `ok` is false when the bytes
/// are an error (a UTF-8 message from `kartei_open`, an encoded
/// `anki.backend.BackendError` from `kartei_command`).
#[repr(C)]
pub struct KarteiBytes {
    pub ptr: *mut u8,
    pub len: usize,
    pub ok: bool,
}

fn out(bytes: Vec<u8>, ok: bool) -> KarteiBytes {
    let boxed = bytes.into_boxed_slice();
    let len = boxed.len();
    KarteiBytes { ptr: Box::into_raw(boxed) as *mut u8, len, ok }
}

unsafe fn input<'a>(ptr: *const u8, len: usize) -> &'a [u8] {
    if ptr.is_null() || len == 0 { &[] } else { slice::from_raw_parts(ptr, len) }
}

/// An encoded `anki.backend.BackendError`, for failures that happen outside Anki's own error handling.
fn backend_error(message: String) -> Vec<u8> {
    anki_proto::backend::BackendError {
        message,
        kind: anki_proto::backend::backend_error::Kind::AnkidroidPanicError as i32,
        ..Default::default()
    }
    .encode_to_vec()
}

/// Run `f`, turning a panic into an encoded error. A panic must not cross the C or JNI boundary: that
/// aborts the whole app, so one bad card or a bug in Anki would close it without a word.
fn guarded(f: impl FnOnce() -> Result<Vec<u8>, Vec<u8>>) -> Result<Vec<u8>, Vec<u8>> {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or_else(|panic| {
        let why = panic
            .downcast_ref::<&str>()
            .map(|s| s.to_string())
            .or_else(|| panic.downcast_ref::<String>().cloned())
            .unwrap_or_else(|| "unknown".into());
        Err(backend_error(format!("Anki's backend failed unexpectedly: {why}")))
    })
}

fn run(backend: *const Backend, service: u32, method: u32, data: &[u8]) -> Result<Vec<u8>, Vec<u8>> {
    if backend.is_null() {
        return Err(backend_error("The collection is not open.".into()));
    }
    // SAFETY: the caller guarantees a non-null handle came from kartei_open and is not closed.
    guarded(|| unsafe { &*backend }.run_service_method(service, method, data))
}

/// Create a backend from an encoded `anki.backend.BackendInit`. On failure
/// returns null and, if `err` is not null, writes the message there.
///
/// # Safety
/// `init` must point to `len` readable bytes; `err` must be null or writable.
#[no_mangle]
pub unsafe extern "C" fn kartei_open(init: *const u8, len: usize, err: *mut KarteiBytes) -> *mut Backend {
    let bytes = input(init, len);
    let opened = catch_unwind(|| init_backend(bytes)).unwrap_or_else(|_| Err("Anki's backend failed to start".into()));
    match opened {
        Ok(backend) => Box::into_raw(Box::new(backend)),
        Err(msg) => {
            if !err.is_null() {
                *err = out(msg.into_bytes(), false);
            }
            std::ptr::null_mut()
        }
    }
}

/// Run one backend method. Blocks; call it off the main thread. A null
/// `backend` or a panic inside Anki comes back as an encoded error.
///
/// # Safety
/// `backend` must be null or come from `kartei_open` and not be closed; `data`
/// must point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn kartei_command(backend: *const Backend, service: u32, method: u32, data: *const u8, len: usize) -> KarteiBytes {
    match run(backend, service, method, input(data, len)) {
        Ok(bytes) => out(bytes, true),
        Err(bytes) => out(bytes, false),
    }
}

/// # Safety
/// `bytes` must come from this library and be freed once.
#[no_mangle]
pub unsafe extern "C" fn kartei_free(bytes: KarteiBytes) {
    if !bytes.ptr.is_null() {
        drop(Box::from_raw(slice::from_raw_parts_mut(bytes.ptr, bytes.len)));
    }
}

/// # Safety
/// `backend` must come from `kartei_open` and not be used afterwards.
#[no_mangle]
pub unsafe extern "C" fn kartei_close(backend: *mut Backend) {
    if !backend.is_null() {
        drop(Box::from_raw(backend));
    }
}

/// Cap the answer states (encoded `anki.scheduler.SchedulingStates`) for an exam `days_left` days away.
/// Returns the re-encoded states; on bad input returns the input unchanged with ok = false.
///
/// # Safety
/// `data` must point to `len` readable bytes.
#[no_mangle]
pub unsafe extern "C" fn kartei_cap_states(data: *const u8, len: usize, days_left: i32) -> KarteiBytes {
    let bytes = input(data, len);
    match guarded(|| cap(bytes, days_left)) {
        Ok(capped) => out(capped, true),
        Err(_) => out(bytes.to_vec(), false),
    }
}

fn cap(bytes: &[u8], days_left: i32) -> Result<Vec<u8>, Vec<u8>> {
    match anki_proto::scheduler::SchedulingStates::decode(bytes) {
        Ok(states) => Ok(exam::cap_states(states, days_left).encode_to_vec()),
        Err(_) => Err(Vec::new()),
    }
}

/// Version of the Anki backend this library was built from.
#[no_mangle]
pub extern "C" fn kartei_anki_version() -> KarteiBytes {
    out(anki::version::version().as_bytes().to_vec(), true)
}

/// JNI entry points for `app.kartei.core.Native`. `command` returns one status
/// byte (1 = ok, 0 = encoded BackendError) followed by the payload. When the JVM
/// itself fails (a byte array cannot be read or allocated) a Java exception is
/// already pending; these functions then return at once, and Kotlin sees the exception.
#[cfg(target_os = "android")]
mod android {
    use jni::objects::{JByteArray, JClass, JString};
    use jni::sys::{jint, jlong};
    use jni::JNIEnv;

    use super::*;

    #[no_mangle]
    pub extern "system" fn Java_app_kartei_core_Native_open<'l>(env: JNIEnv<'l>, _class: JClass<'l>, init: JByteArray<'l>) -> jlong {
        let Ok(bytes) = env.convert_byte_array(&init) else { return 0 };
        match catch_unwind(|| init_backend(&bytes)) {
            Ok(Ok(backend)) => Box::into_raw(Box::new(backend)) as jlong,
            _ => 0,
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_app_kartei_core_Native_command<'l>(mut env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong, service: jint, method: jint, input: JByteArray<'l>) -> JByteArray<'l> {
        let Ok(bytes) = env.convert_byte_array(&input) else { return JByteArray::default() };
        // Kotlin never passes a closed handle (Backend guards it); a 0 still must not be dereferenced.
        let (status, payload) = match run(handle as *const Backend, service as u32, method as u32, &bytes) {
            Ok(out) => (1u8, out),
            Err(err) => (0u8, err),
        };
        let mut framed = Vec::with_capacity(payload.len() + 1);
        framed.push(status);
        framed.extend_from_slice(&payload);
        env.byte_array_from_slice(&framed).unwrap_or_else(|_| {
            if !env.exception_check().unwrap_or(true) {
                let _ = env.throw_new("java/lang/OutOfMemoryError", "kartei: result array");
            }
            JByteArray::default()
        })
    }

    #[no_mangle]
    pub extern "system" fn Java_app_kartei_core_Native_capStates<'l>(env: JNIEnv<'l>, _class: JClass<'l>, states: JByteArray<'l>, days_left: jint) -> JByteArray<'l> {
        let Ok(bytes) = env.convert_byte_array(&states) else { return JByteArray::default() };
        let capped = guarded(|| cap(&bytes, days_left)).unwrap_or(bytes);
        env.byte_array_from_slice(&capped).unwrap_or_default()
    }

    #[no_mangle]
    pub extern "system" fn Java_app_kartei_core_Native_version<'l>(env: JNIEnv<'l>, _class: JClass<'l>) -> JString<'l> {
        env.new_string(anki::version::version()).unwrap_or_default()
    }

    #[no_mangle]
    pub extern "system" fn Java_app_kartei_core_Native_close<'l>(_env: JNIEnv<'l>, _class: JClass<'l>, handle: jlong) {
        if handle != 0 {
            // Dropping closes the collection; a panic there must not take the app down either.
            let _ = catch_unwind(|| unsafe { drop(Box::from_raw(handle as *mut Backend)) });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn error_message(bytes: KarteiBytes) -> String {
        assert!(!bytes.ok);
        let slice = unsafe { input(bytes.ptr, bytes.len) }.to_vec();
        unsafe { kartei_free(bytes) };
        anki_proto::backend::BackendError::decode(slice.as_slice()).unwrap().message
    }

    #[test]
    fn a_null_backend_is_an_error_not_a_crash() {
        let r = unsafe { kartei_command(std::ptr::null(), 0, 0, std::ptr::null(), 0) };
        assert!(error_message(r).contains("not open"));
    }

    #[test]
    fn a_panic_becomes_an_error() {
        let r = guarded(|| -> Result<Vec<u8>, Vec<u8>> { panic!("boom") });
        let (ok, bytes) = match r { Ok(b) => (true, b), Err(b) => (false, b) };
        assert!(!ok);
        let msg = anki_proto::backend::BackendError::decode(bytes.as_slice()).unwrap().message;
        assert!(msg.contains("boom"), "{msg}");
    }
}
