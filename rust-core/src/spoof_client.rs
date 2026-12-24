use crate::json_utils::push_json_str;

struct SpoofProfile {
    id: &'static str,
    client_name: &'static str,
    client_version: &'static str,
    platform: Option<&'static str>,
    device_make: Option<&'static str>,
    device_model: Option<&'static str>,
    os_name: Option<&'static str>,
    os_version: Option<&'static str>,
}

const PROFILES: &[SpoofProfile] = &[
    SpoofProfile {
        id: "ios",
        client_name: "IOS",
        client_version: "19.34.2",
        platform: Some("MOBILE"),
        device_make: Some("Apple"),
        device_model: Some("iPhone16,2"),
        os_name: Some("iOS"),
        os_version: Some("17.5.1.21F90"),
    },
    SpoofProfile {
        id: "visionos",
        client_name: "VISIONOS",
        client_version: "1.02",
        platform: Some("MOBILE"),
        device_make: Some("Apple"),
        device_model: Some("RealityDevice14,1"),
        os_name: Some("visionOS"),
        os_version: Some("25.6.0.23O471"),
    },
    SpoofProfile {
        id: "tv",
        client_name: "TVHTML5",
        client_version: "7.20230405.08.01",
        platform: Some("TV"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
    SpoofProfile {
        id: "tv_downgraded",
        client_name: "TVHTML5",
        client_version: "5.20260707",
        platform: Some("TV"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
    SpoofProfile {
        id: "tv_current",
        client_name: "TVHTML5",
        client_version: "7.20260707.07.00",
        platform: Some("TV"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
    SpoofProfile {
        id: "mweb",
        client_name: "MWEB",
        client_version: "2.20240901.00.00",
        platform: Some("MOBILE"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
    SpoofProfile {
        id: "web_remix",
        client_name: "WEB_REMIX",
        client_version: "1.20260928.13.00",
        platform: Some("DESKTOP"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
    SpoofProfile {
        id: "web_creator",
        client_name: "WEB_CREATOR",
        client_version: "1.20261001.00.00",
        platform: Some("DESKTOP"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
    SpoofProfile {
        id: "web_embedded",
        client_name: "WEB_EMBEDDED_PLAYER",
        client_version: "2.20260708.00.00",
        platform: Some("DESKTOP"),
        device_make: None,
        device_model: None,
        os_name: None,
        os_version: None,
    },
];

/// Builds the Innertube `{"client": {...}}` JSON object for the given `SpoofClient` id.
pub fn build_client_context_json(client_id: &str, visitor_id: Option<&str>) -> Option<String> {
    let profile = PROFILES
        .iter()
        .find(|p| p.id.eq_ignore_ascii_case(client_id))?;

    let mut out = String::from("{\"client\":{");
    let mut first = true;
    let mut push_field = |key: &str, val: &str| {
        if !first {
            out.push(',');
        }
        first = false;
        push_json_str(&mut out, key);
        out.push(':');
        push_json_str(&mut out, val);
    };

    push_field("clientName", profile.client_name);
    push_field("clientVersion", profile.client_version);
    if let Some(v) = profile.platform {
        push_field("platform", v);
    }
    if let Some(v) = profile.device_make {
        push_field("deviceMake", v);
    }
    if let Some(v) = profile.device_model {
        push_field("deviceModel", v);
    }
    if let Some(v) = profile.os_name {
        push_field("osName", v);
    }
    if let Some(v) = profile.os_version {
        push_field("osVersion", v);
    }
    push_field("hl", "en");
    push_field("gl", "US");
    if let Some(vis) = visitor_id.filter(|v| !v.trim().is_empty()) {
        push_field("visitorData", vis);
    }
    out.push_str("}}");
    Some(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn builds_visionos_context_with_optional_visitor_data() {
        let json_str = build_client_context_json("visionos", Some("VIS123")).unwrap();
        assert!(json_str.contains("\"clientName\":\"VISIONOS\""));
        assert!(json_str.contains("\"clientVersion\":\"1.02\""));
        assert!(json_str.contains("\"deviceModel\":\"RealityDevice14,1\""));
        assert!(json_str.contains("\"visitorData\":\"VIS123\""));
    }

    #[test]
    fn omits_blank_visitor_data_and_unknown_clients() {
        let json_str = build_client_context_json("web_remix", Some("   ")).unwrap();
        assert!(json_str.contains("\"clientName\":\"WEB_REMIX\""));
        assert!(!json_str.contains("visitorData"));
        assert!(build_client_context_json("unknown_client", None).is_none());
    }
}
