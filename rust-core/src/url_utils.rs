/// Minimal, zero-dependency HTTP/HTTPS URL parts for `token_policy` and `thumbnail`,
/// avoiding `url` / `idna` / `icu_*` Unicode table bloat in the Android `.so`.
pub struct ParsedUrl<'a> {
    pub scheme: &'a str,
    pub authority: &'a str,
    pub host: &'a str,
    pub path: &'a str,
    pub query: Option<&'a str>,
    pub fragment: Option<&'a str>,
}

impl<'a> ParsedUrl<'a> {
    pub fn parse(raw: &'a str) -> Option<Self> {
        let trimmed = raw.trim();
        let scheme_end = trimmed.find("://")?;
        let scheme = &trimmed[..scheme_end];
        if scheme.is_empty()
            || !scheme
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'+' | b'-' | b'.'))
        {
            return None;
        }
        let after_scheme = &trimmed[scheme_end + 3..];
        let (before_frag, fragment) = match after_scheme.split_once('#') {
            Some((b, f)) => (b, Some(f)),
            None => (after_scheme, None),
        };
        let (before_query, query) = match before_frag.split_once('?') {
            Some((b, q)) => (b, Some(q)),
            None => (before_frag, None),
        };
        let (authority, path) = match before_query.find('/') {
            Some(idx) => (&before_query[..idx], &before_query[idx..]),
            None => (before_query, "/"),
        };
        if authority.is_empty() {
            return None;
        }
        let host_port = authority
            .rsplit_once('@')
            .map(|(_, hp)| hp)
            .unwrap_or(authority);
        let host = if host_port.starts_with('[') {
            host_port.split(']').next()?.trim_start_matches('[')
        } else {
            host_port.split(':').next()?
        };
        if host.is_empty() || host.contains(char::is_whitespace) {
            return None;
        }
        Some(Self {
            scheme,
            authority,
            host,
            path,
            query,
            fragment,
        })
    }

    pub fn format_with_path(&self, new_path: &str) -> String {
        let mut out = format!("{}://{}{}", self.scheme, self.authority, new_path);
        if let Some(q) = self.query {
            out.push('?');
            out.push_str(q);
        }
        if let Some(f) = self.fragment {
            out.push('#');
            out.push_str(f);
        }
        out
    }

    pub fn format_with_query(&self, new_query: &str) -> String {
        let mut out = format!("{}://{}{}", self.scheme, self.authority, self.path);
        if !new_query.is_empty() {
            out.push('?');
            out.push_str(new_query);
        }
        if let Some(f) = self.fragment {
            out.push('#');
            out.push_str(f);
        }
        out
    }
}

pub fn percent_encode_query_component(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            use std::fmt::Write;
            let _ = write!(&mut out, "%{b:02X}");
        }
    }
    out
}
