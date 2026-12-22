//! Zero-dependency raw JNI FFI bridge for `com.lyricsync.app.lyrics.nativecore.RustLyricsCore`.
//!
//! Uses UTF-8 `byte[]` (`jbyteArray`) across JNI to avoid Modified UTF-8 issues with
//! supplementary Unicode characters and keep the stripped native `.so` ultra-small.
//!
//! JNI vtable indices verified against Android NDK 27 `jni.h` (stable since JDK 1.1):
//! - 171: `GetArrayLength`
//! - 176: `NewByteArray`
//! - 200: `GetByteArrayRegion`
//! - 208: `SetByteArrayRegion`

use std::ffi::c_void;

use crate::{inflate, matcher, parser};

pub type JniEnv = *const *const *const c_void;
pub type JClass = *mut c_void;
pub type JByteArray = *mut c_void;
pub type JInt = i32;
pub type JLong = i64;
pub type JDouble = f64;
pub type JBoolean = u8;

type GetArrayLengthFn = unsafe extern "C" fn(env: JniEnv, array: JByteArray) -> JInt;
type NewByteArrayFn = unsafe extern "C" fn(env: JniEnv, len: JInt) -> JByteArray;
type GetByteArrayRegionFn =
    unsafe extern "C" fn(env: JniEnv, array: JByteArray, start: JInt, len: JInt, buf: *mut i8);
type SetByteArrayRegionFn =
    unsafe extern "C" fn(env: JniEnv, array: JByteArray, start: JInt, len: JInt, buf: *const i8);

const IDX_GET_ARRAY_LENGTH: usize = 171;
const IDX_NEW_BYTE_ARRAY: usize = 176;
const IDX_GET_BYTE_ARRAY_REGION: usize = 200;
const IDX_SET_BYTE_ARRAY_REGION: usize = 208;

unsafe fn read_byte_array(env: JniEnv, arr: JByteArray) -> Option<Vec<u8>> {
    if env.is_null() || arr.is_null() {
        return None;
    }
    let vtable = *env;
    if vtable.is_null() {
        return None;
    }
    let get_len: GetArrayLengthFn = std::mem::transmute(*vtable.add(IDX_GET_ARRAY_LENGTH));
    let len = get_len(env, arr);
    if len <= 0 {
        return Some(Vec::new());
    }
    let ulen = len as usize;
    let mut out = vec![0u8; ulen];
    let get_region: GetByteArrayRegionFn =
        std::mem::transmute(*vtable.add(IDX_GET_BYTE_ARRAY_REGION));
    get_region(env, arr, 0, len, out.as_mut_ptr() as *mut i8);
    Some(out)
}

unsafe fn read_utf8(env: JniEnv, arr: JByteArray) -> String {
    match read_byte_array(env, arr) {
        Some(bytes) => String::from_utf8(bytes).unwrap_or_else(|e| {
            String::from_utf8_lossy(e.as_bytes()).into_owned()
        }),
        None => String::new(),
    }
}

unsafe fn write_byte_array(env: JniEnv, data: &[u8]) -> JByteArray {
    if env.is_null() || data.len() > (i32::MAX as usize) {
        return std::ptr::null_mut();
    }
    let vtable = *env;
    if vtable.is_null() {
        return std::ptr::null_mut();
    }
    let new_arr: NewByteArrayFn = std::mem::transmute(*vtable.add(IDX_NEW_BYTE_ARRAY));
    let len = data.len() as JInt;
    let arr = new_arr(env, len);
    if arr.is_null() {
        return std::ptr::null_mut();
    }
    if len > 0 {
        let set_region: SetByteArrayRegionFn =
            std::mem::transmute(*vtable.add(IDX_SET_BYTE_ARRAY_REGION));
        set_region(env, arr, 0, len, data.as_ptr() as *const i8);
    }
    arr
}

