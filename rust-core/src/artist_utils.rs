const KNOWN_BAND_NAMES: &[&str] = &[
    "simon & garfunkel",
    "earth, wind & fire",
    "brooks & dunn",
    "dan + shay",
    "hall & oates",
    "daryl hall & john oates",
    "crosby, stills & nash",
    "crosby, stills, nash & young",
    "florence + the machine",
    "florence and the machine",
    "of monsters and men",
    "blood, sweat & tears",
    "kc & the sunshine band",
    "kool & the gang",
    "tom petty and the heartbreakers",
    "bob marley & the wailers",
    "huey lewis & the news",
    "joan jett & the blackhearts",
    "iron & wine",
    "king gizzard & the lizard wizard",
    "above & beyond",
    "angus & julia stone",
    "belle and sebastian",
    "captain & tennille",
    "death grips",
    "mumford & sons",
];

fn starts_with_ignore_ascii_case(s: &str, prefix: &str) -> bool {
    let sb = s.as_bytes();
    let pb = prefix.as_bytes();
    sb.len() >= pb.len() && sb[..pb.len()].eq_ignore_ascii_case(pb)
}

fn ends_with_ignore_ascii_case(s: &str, suffix: &str) -> bool {
    let sb = s.as_bytes();
    let pb = suffix.as_bytes();
    sb.len() >= pb.len() && sb[sb.len() - pb.len()..].eq_ignore_ascii_case(pb)
}

fn strip_leading_collab_prefix(s: &str) -> &str {
    for prefix in ["&", "and", "feat.", "feat", "ft.", "ft", "with", "x"] {
        if starts_with_ignore_ascii_case(s, prefix) {
            let rest = &s[prefix.len()..];
            let trimmed = rest.trim_start();
            if trimmed.len() < rest.len() {
                return trimmed;
            }
        }
    }
    s
}

fn strip_trailing_collab_suffix(s: &str) -> &str {
    for suffix in ["&", "and", "feat.", "feat", "ft.", "ft", "with", "x"] {
        if ends_with_ignore_ascii_case(s, suffix) {
            let rest = &s[..s.len() - suffix.len()];
            let trimmed = rest.trim_end();
            if trimmed.len() < rest.len() {
                return trimmed;
            }
        }
    }
    s
}

pub fn clean_artist_name(name: &str) -> String {
    let clean = strip_leading_collab_prefix(name.trim());
    let clean = strip_trailing_collab_suffix(clean);
    clean
        .trim_matches(|c: char| matches!(c, ' ' | ',' | '&' | '/' | '•' | '·' | '-'))
        .trim()
        .to_string()
}

pub fn is_delimiter(text: &str) -> bool {
    let lower = text.to_lowercase();
    let t = lower.trim();
    if t.is_empty() {
        return true;
    }
    matches!(
        t,
        "•" | "·" | "," | "&" | "/" | "+" | "feat." | "ft." | "feat" | "ft" | "and" | "with"
    ) || t
        .chars()
        .all(|c| matches!(c, '•' | '·' | ',' | '&' | '/' | '+') || c.is_whitespace())
}

pub fn is_metadata_run(text: &str) -> bool {
    if text.len() == 4 && text.bytes().all(|b| b.is_ascii_digit()) {
        return true;
    }
    if let Some((left, right)) = text.split_once(':') {
        if (1..=2).contains(&left.len())
            && left.bytes().all(|b| b.is_ascii_digit())
            && right.len() == 2
            && right.bytes().all(|b| b.is_ascii_digit())
        {
            return true;
        }
    }
    let lower = text.to_ascii_lowercase();
    lower.ends_with("views") || lower.ends_with("likes") || lower.ends_with("plays")
}

pub fn should_split_artist(name: &str) -> bool {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return false;
    }
    let lower = trimmed.to_lowercase();
    if KNOWN_BAND_NAMES.contains(&lower.as_str()) {
        return false;
    }
    trimmed.contains(" & ")
        || trimmed.contains(", & ")
        || trimmed.contains(", ")
        || lower.contains(" and ")
        || lower.contains(", and ")
        || lower.contains(" feat. ")
        || lower.contains(" ft. ")
        || lower.contains(" feat ")
        || lower.contains(" ft ")
        || trimmed.contains(" / ")
}

