use regex::Regex;
use std::sync::OnceLock;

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

fn split_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?i-u)\s*(?:,\s*&\s*|,\s*and\s*|,\s*|\s+&\s+|\s+and\s+|\s+feat\.?\s+|\s+ft\.?\s+|\s+x\s+|\s*/\s*)\s*",
        )
        .expect("valid artist split regex")
    })
}

fn leading_prefix_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i-u)^(?:&|and|feat\.?|ft\.?|with|x)\s+").expect("valid leading artist regex")
    })
}

fn trailing_suffix_regex() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i-u)\s+(?:&|and|feat\.?|ft\.?|with|x)$")
            .expect("valid trailing artist regex")
    })
}

pub fn clean_artist_name(name: &str) -> String {
    let mut clean = name.trim().to_string();
    clean = leading_prefix_regex().replace(&clean, "").into_owned();
    clean = trailing_suffix_regex().replace(&clean, "").into_owned();
    let trimmed = clean
        .trim_matches(|c: char| matches!(c, ' ' | ',' | '&' | '/' | '•' | '·' | '-'))
        .trim();
    trimmed.to_string()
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

pub fn split_artist_names(name: &str) -> Vec<String> {
    split_regex()
        .split(name)
        .map(clean_artist_name)
        .filter(|s| !s.trim().is_empty() && !is_delimiter(s))
        .collect()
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
}
