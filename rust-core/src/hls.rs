use std::collections::BTreeMap;

fn parse_resolution_height(inf: &str) -> u64 {
    let Some(idx) = inf.find("RESOLUTION=") else {
        return 0;
    };
    let rest = &inf[idx + "RESOLUTION=".len()..];
    let w_end = rest.bytes().take_while(|b| b.is_ascii_digit()).count();
    if w_end == 0 || !rest[w_end..].starts_with('x') {
        return 0;
    }
    let h_rest = &rest[w_end + 1..];
    let h_end = h_rest.bytes().take_while(|b| b.is_ascii_digit()).count();
    if h_end == 0 {
        return 0;
    }
    h_rest[..h_end].parse::<u64>().unwrap_or(0)
}

fn parse_bandwidth(inf: &str) -> u64 {
    let Some(idx) = inf.find("BANDWIDTH=") else {
        return 0;
    };
    let rest = &inf[idx + "BANDWIDTH=".len()..];
    let end = rest.bytes().take_while(|b| b.is_ascii_digit()).count();
    if end == 0 {
        return 0;
    }
    rest[..end].parse::<u64>().unwrap_or(0)
}

/// Rewrites an HLS master playlist to keep one muxed variant per height (highest
/// bandwidth), sorted strictly descending by height, while preserving all header
/// and `EXT-X-MEDIA` rendition lines.
pub fn sort_hls_master_playlist(m3u8_content: &str) -> String {
    let mut header_lines: Vec<&str> = Vec::new();
    let mut best_per_height: BTreeMap<u64, (u64, &str, &str)> = BTreeMap::new();
    let mut current_stream_inf: Option<&str> = None;

    for line in m3u8_content.lines() {
        let trimmed = line.trim();
        if trimmed.is_empty() {
            continue;
        }
        if trimmed.starts_with("#EXT-X-STREAM-INF") {
            current_stream_inf = Some(trimmed);
        } else if let Some(inf) = current_stream_inf.take() {
            let height = parse_resolution_height(inf);
            let bandwidth = parse_bandwidth(inf);
            best_per_height
                .entry(height)
                .and_modify(|existing| {
                    if bandwidth > existing.0 {
                        *existing = (bandwidth, inf, trimmed);
                    }
                })
                .or_insert((bandwidth, inf, trimmed));
        } else {
            header_lines.push(trimmed);
        }
    }

    let mut out = String::with_capacity(m3u8_content.len());
    for h in header_lines {
        out.push_str(h);
        out.push('\n');
    }
    for (_height, (_bw, inf, url)) in best_per_height.into_iter().rev() {
        out.push_str(inf);
        out.push('\n');
        out.push_str(url);
        out.push('\n');
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keeps_highest_bandwidth_per_height_descending() {
        let input = "\
#EXTM3U
#EXT-X-STREAM-INF:BANDWIDTH=4688074,RESOLUTION=1920x1080,FRAME-RATE=25
1080_a.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=1248435,RESOLUTION=1280x720,FRAME-RATE=25
720_a.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=1763840,RESOLUTION=1920x1080,FRAME-RATE=25
1080_b.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=78539,RESOLUTION=256x144,FRAME-RATE=13
144_13fps.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=168130,RESOLUTION=256x144,FRAME-RATE=25
144_25fps.m3u8
";
        let out = sort_hls_master_playlist(input);
        let urls: Vec<&str> = out
            .lines()
            .filter(|l| !l.is_empty() && !l.starts_with('#'))
            .collect();
        assert_eq!(urls, vec!["1080_a.m3u8", "720_a.m3u8", "144_25fps.m3u8"]);
    }

    #[test]
    fn preserves_audio_and_subtitle_renditions() {
        let input = "\
#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"234\",NAME=\"AAC\",URI=\"a234.m3u8\"
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"vtt\",NAME=\"en\",URI=\"subs.m3u8\"
#EXT-X-STREAM-INF:BANDWIDTH=1248435,RESOLUTION=1280x720,AUDIO=\"234\"
720.m3u8
";
        let out = sort_hls_master_playlist(input);
        assert!(out.contains("TYPE=AUDIO"));
        assert!(out.contains("TYPE=SUBTITLES"));
        assert!(out.contains("720.m3u8"));
    }
}
