use sha1::{Digest, Sha1};
use std::time::{SystemTime, UNIX_EPOCH};

/// Ordered key-value store preserving insertion order while overwriting duplicate keys,
/// matching Kotlin's `LinkedHashMap` semantics in `CookieParser`.
#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct OrderedCookies {
    entries: Vec<(String, String)>,
}

impl OrderedCookies {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn insert(&mut self, key: String, value: String) {
        if let Some(existing) = self.entries.iter_mut().find(|(k, _)| k == &key) {
            existing.1 = value;
        } else {
            self.entries.push((key, value));
        }
    }

    pub fn get(&self, key: &str) -> Option<&str> {
        self.entries
            .iter()
            .find(|(k, _)| k == key)
            .map(|(_, v)| v.as_str())
    }

    pub fn entries(&self) -> &[(String, String)] {
        &self.entries
    }
}

/// Parses a `Cookie` header string (e.g. `"a=1; b=2"`) into ordered key-value pairs.
pub fn parse_cookies(cookie: &str) -> OrderedCookies {
    let mut map = OrderedCookies::new();
    for part in cookie.split(';') {
        let trimmed = part.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Some(eq_idx) = trimmed.find('=') {
            let key = trimmed[..eq_idx].trim();
            let val = trimmed[eq_idx + 1..].trim();
            map.insert(key.to_string(), val.to_string());
        }
    }
    map
}

/// Serializes ordered cookies back into a `Cookie` header string.
pub fn serialize_cookies(cookies: &OrderedCookies) -> String {
    let cap: usize = cookies
        .entries()
        .iter()
        .map(|(k, v)| k.len() + v.len() + 3)
        .sum();
    let mut out = String::with_capacity(cap);
    for (idx, (k, v)) in cookies.entries().iter().enumerate() {
        if idx > 0 {
            out.push_str("; ");
        }
        out.push_str(k);
        out.push('=');
        out.push_str(v);
    }
    out
}

fn upsert_borrowed<'a>(entries: &mut Vec<(&'a str, &'a str)>, key: &'a str, val: &'a str) {
    if let Some(existing) = entries.iter_mut().find(|(k, _)| *k == key) {
        existing.1 = val;
    } else {
        entries.push((key, val));
    }
}

fn find_sapisid_in_header(cookie: &str) -> Option<&str> {
    let mut secure_3p: Option<&str> = None;
    let mut secure_1p: Option<&str> = None;
    let mut primary: Option<&str> = None;
    for part in cookie.split(';') {
        let trimmed = part.trim();
        let Some(eq_idx) = trimmed.find('=') else {
            continue;
        };
        let key = trimmed[..eq_idx].trim();
        let val = trimmed[eq_idx + 1..].trim();
        if val.is_empty() {
            continue;
        }
        match key {
            "SAPISID" => primary = Some(val),
            "__Secure-3PAPISID" => secure_3p = Some(val),
            "__Secure-1PAPISID" => secure_1p = Some(val),
            _ => {}
        }
    }
    primary.or(secure_3p).or(secure_1p)
}

/// Merges incoming `Set-Cookie` headers into an existing cookie string.
pub fn merge_cookies(existing_cookie: &str, set_cookie_headers: &[String]) -> String {
    if set_cookie_headers.is_empty() {
        return existing_cookie.to_string();
    }
    let mut entries: Vec<(&str, &str)> = Vec::new();
    for part in existing_cookie.split(';') {
        let trimmed = part.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Some(eq_idx) = trimmed.find('=') {
            let key = trimmed[..eq_idx].trim();
            let val = trimmed[eq_idx + 1..].trim();
            upsert_borrowed(&mut entries, key, val);
        }
    }
    for header in set_cookie_headers {
        let cookie_part = header.split(';').next().unwrap_or("").trim();
        if let Some(eq_idx) = cookie_part.find('=') {
            let name = cookie_part[..eq_idx].trim();
            let value = cookie_part[eq_idx + 1..].trim();
            if !name.is_empty() {
                upsert_borrowed(&mut entries, name, value);
            }
        }
    }
    let cap: usize = entries.iter().map(|(k, v)| k.len() + v.len() + 3).sum();
    let mut out = String::with_capacity(cap);
    for (idx, (k, v)) in entries.iter().enumerate() {
        if idx > 0 {
            out.push_str("; ");
        }
        out.push_str(k);
        out.push('=');
        out.push_str(v);
    }
    out
}

