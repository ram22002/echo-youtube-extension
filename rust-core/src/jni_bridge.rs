use jni::objects::{JClass, JObjectArray, JString};
use jni::sys::{jboolean, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use crate::{artist_utils, cookie, hls, json_utils, spoof_client, thumbnail, token_policy};

fn get_string(env: &mut JNIEnv, input: &JString) -> Option<String> {
    if input.is_null() {
        return None;
    }
    env.get_string(input).ok().map(Into::into)
}

fn new_jstring<'a>(env: &mut JNIEnv<'a>, s: &str) -> jni::sys::jstring {
    env.new_string(s)
        .map(|js| js.into_raw())
        .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_parseCookiesJson(
    mut env: JNIEnv,
    _class: JClass,
    cookie_str: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &cookie_str).unwrap_or_default();
    let parsed = cookie::parse_cookies(&raw);
    let json = json_utils::encode_string_pairs(parsed.entries());
    new_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_mergeCookies(
    mut env: JNIEnv,
    _class: JClass,
    existing_cookie: JString,
    set_cookie_headers: JObjectArray,
) -> jni::sys::jstring {
    let existing = get_string(&mut env, &existing_cookie).unwrap_or_default();
    let mut headers = Vec::new();
    if !set_cookie_headers.is_null() {
        if let Ok(len) = env.get_array_length(&set_cookie_headers) {
            for idx in 0..len {
                if let Ok(obj) = env.get_object_array_element(&set_cookie_headers, idx) {
                    let jstr = JString::from(obj);
                    if let Some(s) = get_string(&mut env, &jstr) {
                        headers.push(s);
                    }
                }
            }
        }
    }
    let merged = cookie::merge_cookies(&existing, &headers);
    new_jstring(&mut env, &merged)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_generateSapisidHash(
    mut env: JNIEnv,
    _class: JClass,
    sapisid: JString,
    origin: JString,
) -> jni::sys::jstring {
    let sapisid = get_string(&mut env, &sapisid).unwrap_or_default();
    let origin = get_string(&mut env, &origin).unwrap_or_default();
    let hash = cookie::generate_sapisid_hash(&sapisid, &origin, None);
    new_jstring(&mut env, &hash)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_generateDynamicAuthHeader(
    mut env: JNIEnv,
    _class: JClass,
    cookie_str: JString,
    origin: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &cookie_str).unwrap_or_default();
    let origin = get_string(&mut env, &origin).unwrap_or_default();
    let auth = cookie::generate_dynamic_auth_header(&raw, &origin, None);
    new_jstring(&mut env, &auth)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_hasValidSapisid(
    mut env: JNIEnv,
    _class: JClass,
    cookie_str: JString,
) -> jboolean {
    let raw = get_string(&mut env, &cookie_str).unwrap_or_default();
    if cookie::has_valid_sapisid(&raw) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_requiresStreamToken(
    mut env: JNIEnv,
    _class: JClass,
    client_name: JString,
) -> jboolean {
    let name = get_string(&mut env, &client_name).unwrap_or_default();
    if token_policy::requires_stream_token(&name) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_requiresSignatureTimestamp(
    mut env: JNIEnv,
    _class: JClass,
    client_name: JString,
) -> jboolean {
    let name = get_string(&mut env, &client_name).unwrap_or_default();
    if token_policy::requires_signature_timestamp(&name) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_withPoToken(
    mut env: JNIEnv,
    _class: JClass,
    raw_url: JString,
    token: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &raw_url).unwrap_or_default();
    let tok = get_string(&mut env, &token);
    let result = token_policy::with_po_token(&raw, tok.as_deref());
    new_jstring(&mut env, &result)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_normalizedPoTokenBaseUrl(
    mut env: JNIEnv,
    _class: JClass,
    raw: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &raw).unwrap_or_default();
    match token_policy::normalized_po_token_base_url(&raw) {
        Some(url) => new_jstring(&mut env, &url),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_redactedStreamUrl(
    mut env: JNIEnv,
    _class: JClass,
    raw_url: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &raw_url).unwrap_or_default();
    let redacted = token_policy::redacted_stream_url(&raw);
    new_jstring(&mut env, &redacted)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_upgradeThumbnailUrl(
    mut env: JNIEnv,
    _class: JClass,
    raw_url: JString,
    high_quality: jboolean,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &raw_url).unwrap_or_default();
    let upgraded = thumbnail::upgrade_thumbnail_url(&raw, high_quality != JNI_FALSE);
    new_jstring(&mut env, &upgraded)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_cleanArtistName(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &name).unwrap_or_default();
    let clean = artist_utils::clean_artist_name(&raw);
    new_jstring(&mut env, &clean)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_isArtistDelimiter(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jboolean {
    let raw = get_string(&mut env, &text).unwrap_or_default();
    if artist_utils::is_delimiter(&raw) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_isMetadataRun(
    mut env: JNIEnv,
    _class: JClass,
    text: JString,
) -> jboolean {
    let raw = get_string(&mut env, &text).unwrap_or_default();
    if artist_utils::is_metadata_run(&raw) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_shouldSplitArtist(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jboolean {
    let raw = get_string(&mut env, &name).unwrap_or_default();
    if artist_utils::should_split_artist(&raw) {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_splitArtistNamesJson(
    mut env: JNIEnv,
    _class: JClass,
    name: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &name).unwrap_or_default();
    let names = artist_utils::split_artist_names(&raw);
    let json = json_utils::encode_string_array(&names);
    new_jstring(&mut env, &json)
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_buildClientContextJson(
    mut env: JNIEnv,
    _class: JClass,
    client_id: JString,
    visitor_id: JString,
) -> jni::sys::jstring {
    let id = get_string(&mut env, &client_id).unwrap_or_default();
    let visitor = get_string(&mut env, &visitor_id);
    match spoof_client::build_client_context_json(&id, visitor.as_deref()) {
        Some(json) => new_jstring(&mut env, &json),
        None => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_dev_brahmkshatriya_echo_extension_rust_RustCore_sortHlsMasterPlaylist(
    mut env: JNIEnv,
    _class: JClass,
    m3u8_content: JString,
) -> jni::sys::jstring {
    let raw = get_string(&mut env, &m3u8_content).unwrap_or_default();
    let sorted = hls::sort_hls_master_playlist(&raw);
    new_jstring(&mut env, &sorted)
}