/// Matches collaboration separators at `rest`:
/// `, &`, `, and`, `,`, ` & `, ` and `, ` feat. `, ` feat `, ` ft. `, ` ft `, ` x `, ` / `.
fn match_separator_len(rest: &str) -> Option<usize> {
    if let Some(after_comma) = rest.strip_prefix(',') {
        let ws = after_comma.len() - after_comma.trim_start().len();
        let after_ws = &after_comma[ws..];
        if let Some(after_amp) = after_ws.strip_prefix('&') {
            if after_amp.starts_with(char::is_whitespace) {
                return Some(1 + ws + 1);
            }
        }
        if starts_with_ignore_ascii_case(after_ws, "and")
            && after_ws[3..].starts_with(char::is_whitespace)
        {
            return Some(1 + ws + 3);
        }
        return Some(1);
    }

    let ws_before = rest.len() - rest.trim_start().len();
    if ws_before > 0 {
        let after_ws = &rest[ws_before..];
        for kw in ["&", "and", "feat.", "feat", "ft.", "ft", "x", "/"] {
            if starts_with_ignore_ascii_case(after_ws, kw) {
                let after_kw = &after_ws[kw.len()..];
                if after_kw.starts_with(char::is_whitespace) {
                    return Some(ws_before + kw.len());
                }
            }
        }
    }

    None
}

pub fn split_artist_names(name: &str) -> Vec<String> {
    let mut parts = Vec::new();
    let mut start = 0;
    let mut i = 0;

    while i < name.len() {
        if let Some(sep_len) = match_separator_len(&name[i..]) {
            let chunk = clean_artist_name(&name[start..i]);
            if !chunk.trim().is_empty() && !is_delimiter(&chunk) {
                parts.push(chunk);
            }
            i += sep_len;
            while i < name.len() {
                let ch = name[i..].chars().next().unwrap();
                if ch.is_whitespace() {
                    i += ch.len_utf8();
                } else {
                    break;
                }
            }
            start = i;
        } else {
            let ch = name[i..].chars().next().unwrap();
            i += ch.len_utf8();
        }
    }

    let tail = clean_artist_name(&name[start..]);
    if !tail.trim().is_empty() && !is_delimiter(&tail) {
        parts.push(tail);
    }
    parts
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn preserves_known_band_names() {
        assert!(!should_split_artist("Earth, Wind & Fire"));
        assert!(!should_split_artist("Florence + The Machine"));
        assert!(!should_split_artist("Simon & Garfunkel"));
    }

    #[test]
    fn splits_collaborations_and_cleans_delimiters() {
        assert!(should_split_artist("The Kid LAROI & Justin Bieber"));
        assert_eq!(
            split_artist_names("The Kid LAROI & Justin Bieber"),
            vec!["The Kid LAROI", "Justin Bieber"]
        );
        assert_eq!(
            split_artist_names("Artist A, Artist B feat. Artist C"),
            vec!["Artist A", "Artist B", "Artist C"]
        );
        assert_eq!(split_artist_names("A x B / C"), vec!["A", "B", "C"]);
    }

    #[test]
    fn detects_delimiters_and_metadata_runs() {
        assert!(is_delimiter("feat."));
        assert!(is_delimiter(" • "));
        assert!(!is_delimiter("Arijit Singh"));

        assert!(is_metadata_run("2024"));
        assert!(is_metadata_run("3:45"));
        assert!(is_metadata_run("1.2M views"));
        assert!(is_metadata_run("50K plays"));
        assert!(!is_metadata_run("Kaise Ho"));
    }

    #[test]
    fn clean_artist_name_handles_multibyte_utf8_without_panic() {
        assert_eq!(clean_artist_name("feat. Justin Bieber •"), "Justin Bieber");
        assert_eq!(clean_artist_name("• Arijit Singh feat."), "Arijit Singh");
        assert_eq!(clean_artist_name("日本語アーティスト"), "日本語アーティスト");
        assert_eq!(clean_artist_name("•"), "");
    }
}
