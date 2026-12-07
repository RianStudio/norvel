use crate::http_util::{
    attach_csrf_cookie, clear_csrf_cookie_header, clear_session_cookie_header, error_reply,
    format_display_utc, html_escape, parse_cookies, validate_host, verify_same_origin_and_csrf,
};
use crate::routes::account::{StartSessionOutcome, attach_auth_cookies, perform_start_session};
use crate::routes::{
    JSON_BODY_LIMIT, PeerAddr, csrf_for_response, load_session, parse_uuid_param,
    read_body_limited, source_addr_hash,
};
use crate::state::AppState;
use crate::store::{CONFIRMATION_TTL_MS, PRESENCE_TTL_MS, now_ms};
use axum::Extension;
use axum::body::Body;
use axum::extract::{Path, Query, State};
use axum::http::header::{
    CACHE_CONTROL, CONTENT_SECURITY_POLICY, CONTENT_TYPE, LOCATION, REFERRER_POLICY, SET_COOKIE,
    X_CONTENT_TYPE_OPTIONS,
};
use axum::http::{HeaderMap, HeaderValue, StatusCode};
use axum::response::Response;
use std::collections::HashMap;

const BASE_CSP: &str =
    "default-src 'none'; style-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'";
const MEMORY_CSP: &str =
    "default-src 'none'; style-src 'self'; script-src 'self'; connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'";

fn html_response(body: String, status: StatusCode, csp: &str) -> Response {
    Response::builder()
        .status(status)
        .header(CONTENT_TYPE, "text/html; charset=utf-8")
        .header(CACHE_CONTROL, "no-store")
        .header(REFERRER_POLICY, "same-origin")
        .header(X_CONTENT_TYPE_OPTIONS, "nosniff")
        .header(CONTENT_SECURITY_POLICY, csp)
        .body(Body::from(body))
        .expect("html response build failed")
}

fn redirect_see_other(location: &str) -> Response {
    Response::builder()
        .status(StatusCode::SEE_OTHER)
        .header(LOCATION, HeaderValue::from_str(location).expect("valid redirect"))
        .header(CACHE_CONTROL, "no-store")
        .body(Body::empty())
        .expect("redirect response build failed")
}

fn parse_form_urlencoded(headers: &HeaderMap, body: &[u8]) -> Option<HashMap<String, String>> {
    let ct = headers.get(CONTENT_TYPE).and_then(|v| v.to_str().ok())?;
    let media_type = ct.split(';').next()?.trim();
    if media_type != "application/x-www-form-urlencoded" {
        return None;
    }
    let text = std::str::from_utf8(body).ok()?;
    let mut map = HashMap::new();
    for pair in text.split('&') {
        if pair.is_empty() {
            continue;
        }
        let (k, v) = pair.split_once('=').unwrap_or((pair, ""));
        map.insert(percent_decode_plus(k)?, percent_decode_plus(v)?);
    }
    Some(map)
}

