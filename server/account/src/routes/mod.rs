pub mod account;
pub mod ai;
pub mod browser;
pub mod exchanges;
pub mod health;
pub mod memory;
pub mod notices;
pub mod push_wake;
pub mod realtime;
pub mod sync;

use crate::http_util::{
    SESSION_COOKIE, ensure_csrf_cookie, error_reply, forbidden_csrf, parse_cookies, validate_host,
    verify_same_origin_and_csrf,
};
use crate::state::AppState;
use crate::store::SessionRecord;
use axum::Router;
use axum::body::{Body, to_bytes};
use axum::extract::{Request, State};
use axum::http::{HeaderMap, StatusCode};
use axum::middleware::{self, Next};
use axum::response::Response;
use axum::routing::{delete, get, post};
use std::collections::HashMap;
use std::net::SocketAddr;
use std::time::Instant;
use uuid::Uuid;

pub const JSON_BODY_LIMIT: usize = 8192;

pub type RequestContext = (String, HashMap<String, String>, Option<SessionRecord>);

#[derive(Clone, Copy, Debug)]
pub struct PeerAddr(pub SocketAddr);

pub fn parse_uuid_param(raw: &str) -> Option<String> {
    Uuid::parse_str(raw.trim())
        .ok()
        .map(|u| u.hyphenated().to_string())
}

pub async fn load_session(
    state: &AppState,
    cookies: &HashMap<String, String>,
) -> Result<Option<SessionRecord>, Response> {
    let Some(key) = cookies.get(SESSION_COOKIE).filter(|k| !k.is_empty()) else {
        return Ok(None);
    };
    state
        .db
        .get_session(key, state.config.session_cookie_age_secs)
        .await
        .map_err(|_| error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR))
}

pub async fn check_get(state: &AppState, headers: &HeaderMap) -> Result<RequestContext, Response> {
    let host = validate_host(headers, &state.config)?;
    let cookies = parse_cookies(headers);
    let session = load_session(state, &cookies).await?;
    Ok((host, cookies, session))
}

pub async fn check_post_json(
    state: &AppState,
    headers: &HeaderMap,
) -> Result<RequestContext, Response> {
    let host = validate_host(headers, &state.config)?;
    let cookies = parse_cookies(headers);
    if !verify_same_origin_and_csrf(headers, &host, &cookies, None, state.config.secure_cookies) {
        return Err(forbidden_csrf());
    }
    let session = load_session(state, &cookies).await?;
    Ok((host, cookies, session))
}

pub fn csrf_for_response(cookies: &HashMap<String, String>) -> (String, bool) {
    ensure_csrf_cookie(cookies)
}

pub async fn read_body_limited(body: Body, max_bytes: usize) -> Result<Vec<u8>, Response> {
    to_bytes(body, max_bytes)
        .await
        .map(|b| b.to_vec())
        .map_err(|_| error_reply("PAYLOAD_TOO_LARGE", StatusCode::PAYLOAD_TOO_LARGE))
}

pub fn source_addr_hash(headers: &HeaderMap, peer: Option<&PeerAddr>, trust_proxy: bool) -> String {
    let raw = if trust_proxy {
        headers
            .get("X-Real-IP")
            .or_else(|| headers.get("X-Forwarded-For"))
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.split(',').next())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
    } else {
        None
    }
    .unwrap_or_else(|| peer.map(|p| p.0.ip().to_string()).unwrap_or_default());
    crate::auth::sha256_hex(raw.as_bytes())
}

async fn trace_request(State(state): State<AppState>, req: Request, next: Next) -> Response {
    let method = req.method().clone();
    let path = req.uri().path().to_string();
    let start = Instant::now();
    let resp = next.run(req).await;
    let status = resp.status().as_u16();
    state.metrics.record_http(status);
    let latency_ms = start.elapsed().as_millis() as u64;
    if path == "/healthz" {
        tracing::debug!(method = %method, path = %path, status, latency_ms, "http_request");
    } else {
        tracing::info!(method = %method, path = %path, status, latency_ms, "http_request");
    }
    resp
}

