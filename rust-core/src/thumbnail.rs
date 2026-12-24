use url::Url;

const TARGET_SIZE: u32 = 1200;

fn is_google_image_host(host: &str) -> bool {
    let lower = host.to_ascii_lowercase();
    lower == "googleusercontent.com"
        || lower.ends_with(".googleusercontent.com")
        || lower == "ggpht.com"
        || lower.ends_with(".ggpht.com")
}

fn is_ytimg_host(host: &str) -> bool {
    let lower = host.to_ascii_lowercase();
    lower == "ytimg.com" || lower.ends_with(".ytimg.com") || lower == "img.youtube.com"
}

fn parse_leading_digits(s: &str) -> Option<(u32, &str)> {
    let end = s.bytes().take_while(|b| b.is_ascii_digit()).count();
    if end == 0 {
        return None;
    }
    let val = s[..end].parse::<u32>().ok()?;
    Some((val, &s[end..]))
}

/// Upscales Google FIFE image size parameters (`=w120-h120-l90-rj`, `=s176-c-...`)
/// while preserving aspect ratio for non-square images and keeping all trailing flags.
fn upscale_fife_params(params: &str) -> Option<String> {
    if let Some(after_w) = params.strip_prefix('w') {
        let (w, rest) = parse_leading_digits(after_w)?;
        if let Some(after_h) = rest.strip_prefix("-h") {
            let (h, tail) = parse_leading_digits(after_h)?;
            if w == 0 || h == 0 || w.max(h) >= TARGET_SIZE {
                return None;
            }
            let (new_w, new_h) = if w == h {
                (TARGET_SIZE, TARGET_SIZE)
            } else {
                let max_dim = w.max(h) as u64;
                let scaled_w = ((w as u64 * TARGET_SIZE as u64) / max_dim).max(1) as u32;
                let scaled_h = ((h as u64 * TARGET_SIZE as u64) / max_dim).max(1) as u32;
                (scaled_w, scaled_h)
            };
            return Some(format!("w{new_w}-h{new_h}{tail}"));
        }
        if w > 0 && w < TARGET_SIZE {
            return Some(format!("w{TARGET_SIZE}{rest}"));
        }
        return None;
    }

    if let Some(after_s) = params.strip_prefix('s') {
        let (s, tail) = parse_leading_digits(after_s)?;
        if s > 0 && s < TARGET_SIZE {
            return Some(format!("s{TARGET_SIZE}{tail}"));
        }
    }

    None
}

/// Upgrades a YouTube / YouTube Music thumbnail URL when `high_quality` is true.
/// Returns the original URL unchanged when `high_quality` is false or the URL is unrecognized.
pub fn upgrade_thumbnail_url(raw_url: &str, high_quality: bool) -> String {
    if !high_quality || raw_url.trim().is_empty() {
        return raw_url.to_string();
    }

    let mut parsed = match Url::parse(raw_url) {
        Ok(u) => u,
        Err(_) => return raw_url.to_string(),
    };

    let host = match parsed.host_str() {
        Some(h) => h.to_string(),
        None => return raw_url.to_string(),
    };

    if is_google_image_host(&host) {
        let path = parsed.path().to_string();
        if let Some(eq_idx) = path.rfind('=') {
            let prefix = &path[..eq_idx + 1];
            let params = &path[eq_idx + 1..];
            if !params.contains('/') {
                if let Some(upgraded) = upscale_fife_params(params) {
                    parsed.set_path(&format!("{prefix}{upgraded}"));
                    return parsed.to_string();
                }
            }
        }
        return raw_url.to_string();
    }

    if is_ytimg_host(&host) {
        let path = parsed.path().to_string();
        for low in ["/default.jpg", "/mqdefault.jpg"] {
            if let Some(prefix) = path.strip_suffix(low) {
                parsed.set_path(&format!("{prefix}/hqdefault.jpg"));
                return parsed.to_string();
            }
        }
        for low in ["/default.webp", "/mqdefault.webp"] {
            if let Some(prefix) = path.strip_suffix(low) {
                parsed.set_path(&format!("{prefix}/hqdefault.webp"));
                return parsed.to_string();
            }
        }
    }

    raw_url.to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn leaves_url_unchanged_when_high_quality_disabled() {
        let url = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj";
        assert_eq!(upgrade_thumbnail_url(url, false), url);
    }

    #[test]
    fn upscales_square_fife_thumbnail_preserving_flags() {
        let url = "https://lh3.googleusercontent.com/abc=w120-h120-l90-rj";
        assert_eq!(
            upgrade_thumbnail_url(url, true),
            "https://lh3.googleusercontent.com/abc=w1200-h1200-l90-rj"
        );
    }

    #[test]
    fn upscales_s_param_on_ggpht_avatar() {
        let url = "https://yt3.ggpht.com/xyz=s176-c-k-c0x00ffffff-no-rj";
        assert_eq!(
            upgrade_thumbnail_url(url, true),
            "https://yt3.ggpht.com/xyz=s1200-c-k-c0x00ffffff-no-rj"
        );
    }

    #[test]
    fn preserves_aspect_ratio_for_non_square_fife_banners() {
        let url = "https://lh3.googleusercontent.com/banner=w600-h300-p-l90-rj";
        assert_eq!(
            upgrade_thumbnail_url(url, true),
            "https://lh3.googleusercontent.com/banner=w1200-h600-p-l90-rj"
        );
    }

    #[test]
    fn does_not_downscale_already_large_fife_url() {
        let url = "https://lh3.googleusercontent.com/abc=w1440-h1440-l90-rj";
        assert_eq!(upgrade_thumbnail_url(url, true), url);
    }

    #[test]
    fn upgrades_low_res_ytimg_to_hqdefault() {
        let url = "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg?sqp=-oaymwEm";
        assert_eq!(
            upgrade_thumbnail_url(url, true),
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oaymwEm"
        );
    }
}
