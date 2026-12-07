use crate::auth::{constant_time_str_eq, random_token};
use crate::config::{AccountConfig, strip_port};
use axum::body::Body;
use axum::http::header::{CACHE_CONTROL, CONTENT_TYPE, COOKIE, HOST, ORIGIN, REFERER, SET_COOKIE};
use axum::http::{HeaderMap, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use serde_json::{Value, json};
use std::collections::HashMap;

pub const SESSION_COOKIE: &str = "sessionid";
pub const CSRF_COOKIE: &str = "csrftoken";

pub fn json_reply(value: Value, status: StatusCode) -> Response {
    let body = serde_json::to_vec(&value).unwrap_or_else(|_| b"{}".to_vec());
    Response::builder()
        .status(status)
        .header(CONTENT_TYPE, "application/json")
        .header(CACHE_CONTROL, "no-store")
        .body(Body::from(body))
        .expect("json response build failed")
}

pub fn error_reply(code: &str, status: StatusCode) -> Response {
    json_reply(json!({ "error": code }), status)
}

pub fn binary_reply(data: Vec<u8>) -> Response {
    Response::builder()
        .status(StatusCode::OK)
        .header(CONTENT_TYPE, "application/octet-stream")
        .header(CACHE_CONTROL, "no-store")
        .body(Body::from(data))
        .expect("binary response build failed")
}

pub fn parse_cookies(headers: &HeaderMap) -> HashMap<String, String> {
    let mut out = HashMap::new();
    for val in headers.get_all(COOKIE) {
        if let Ok(raw) = val.to_str() {
            for pair in raw.split(';') {
                if let Some((k, v)) = pair.trim().split_once('=') {
                    out.insert(k.trim().to_string(), v.trim().to_string());
                }
            }
        }
    }
    out
}

pub fn session_cookie_header(value: &str, max_age_secs: i64, secure: bool) -> HeaderValue {
    let sec = if secure { "; Secure" } else { "" };
    HeaderValue::from_str(&format!(
        "{SESSION_COOKIE}={value}; HttpOnly{sec}; SameSite=Strict; Path=/; Max-Age={max_age_secs}"
    ))
    .expect("valid session cookie")
}

pub fn clear_session_cookie_header(secure: bool) -> HeaderValue {
    let sec = if secure { "; Secure" } else { "" };
    HeaderValue::from_str(&format!(
        "{SESSION_COOKIE}=; HttpOnly{sec}; SameSite=Strict; Path=/; Max-Age=0"
    ))
    .expect("valid clear session cookie")
}

pub fn csrf_cookie_header(value: &str, secure: bool) -> HeaderValue {
    let sec = if secure { "; Secure" } else { "" };
    HeaderValue::from_str(&format!("{CSRF_COOKIE}={value}{sec}; SameSite=Strict; Path=/"))
        .expect("valid csrf cookie")
}

pub fn clear_csrf_cookie_header(secure: bool) -> HeaderValue {
    let sec = if secure { "; Secure" } else { "" };
    HeaderValue::from_str(&format!("{CSRF_COOKIE}={sec}; SameSite=Strict; Path=/; Max-Age=0"))
        .expect("valid clear csrf cookie")
}

pub fn attach_csrf_cookie(mut resp: Response, csrf: &str, secure: bool) -> Response {
    resp.headers_mut()
        .append(SET_COOKIE, csrf_cookie_header(csrf, secure));
    resp
}

pub fn ensure_csrf_cookie(cookies: &HashMap<String, String>) -> (String, bool) {
    match cookies.get(CSRF_COOKIE).filter(|v| !v.is_empty() && v.len() <= 128) {
        Some(existing) => (existing.clone(), false),
        None => (random_token(), true),
    }
}

pub fn validate_host(headers: &HeaderMap, config: &AccountConfig) -> Result<String, Response> {
    let Some(host_val) = headers.get(HOST).and_then(|v| v.to_str().ok()) else {
        return Err(error_reply("INVALID_HOST", StatusCode::BAD_REQUEST));
    };
    if !config.host_allowed(host_val) {
        return Err(error_reply("INVALID_HOST", StatusCode::BAD_REQUEST));
    }
    Ok(host_val.to_string())
}

pub fn extract_origin_host(origin_or_referer: &str) -> Option<(String, String)> {
    let parsed = reqwest::Url::parse(origin_or_referer).ok()?;
    let host = parsed.host_str()?;
    let host_port = match parsed.port() {
        Some(p) => format!("{host}:{p}"),
        None => host.to_string(),
    };
    Some((parsed.scheme().to_ascii_lowercase(), host_port.to_ascii_lowercase()))
}

pub fn verify_same_origin_and_csrf(
    headers: &HeaderMap,
    request_host: &str,
    cookies: &HashMap<String, String>,
    submitted_csrf: Option<&str>,
    require_https_origin: bool,
) -> bool {
    let req_host_norm = request_host.trim().to_ascii_lowercase();
    let req_host_bare = strip_port(&req_host_norm).to_ascii_lowercase();

    let origin_ok = if let Some(origin) = headers.get(ORIGIN).and_then(|v| v.to_str().ok()) {
        match extract_origin_host(origin) {
            Some((scheme, host_port)) => {
                (!require_https_origin || scheme == "https")
                    && (host_port == req_host_norm || strip_port(&host_port) == req_host_bare)
            }
            None => false,
        }
    } else if let Some(referer) = headers.get(REFERER).and_then(|v| v.to_str().ok()) {
        match extract_origin_host(referer) {
            Some((scheme, host_port)) => {
                (!require_https_origin || scheme == "https")
                    && (host_port == req_host_norm || strip_port(&host_port) == req_host_bare)
            }
            None => false,
        }
    } else {
        false
    };
    if !origin_ok {
        return false;
    }

    let Some(cookie_csrf) = cookies.get(CSRF_COOKIE).filter(|s| !s.is_empty()) else {
        return false;
    };
    let supplied = submitted_csrf.or_else(|| {
        headers
            .get("X-CSRFToken")
            .and_then(|v| v.to_str().ok())
    });
    let Some(supplied) = supplied.filter(|s| !s.is_empty()) else {
        return false;
    };
    constant_time_str_eq(cookie_csrf, supplied)
}

pub fn parse_json_strings(
    headers: &HeaderMap,
    body: &[u8],
    required_keys: &[&str],
) -> Option<HashMap<String, String>> {
    let ct = headers.get(CONTENT_TYPE).and_then(|v| v.to_str().ok())?;
    let media_type = ct.split(';').next()?.trim();
    if media_type != "application/json" {
        return None;
    }
    let val: Value = serde_json::from_slice(body).ok()?;
    let obj = val.as_object()?;
    if obj.len() != required_keys.len() {
        return None;
    }
    let mut out = HashMap::with_capacity(required_keys.len());
    for &key in required_keys {
        let s = obj.get(key)?.as_str()?;
        out.insert(key.to_string(), s.to_string());
    }
    Some(out)
}

pub fn is_valid_device_name(value: &str) -> bool {
    let trimmed = value.trim();
    let len = trimmed.chars().count();
    (1..=64).contains(&len) && !value.chars().any(|c| c.is_control())
}

pub fn html_escape(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#x27;"),
            _ => out.push(ch),
        }
    }
    out
}

pub fn format_iso_utc(ms: i64) -> String {
    chrono::DateTime::from_timestamp_millis(ms)
        .map(|dt| dt.to_rfc3339_opts(chrono::SecondsFormat::Secs, true))
        .unwrap_or_default()
}

pub fn format_display_utc(ms: i64, with_seconds: bool) -> String {
    chrono::DateTime::from_timestamp_millis(ms)
        .map(|dt| {
            if with_seconds {
                dt.format("%Y-%m-%d %H:%M:%S UTC").to_string()
            } else {
                dt.format("%Y-%m-%d %H:%M UTC").to_string()
            }
        })
        .unwrap_or_default()
}

pub fn forbidden_csrf() -> Response {
    Response::builder()
        .status(StatusCode::FORBIDDEN)
        .header(CONTENT_TYPE, "application/json")
        .header(CACHE_CONTROL, "no-store")
        .body(Body::from(br#"{"error":"CSRF_FAILED"}"#.to_vec()))
        .expect("csrf response build failed")
}

#[allow(dead_code)]
fn _unused_into_response_check(r: Response) -> Response {
    r.into_response()
}