pub fn build_router(state: AppState) -> Router {
    let metrics_state = state.clone();
    Router::new()
        // Health, readiness & Prometheus metrics
        .route("/healthz", get(health::healthz))
        .route("/readyz", get(health::readyz))
        .route("/metrics", get(health::metrics))
        // Built-in distributed realtime WebSocket gateway
        .route("/v1/realtime/inbox", get(realtime::inbox_ws))
        .route("/v1/realtime/reply", get(realtime::reply_ws))
        // Browser UI & static web assets
        .route("/", get(browser::home))
        .route("/login", post(browser::sign_in))
        .route("/logout", post(browser::sign_out))
        .route("/devices/{device_id}", get(browser::detail))
        .route("/devices/{device_id}/confirm", post(browser::check_device))
        .route("/devices/{device_id}/memory", get(browser::device_memory))
        .route("/assets/{filename}", get(browser::asset))
        // Memory access & authorization
        .route("/v1/account/devices/{device_id}/memory-access", post(memory::open_access))
        .route(
            "/v1/account/memory-access/{access_id}/exchange/{exchange_id}",
            get(exchanges::client_get).post(exchanges::client_post),
        )
        .route(
            "/v1/account/device/memory-access/{access_id}/exchange/{exchange_id}",
            get(exchanges::device_get).post(exchanges::device_post),
        )
        .route(
            "/v1/account/device/memory-access/{access_id}/exchange/{exchange_id}/progress",
            post(exchanges::progress),
        )
        .route("/v1/account/device/memory-inbox", get(exchanges::inbox))
        .route(
            "/v1/account/device/foreground-key",
            get(memory::foreground_key_get).post(memory::foreground_key_post),
        )
        .route("/v1/account/foreground/retire-client-key", post(memory::retire_client_key))
        .route("/v1/account/device/memory-key", post(memory::bind_device_key))
        .route("/v1/account/memory-access/{access_id}", get(memory::client_access))
        .route("/v1/account/memory-access/{access_id}/release", post(memory::release_access))
        .route("/v1/account/memory-access/{access_id}/key", post(memory::bind_client_key))
        .route("/v1/account/device/memory-access/{access_id}", get(memory::verify_access))
        // Review listener notices
        .route("/v1/account/devices/{device_id}/review-listeners", post(notices::subscribe))
        .route("/v1/account/devices/{device_id}/review-listeners/revoke", post(notices::revoke))
        .route("/v1/account/review-notice", get(notices::check_latest))
        .route("/v1/account/review-notice/self", delete(notices::release))
        .route("/v1/account/review-notice/{challenge}", get(notices::check_challenge))
        .route("/v1/account/device/review-notice", post(notices::confirm))
        // Managed AI Gateway
        .route("/v1/ai/models", get(ai::list_models))
        .route("/v1/ai/quota", get(ai::get_quota))
        .route("/v1/ai/chat/completions", post(ai::chat_completions))
        // Zero-Knowledge E2EE Cloud Sync Vault
        .route("/v1/sync/vault", get(sync::get_vault))
        .route("/v1/sync/vault/init", post(sync::init_vault))
        .route("/v1/sync/pull", get(sync::pull))
        .route("/v1/sync/push", post(sync::push))
        // Account, devices, presence, push wake
        .route("/v1/account", delete(account::delete_account))
        .route("/v1/account/session", get(account::session))
        .route("/v1/account/register", post(account::register))
        .route("/v1/account/password", post(account::change_password))
        .route("/v1/account/login", post(account::sign_in))
        .route("/v1/account/logout", post(account::sign_out))
        .route("/v1/account/device/registration", get(account::active_registration))
        .route("/v1/account/device/push-token", post(push_wake::register_token))
        .route("/v1/account/device-name", post(account::rename_device))
        .route("/v1/account/presence", post(account::presence))
        .route("/v1/account/presence/confirm", post(account::confirm_presence))
        .route("/v1/account/devices/{device_id}/wake", post(push_wake::wake_device))
        .route("/v1/account/devices/{device_id}/confirm", post(account::check_device))
        .route(
            "/v1/account/devices/{device_id}",
            get(account::device_detail).delete(account::delete_device),
        )
        .route("/v1/account/devices", get(account::devices_get).post(account::devices_post))
        .layer(middleware::from_fn_with_state(metrics_state, trace_request))
        .with_state(state)
}