#[no_mangle]
pub extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeVersion(
    _env: JniEnv,
    _cls: JClass,
) -> JInt {
    100
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeDetectFormat(
    env: JniEnv,
    _cls: JClass,
    raw_utf8: JByteArray,
) -> JInt {
    let text = read_utf8(env, raw_utf8);
    parser::detect_format(&text) as JInt
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeParse(
    env: JniEnv,
    _cls: JClass,
    raw_utf8: JByteArray,
    format_code: JInt,
) -> JByteArray {
    let text = read_utf8(env, raw_utf8);
    let doc = parser::parse(&text, format_code.clamp(0, 255) as u8);
    let encoded = doc.encode_binary();
    write_byte_array(env, &encoded)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeDecryptKrc(
    env: JniEnv,
    _cls: JClass,
    raw_krc: JByteArray,
) -> JByteArray {
    let Some(bytes) = read_byte_array(env, raw_krc) else {
        return std::ptr::null_mut();
    };
    match inflate::decrypt_krc(&bytes) {
        Ok(plain) => write_byte_array(env, &plain),
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeDecryptAndParseKrc(
    env: JniEnv,
    _cls: JClass,
    raw_krc: JByteArray,
) -> JByteArray {
    let Some(bytes) = read_byte_array(env, raw_krc) else {
        return std::ptr::null_mut();
    };
    let Ok(plain) = inflate::decrypt_krc(&bytes) else {
        return std::ptr::null_mut();
    };
    let text = String::from_utf8_lossy(&plain);
    let doc = parser::parse_krc(&text);
    let encoded = doc.encode_binary();
    write_byte_array(env, &encoded)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeScoreCandidate(
    env: JniEnv,
    _cls: JClass,
    q_title: JByteArray,
    aliases_nul_sep: JByteArray,
    q_artist: JByteArray,
    q_duration_ms: JLong,
    c_title: JByteArray,
    c_artist: JByteArray,
    c_duration_ms: JLong,
) -> JDouble {
    let qt = read_utf8(env, q_title);
    let al_raw = read_utf8(env, aliases_nul_sep);
    let qa = read_utf8(env, q_artist);
    let ct = read_utf8(env, c_title);
    let ca = read_utf8(env, c_artist);
    let aliases: Vec<&str> = if al_raw.is_empty() {
        Vec::new()
    } else {
        al_raw.split('\0').filter(|s| !s.is_empty()).collect()
    };
    matcher::score_candidate(&qt, &aliases, &qa, q_duration_ms, &ct, &ca, c_duration_ms)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeTitleSimilarity(
    env: JniEnv,
    _cls: JClass,
    a: JByteArray,
    b: JByteArray,
) -> JDouble {
    let sa = read_utf8(env, a);
    let sb = read_utf8(env, b);
    matcher::title_similarity(&sa, &sb)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeArtistSimilarity(
    env: JniEnv,
    _cls: JClass,
    a: JByteArray,
    b: JByteArray,
) -> JDouble {
    let sa = read_utf8(env, a);
    let sb = read_utf8(env, b);
    matcher::artist_similarity(&sa, &sb)
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeIsOtherVersion(
    env: JniEnv,
    _cls: JClass,
    query: JByteArray,
    candidate: JByteArray,
) -> JBoolean {
    let sq = read_utf8(env, query);
    let sc = read_utf8(env, candidate);
    u8::from(matcher::is_other_version(&sq, &sc))
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeNormalize(
    env: JniEnv,
    _cls: JClass,
    s: JByteArray,
) -> JByteArray {
    let input = read_utf8(env, s);
    let norm = matcher::normalize(&input);
    write_byte_array(env, norm.as_bytes())
}

#[no_mangle]
pub unsafe extern "C" fn Java_com_lyricsync_app_lyrics_nativecore_RustLyricsCore_nativeIsJunkLine(
    env: JniEnv,
    _cls: JClass,
    line: JByteArray,
    title: JByteArray,
    seen: JInt,
    index: JInt,
) -> JBoolean {
    let sl = read_utf8(env, line);
    let st = read_utf8(env, title);
    u8::from(parser::is_junk_line(&sl, &st, seen, index))
}
