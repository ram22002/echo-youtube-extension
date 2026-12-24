use crate::url_utils::{percent_encode_query_component, ParsedUrl};

/// Returns true if the given Innertube `clientName` requires a PO Token on direct HTTPS stream URLs.
pub fn requires_stream_token(client_name: &str) -> bool {
    matches!(
        client_name.to_ascii_uppercase().as_str(),
        "WEB" | "WEB_REMIX" | "MWEB" | "WEB_CREATOR"
    )
}

/// Returns true if the given Innertube `clientName` requires `signatureTimestamp` in `contentPlaybackContext`.
pub fn requires_signature_timestamp(client_name: &str) -> bool {
    matches!(
        client_name.to_ascii_uppercase().as_str(),
        "WEB" | "WEB_REMIX" | "MWEB" | "WEB_CREATOR" | "WEB_EMBEDDED_PLAYER"
    )
}

fn ends_with_ignore_ascii_case(haystack: &str, suffix: &str) -> bool {
    haystack.len() >= suffix.len()
        && haystack[haystack.len() - suffix.len()..].eq_ignore_ascii_case(suffix)
}

/// Appends or replaces the `pot` query parameter on a `googlevideo.com` URL.
/// Leaves non-googlevideo or unparsable URLs, or blank/missing tokens, untouched.
pub fn with_po_token(raw_url: &str, token: Option<&str>) -> String {
    let token = match token {
        Some(t) if !t.trim().is_empty() => t,
        _ => return raw_url.to_string(),
    };

    let parsed = match ParsedUrl::parse(raw_url) {
        Some(u) => u,
        None => return raw_url.to_string(),
    };

    if !ends_with_ignore_ascii_case(parsed.host, "googlevideo.com") {
        return raw_url.to_string();
    }

    let encoded_token = percent_encode_query_component(token);
    let mut kept_pairs: Vec<&str> = Vec::new();
    let mut already_matches = false;

    if let Some(q) = parsed.query {
        for pair in q.split('&') {
            if pair.is_empty() {
                continue;
            }
            let key = pair.split_once('=').map(|(k, _)| k).unwrap_or(pair);
            if key == "pot" {
                let val = pair.split_once('=').map(|(_, v)| v).unwrap_or("");
                if val == token || val == encoded_token {
                    already_matches = true;
                }
            } else {
                kept_pairs.push(pair);
            }
        }
    }

    if already_matches {
        return raw_url.to_string();
    }

    kept_pairs.push("pot_placeholder");
    let mut new_query = String::new();
    for (idx, pair) in kept_pairs.iter().enumerate() {
        if idx > 0 {
            new_query.push('&');
        }
        if *pair == "pot_placeholder" {
            new_query.push_str("pot=");
            new_query.push_str(&encoded_token);
        } else {
            new_query.push_str(pair);
        }
    }

    parsed.format_with_query(&new_query)
}

/// Normalizes a user-supplied PO Token server base URL.
/// Adds `http://` if missing, trims trailing slashes, and strips a trailing `/get_pot`.
pub fn normalized_po_token_base_url(raw: &str) -> Option<String> {
    let mut url = raw.trim().to_string();
    if url.is_empty() {
        return None;
    }

    let has_scheme = (url.len() >= 7 && url[..7].eq_ignore_ascii_case("http://"))
        || (url.len() >= 8 && url[..8].eq_ignore_ascii_case("https://"));
    if !has_scheme {
        url = format!("http://{url}");
    }

    url = url.trim_end_matches('/').to_string();
    if ends_with_ignore_ascii_case(&url, "/get_pot") {
        let new_len = url.len() - "/get_pot".len();
        url.truncate(new_len);
        url = url.trim_end_matches('/').to_string();
    }

    if url.is_empty() {
        None
    } else {
        Some(url)
    }
}

/// Returns `scheme://host/path` without sensitive query parameters (`pot`, `sig`, `expire`, `ip`).
pub fn redacted_stream_url(raw_url: &str) -> String {
    match ParsedUrl::parse(raw_url) {
        Some(u) => format!("{}://{}{}", u.scheme, u.host, u.path),
        None => "<unparsable>".to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const STREAM_URL: &str =
        "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=251&sig=abc&expire=123";

    #[test]
    fn appends_and_replaces_pot_without_duplicating() {
        let with_tok = with_po_token(STREAM_URL, Some("TOKEN"));
        assert_eq!(
            with_tok,
            "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=251&sig=abc&expire=123&pot=TOKEN"
        );

        let replaced = with_po_token(&with_tok, Some("TOKEN2"));
        assert_eq!(
            replaced,
            "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=251&sig=abc&expire=123&pot=TOKEN2"
        );
    }

    #[test]
    fn leaves_non_googlevideo_and_blank_tokens_untouched() {
        let yt = "https://music.youtube.com/watch?v=abc";
        assert_eq!(with_po_token(yt, Some("TOKEN")), yt);
        assert_eq!(with_po_token(STREAM_URL, None), STREAM_URL);
        assert_eq!(with_po_token(STREAM_URL, Some("   ")), STREAM_URL);
    }

    #[test]
    fn client_token_and_sts_policies_match_spec() {
        assert!(!requires_stream_token("VISIONOS"));
        assert!(!requires_stream_token("TVHTML5"));
        assert!(!requires_stream_token("IOS"));
        assert!(requires_stream_token("WEB_REMIX"));
        assert!(requires_stream_token("MWEB"));

        assert!(!requires_signature_timestamp("VISIONOS"));
        assert!(!requires_signature_timestamp("IOS"));
        assert!(!requires_signature_timestamp("TVHTML5"));
        assert!(requires_signature_timestamp("WEB_REMIX"));
        assert!(requires_signature_timestamp("MWEB"));
        assert!(requires_signature_timestamp("WEB_EMBEDDED_PLAYER"));
    }

    #[test]
    fn normalizes_po_token_base_url() {
        assert_eq!(
            normalized_po_token_base_url("  http://192.168.1.10:4416/  ").as_deref(),
            Some("http://192.168.1.10:4416")
        );
        assert_eq!(
            normalized_po_token_base_url("192.168.1.10:4416").as_deref(),
            Some("http://192.168.1.10:4416")
        );
        assert_eq!(
            normalized_po_token_base_url("http://192.168.1.10:4416/get_pot").as_deref(),
            Some("http://192.168.1.10:4416")
        );
        assert_eq!(
            normalized_po_token_base_url("https://pot.example.com/get_pot/").as_deref(),
            Some("https://pot.example.com")
        );
        assert_eq!(normalized_po_token_base_url("   "), None);
    }

    #[test]
    fn redacts_query_parameters() {
        assert_eq!(
            redacted_stream_url(STREAM_URL),
            "https://rr1---sn-abc.googlevideo.com/videoplayback"
        );
        assert_eq!(redacted_stream_url("not a url"), "<unparsable>");
    }
}