/// Extracts SAPISID (or 3P/1P fallback) from parsed cookies.
pub fn get_sapisid(cookies: &OrderedCookies) -> Option<&str> {
    ["SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"]
        .into_iter()
        .find_map(|key| cookies.get(key).filter(|v| !v.is_empty()))
}

const HEX: &[u8; 16] = b"0123456789abcdef";

fn sha1_hex(input: &str) -> String {
    let mut hasher = Sha1::new();
    hasher.update(input.as_bytes());
    let digest = hasher.finalize();
    let mut buf = [0u8; 40];
    for (i, &byte) in digest.iter().enumerate() {
        buf[i * 2] = HEX[(byte >> 4) as usize];
        buf[i * 2 + 1] = HEX[(byte & 0x0f) as usize];
    }
    // Safe: HEX contains only ASCII hex digits.
    unsafe { String::from_utf8_unchecked(buf.to_vec()) }
}

pub fn format_sapisid_hash(
    prefix: &str,
    sapisid: &str,
    origin: &str,
    timestamp_secs: u64,
) -> String {
    let hash = sha1_hex(&format!("{timestamp_secs} {sapisid} {origin}"));
    format!("{prefix} {timestamp_secs}_{hash}")
}

pub fn current_unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

pub fn generate_sapisid_hash(sapisid: &str, origin: &str, timestamp_secs: Option<u64>) -> String {
    let ts = timestamp_secs.unwrap_or_else(current_unix_secs);
    format_sapisid_hash("SAPISIDHASH", sapisid, origin, ts)
}

pub fn generate_dynamic_auth_header(
    cookie: &str,
    origin: &str,
    timestamp_secs: Option<u64>,
) -> String {
    match find_sapisid_in_header(cookie) {
        Some(sapisid) => generate_sapisid_hash(sapisid, origin, timestamp_secs),
        None => String::new(),
    }
}

pub fn has_valid_sapisid(cookie: &str) -> bool {
    find_sapisid_in_header(cookie).is_some()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_and_serializes_preserving_order_and_overwriting_duplicates() {
        let parsed = parse_cookies("a=1; b=2; a=3; invalid; c= 4 ");
        assert_eq!(parsed.get("a"), Some("3"));
        assert_eq!(parsed.get("b"), Some("2"));
        assert_eq!(parsed.get("c"), Some("4"));
        assert_eq!(serialize_cookies(&parsed), "a=3; b=2; c=4");
    }

    #[test]
    fn merges_set_cookie_headers() {
        let merged = merge_cookies(
            "SAPISID=old; SID=123",
            &[
                "__Secure-1PSIDTS=newts; Path=/; Secure; HttpOnly".to_string(),
                "SAPISID=new; Domain=.youtube.com".to_string(),
            ],
        );
        assert_eq!(merged, "SAPISID=new; SID=123; __Secure-1PSIDTS=newts");
    }

    #[test]
    fn sapisid_prefers_primary_then_fallbacks() {
        assert_eq!(
            get_sapisid(&parse_cookies("__Secure-3PAPISID=three; SAPISID=one")),
            Some("one")
        );
        assert_eq!(
            get_sapisid(&parse_cookies(
                "__Secure-1PAPISID=onep; __Secure-3PAPISID=threep"
            )),
            Some("threep")
        );
        assert_eq!(
            get_sapisid(&parse_cookies("__Secure-1PAPISID=onep")),
            Some("onep")
        );
        assert_eq!(get_sapisid(&parse_cookies("SID=abc")), None);
    }

    #[test]
    fn generates_deterministic_sapisid_hash() {
        let auth = generate_sapisid_hash(
            "test_sapisid",
            "https://music.youtube.com",
            Some(1700000000),
        );
        assert_eq!(
            auth,
            "SAPISIDHASH 1700000000_34f6546f99ec18cec46e50e842f2dab45b9d2d7d"
        );
    }

    #[test]
    fn dynamic_auth_header_empty_without_sapisid() {
        assert_eq!(
            generate_dynamic_auth_header("SID=abc", "https://music.youtube.com", Some(1700000000)),
            ""
        );
        assert!(!has_valid_sapisid("SID=abc"));
        assert!(has_valid_sapisid("SAPISID=xyz"));
    }
}
