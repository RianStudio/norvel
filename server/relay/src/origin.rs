use std::net::IpAddr;
use url::Url;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Origin {
    normalized: String,
    host: String,
}

impl Origin {
    pub fn parse(raw: &str) -> Result<Self, String> {
        if raw.contains(['?', '#', '%']) || raw.contains('@') {
            return Err("relay-origin must be an HTTPS origin".to_string());
        }
        let u = Url::parse(raw).map_err(|_| "relay-origin must be an HTTPS origin".to_string())?;
        if u.scheme() != "https"
            || u.host_str().is_none()
            || !u.username().is_empty()
            || u.password().is_some()
            || (u.path() != "" && u.path() != "/")
        {
            return Err("relay-origin must be an HTTPS origin".to_string());
        }

        // Reject trailing colon in authority (e.g. https://relay.example:)
        let after_scheme = raw
            .split_once("://")
            .map(|(_, rest)| rest.split('/').next().unwrap_or(""))
            .unwrap_or("");
        if after_scheme.ends_with(':') || after_scheme.is_empty() {
            return Err("relay-origin must be an HTTPS origin".to_string());
        }

        if let Some(port_part) = after_scheme.rsplit_once(':').and_then(|(left, p)| {
            // Only treat as port if not inside IPv6 brackets
            if after_scheme.starts_with('[') && !left.contains(']') {
                None
            } else {
                Some(p)
            }
        }) {
            let port: u32 = port_part
                .parse()
                .map_err(|_| "invalid relay port".to_string())?;
            if !(1..=65535).contains(&port) {
                return Err("invalid relay port".to_string());
            }
        }

        let host_raw = u.host_str().unwrap_or("");
        let unbracketed = host_raw
            .strip_prefix('[')
            .and_then(|s| s.strip_suffix(']'))
            .unwrap_or(host_raw);

        let clean_host = if let Ok(ip) = unbracketed.parse::<IpAddr>() {
            let bracketed = after_scheme.starts_with('[');
            if ip.is_ipv6() != bracketed {
                return Err("invalid brackets in relay address".to_string());
            }
            if ip.is_ipv6() {
                format!("[{ip}]")
            } else {
                ip.to_string()
            }
        } else {
            if host_raw.len() > 253 || host_raw.contains(['[', ']']) || after_scheme.contains(['[', ']']) {
                return Err("invalid relay hostname".to_string());
            }
            let trimmed = host_raw.trim_end_matches('.');
            if trimmed.is_empty() {
                return Err("invalid relay hostname".to_string());
            }
            let labels: Vec<&str> = trimmed.split('.').collect();
            for label in &labels {
                if !valid_dns_label(label) {
                    return Err("invalid relay hostname".to_string());
                }
            }
            // Android's java.net.URI requires an alphabetic start for the final DNS label.
            if labels.len() > 1
                && labels
                    .last()
                    .and_then(|l| l.as_bytes().first())
                    .is_some_and(u8::is_ascii_digit)
            {
                return Err("invalid relay hostname".to_string());
            }
            host_raw.to_string()
        };

        let normalized = match u.port() {
            Some(port) => format!("https://{clean_host}:{port}"),
            None => format!("https://{clean_host}"),
        };
        Ok(Self {
            normalized,
            host: unbracketed.to_string(),
        })
    }

    pub fn as_str(&self) -> &str {
        &self.normalized
    }

    pub fn host(&self) -> &str {
        &self.host
    }
}

fn valid_dns_label(label: &str) -> bool {
    let bytes = label.as_bytes();
    if bytes.is_empty() || bytes.len() > 63 {
        return false;
    }
    let first = bytes[0];
    let last = bytes[bytes.len() - 1];
    if !first.is_ascii_alphanumeric() || !last.is_ascii_alphanumeric() {
        return false;
    }
    bytes
        .iter()
        .all(|b| b.is_ascii_alphanumeric() || *b == b'-')
}