fn percent_decode_plus(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b'%' => {
                if i + 2 >= bytes.len() {
                    return None;
                }
                let hi = hex_nibble(bytes[i + 1])?;
                let lo = hex_nibble(bytes[i + 2])?;
                out.push((hi << 4) | lo);
                i += 3;
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8(out).ok()
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn page_shell(title: &str, extra_head: &str, body_inner: &str) -> String {
    format!(
        r#"<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
{extra_head}<title>{}</title>
<link rel="stylesheet" href="/assets/themes.css">
<link rel="stylesheet" href="/assets/styles.css">
</head>
<body class="account">
<main>
{body_inner}
</main>
</body>
</html>
"#,
        html_escape(title)
    )
}

pub async fn home(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<HashMap<String, String>>,
) -> Response {
    if let Err(resp) = validate_host(&headers, &state.config) {
        return resp;
    }
    let cookies = parse_cookies(&headers);
    let sess = match load_session(&state, &cookies).await {
        Ok(s) => s,
        Err(resp) => return resp,
    };
    let (csrf, set_csrf) = csrf_for_response(&cookies);
    let csrf_esc = html_escape(&csrf);

    let html = if let Some(sess) = sess {
        let Ok(devices) = state.db.list_user_devices(sess.user_id).await else {
            return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
        };
        let cutoff = now_ms() - PRESENCE_TTL_MS;
        let mut list_items = String::new();
        for dev in &devices {
            let online = dev.presence.is_some() && dev.last_seen_ms.is_some_and(|s| s > cutoff);
            let status_label = if online { "Online" } else { "Offline" };
            list_items.push_str(&format!(
                r#"<li><a href="/devices/{id}">{name}</a> <span class="secondary">({status})</span></li>"#,
                id = html_escape(&dev.id),
                name = html_escape(&dev.name),
                status = status_label,
            ));
        }
        if list_items.is_empty() {
            list_items.push_str(r#"<li class="secondary">No paired devices yet.</li>"#);
        }
        let body = format!(
            r#"<header class="masthead">
<h1 id="heading">Devices</h1>
<form method="post" action="/logout">
<input type="hidden" name="csrfmiddlewaretoken" value="{csrf}">
<span class="secondary">{username}</span>
<button type="submit">Sign out</button>
</form>
</header>
<section class="panel">
<h2 class="section-heading">Your AI devices</h2>
<ul class="devices">
{list_items}
</ul>
</section>"#,
            csrf = csrf_esc,
            username = html_escape(&sess.username),
        );
        page_shell("Norvel Account", "", &body)
    } else {
        let feedback = match query.get("error").map(String::as_str) {
            Some("rate") => r#"<p id="feedback" role="alert">Too many sign-in attempts. Please wait a minute.</p>"#,
            Some(_) => r#"<p id="feedback" role="alert">Invalid username or password.</p>"#,
            None => "",
        };
        let body = format!(
            r#"<header class="masthead">
<h1 id="heading">Sign in</h1>
</header>
<section class="panel">
{feedback}
<form method="post" action="/login">
<input type="hidden" name="csrfmiddlewaretoken" value="{csrf}">
<label for="username">Username</label>
<input id="username" name="username" type="text" autocomplete="username" required>
<label for="password">Password</label>
<input id="password" name="password" type="password" autocomplete="current-password" required>
<button id="submit" type="submit">Sign in</button>
</form>
</section>"#,
            feedback = feedback,
            csrf = csrf_esc,
        );
        page_shell("Sign in — Norvel", "", &body)
    };

    let mut resp = html_response(html, StatusCode::OK, BASE_CSP);
    if set_csrf {
        resp = attach_csrf_cookie(resp, &csrf, state.config.secure_cookies);
    }
    resp
}

pub async fn sign_in(
    State(state): State<AppState>,
    peer: Option<Extension<PeerAddr>>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let host = match validate_host(&headers, &state.config) {
        Ok(h) => h,
        Err(resp) => return resp,
    };
    let cookies = parse_cookies(&headers);
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let Some(form) = parse_form_urlencoded(&headers, &raw) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let submitted_csrf = form.get("csrfmiddlewaretoken").map(String::as_str);
    if !verify_same_origin_and_csrf(
        &headers,
        &host,
        &cookies,
        submitted_csrf,
        state.config.secure_cookies,
    ) {
        return html_response(
            page_shell(
                "Forbidden",
                "",
                r#"<h1 id="heading">Forbidden</h1><p id="feedback">CSRF verification failed.</p>"#,
            ),
            StatusCode::FORBIDDEN,
            BASE_CSP,
        );
    }
    let existing = match load_session(&state, &cookies).await {
        Ok(s) => s,
        Err(resp) => return resp,
    };
    let username = form.get("username").map(String::as_str).unwrap_or("");
    let password = form.get("password").map(String::as_str).unwrap_or("");
    let src = source_addr_hash(
        &headers,
        peer.as_ref().map(|Extension(p)| p),
        state.config.trust_proxy,
    );
    match perform_start_session(
        &state,
        existing.as_ref().map(|s| s.session_key.as_str()),
        &src,
        username,
        password,
    )
    .await
    {
        Ok(StartSessionOutcome::Ok { session_key, csrf }) => attach_auth_cookies(
            redirect_see_other("/"),
            &session_key,
            &csrf,
            state.config.session_cookie_age_secs,
            state.config.secure_cookies,
        ),
        Ok(StartSessionOutcome::RateLimited) => redirect_see_other("/?error=rate"),
        Ok(StartSessionOutcome::BadInput | StartSessionOutcome::InvalidCredentials) => {
            redirect_see_other("/?error=invalid")
        }
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn sign_out(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
    let host = match validate_host(&headers, &state.config) {
        Ok(h) => h,
        Err(resp) => return resp,
    };
    let cookies = parse_cookies(&headers);
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let Some(form) = parse_form_urlencoded(&headers, &raw) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let submitted_csrf = form.get("csrfmiddlewaretoken").map(String::as_str);
    if !verify_same_origin_and_csrf(
        &headers,
        &host,
        &cookies,
        submitted_csrf,
        state.config.secure_cookies,
    ) {
        return html_response(
            page_shell(
                "Forbidden",
                "",
                r#"<h1 id="heading">Forbidden</h1><p id="feedback">CSRF verification failed.</p>"#,
            ),
            StatusCode::FORBIDDEN,
            BASE_CSP,
        );
    }
    let existing = load_session(&state, &cookies).await.ok().flatten();
    let _ = state
        .db
        .end_session(existing.as_ref().map(|s| s.session_key.as_str()))
        .await;
    let mut resp = redirect_see_other("/");
    resp.headers_mut().append(
        SET_COOKIE,
        clear_session_cookie_header(state.config.secure_cookies),
    );
    resp.headers_mut().append(
        SET_COOKIE,
        clear_csrf_cookie_header(state.config.secure_cookies),
    );
    resp
}

pub async fn detail(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = validate_host(&headers, &state.config) {
        return resp;
    }
    let cookies = parse_cookies(&headers);
    let Ok(Some(sess)) = load_session(&state, &cookies).await else {
        return redirect_see_other("/");
    };
    let Some(device_id) = parse_uuid_param(&device_id_raw) else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let Ok(Some(dev)) = state.db.get_user_device(sess.user_id, &device_id).await else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let (csrf, set_csrf) = csrf_for_response(&cookies);
    let now = now_ms();
    let online = dev.presence.is_some() && dev.last_seen_ms.is_some_and(|s| s > now - PRESENCE_TTL_MS);
    let connection_text = match (online, dev.last_seen_ms) {
        (true, _) => "Online".to_string(),
        (false, Some(ms)) => format!("Offline (last seen {})", format_display_utc(ms, false)),
        (false, None) => "Offline".to_string(),
    };

    let (status_text, pending_refresh, can_confirm) = match (dev.requested_at_ms, dev.confirmed_at_ms) {
        (_, Some(conf_ms)) => (
            format!("Confirmed at {}", format_display_utc(conf_ms, true)),
            false,
            online && dev.requested_at_ms.is_none_or(|req| req <= now - CONFIRMATION_TTL_MS),
        ),
        (Some(req_ms), None) if req_ms > now - CONFIRMATION_TTL_MS => (
            format!(
                "Confirmation pending (requested {})",
                format_display_utc(req_ms, true)
            ),
            true,
            false,
        ),
        (Some(req_ms), None) => (
            format!(
                "Confirmation expired (requested {})",
                format_display_utc(req_ms, true)
            ),
            false,
            online,
        ),
        (None, None) => ("Not yet confirmed in this session.".to_string(), false, online),
    };

    let extra_head = if pending_refresh {
        "<meta http-equiv=\"refresh\" content=\"4\">\n"
    } else {
        ""
    };
    let confirm_form = if can_confirm {
        format!(
            r#"<form method="post" action="/devices/{id}/confirm">
<input type="hidden" name="csrfmiddlewaretoken" value="{csrf}">
<button type="submit">Confirm device presence</button>
</form>"#,
            id = html_escape(&dev.id),
            csrf = html_escape(&csrf),
        )
    } else {
        String::new()
    };
    let memory_link = if online {
        format!(
            r#"<p><a href="/devices/{id}/memory">Inspect memories</a></p>"#,
            id = html_escape(&dev.id),
        )
    } else {
        String::new()
    };

    let body = format!(
        r#"<header class="masthead">
<h1 id="heading">{name}</h1>
<a href="/">All devices</a>
</header>
<section class="panel">
<p id="connection">{connection}</p>
<p id="status">{status}</p>
{confirm_form}
{memory_link}
<p class="machine-value">{id}</p>
</section>"#,
        name = html_escape(&dev.name),
        connection = html_escape(&connection_text),
        status = html_escape(&status_text),
        id = html_escape(&dev.id),
    );

    let mut resp = html_response(page_shell(&dev.name, extra_head, &body), StatusCode::OK, BASE_CSP);
    if set_csrf {
        resp = attach_csrf_cookie(resp, &csrf, state.config.secure_cookies);
    }
    resp
}

pub async fn check_device(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let host = match validate_host(&headers, &state.config) {
        Ok(h) => h,
        Err(resp) => return resp,
    };
    let cookies = parse_cookies(&headers);
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(resp) => return resp,
    };
    let Some(form) = parse_form_urlencoded(&headers, &raw) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let submitted_csrf = form.get("csrfmiddlewaretoken").map(String::as_str);
    if !verify_same_origin_and_csrf(
        &headers,
        &host,
        &cookies,
        submitted_csrf,
        state.config.secure_cookies,
    ) {
        return html_response(
            page_shell(
                "Forbidden",
                "",
                r#"<h1 id="heading">Forbidden</h1><p id="feedback">CSRF verification failed.</p>"#,
            ),
            StatusCode::FORBIDDEN,
            BASE_CSP,
        );
    }
    let Ok(Some(sess)) = load_session(&state, &cookies).await else {
        return redirect_see_other("/");
    };
    let Some(device_id) = parse_uuid_param(&device_id_raw) else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let Ok(Some(dev)) = state
        .db
        .request_device_confirmation(sess.user_id, &device_id)
        .await
    else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    redirect_see_other(&format!("/devices/{}", dev.id))
}

pub async fn device_memory(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = validate_host(&headers, &state.config) {
        return resp;
    }
    let cookies = parse_cookies(&headers);
    let Ok(Some(sess)) = load_session(&state, &cookies).await else {
        return redirect_see_other("/");
    };
    let Some(device_id) = parse_uuid_param(&device_id_raw) else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let Ok(Some(dev)) = state.db.get_user_device(sess.user_id, &device_id).await else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let (csrf, set_csrf) = csrf_for_response(&cookies);
    let body = format!(
        r#"<header class="masthead">
<h1 id="heading">{name}</h1>
<a href="/devices/{id}">Back to device</a>
</header>
<section id="memory" class="panel" data-device="{id}">
<input type="hidden" name="csrfmiddlewaretoken" value="{csrf}">
<p id="status">Connecting...</p>
<div id="controls"></div>
<ul class="memories"></ul>
</section>
<script type="module" src="/assets/account-memory.js"></script>"#,
        name = html_escape(&dev.name),
        id = html_escape(&dev.id),
        csrf = html_escape(&csrf),
    );
    let mut resp = html_response(
        page_shell(&format!("{} — Memory", dev.name), "", &body),
        StatusCode::OK,
        MEMORY_CSP,
    );
    if set_csrf {
        resp = attach_csrf_cookie(resp, &csrf, state.config.secure_cookies);
    }
    resp
}

pub async fn asset(
    State(state): State<AppState>,
    Path(filename): Path<String>,
    headers: HeaderMap,
) -> Response {
    if let Err(resp) = validate_host(&headers, &state.config) {
        return resp;
    }
    let (rel_path, content_type) = match filename.as_str() {
        "account-memory.js" => ("account/account-memory.js", "text/javascript; charset=utf-8"),
        "hpke.js" => ("account/hpke.js", "text/javascript; charset=utf-8"),
        "themes.css" => ("assets/web/themes.css", "text/css; charset=utf-8"),
        "styles.css" => ("assets/web/styles.css", "text/css; charset=utf-8"),
        _ => return error_reply("ASSET_NOT_FOUND", StatusCode::NOT_FOUND),
    };
    let full_path = state.config.web_dir.join(rel_path);
    let Ok(bytes) = tokio::fs::read(&full_path).await else {
        return error_reply("ASSET_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    Response::builder()
        .status(StatusCode::OK)
        .header(CONTENT_TYPE, content_type)
        .header(CACHE_CONTROL, "no-store")
        .header(X_CONTENT_TYPE_OPTIONS, "nosniff")
        .body(Body::from(bytes))
        .expect("asset response build failed")
}
