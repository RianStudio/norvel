use crate::http_util::{error_reply, parse_cookies, validate_host};
use crate::routes::{load_session, parse_uuid_param};
use crate::state::AppState;
use axum::extract::State;
use axum::extract::ws::WebSocketUpgrade;
use axum::http::header::ORIGIN;
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;

const ACCESS_HEADER: &str = "X-Norvel-Access";
const EXCHANGE_HEADER: &str = "X-Norvel-Exchange";

pub async fn inbox_ws(
    State(state): State<AppState>,
    headers: HeaderMap,
    ws: WebSocketUpgrade,
) -> Response {
    if headers.contains_key(ORIGIN) {
        return error_reply("ORIGIN_FORBIDDEN", StatusCode::FORBIDDEN);
    }
    if let Err(resp) = validate_host(&headers, &state.config) {
        return resp;
    }
    let cookies = parse_cookies(&headers);
    let Ok(Some(sess)) = load_session(&state, &cookies).await else {
        return error_reply("LOGIN_REQUIRED", StatusCode::FORBIDDEN);
    };
    let Ok(Some(lease)) = state.db.active_realtime_lease(&sess).await else {
        return error_reply("REALTIME_UNAVAILABLE", StatusCode::FORBIDDEN);
    };
    let Some(slot) = state.realtime.try_acquire_slot() else {
        return error_reply("REALTIME_BUSY", StatusCode::SERVICE_UNAVAILABLE);
    };
    state.realtime.upgrade(ws, slot, lease, "inbox")
}

pub async fn reply_ws(
    State(state): State<AppState>,
    headers: HeaderMap,
    ws: WebSocketUpgrade,
) -> Response {
    if headers.contains_key(ORIGIN) {
        return error_reply("ORIGIN_FORBIDDEN", StatusCode::FORBIDDEN);
    }
    if let Err(resp) = validate_host(&headers, &state.config) {
        return resp;
    }
    let cookies = parse_cookies(&headers);
    let Ok(Some(sess)) = load_session(&state, &cookies).await else {
        return error_reply("LOGIN_REQUIRED", StatusCode::FORBIDDEN);
    };
    let Some(access_id) = headers
        .get(ACCESS_HEADER)
        .and_then(|v| v.to_str().ok())
        .and_then(parse_uuid_param)
    else {
        return error_reply("REALTIME_UNAVAILABLE", StatusCode::FORBIDDEN);
    };
    let Some(exchange_id) = headers
        .get(EXCHANGE_HEADER)
        .and_then(|v| v.to_str().ok())
        .and_then(parse_uuid_param)
    else {
        return error_reply("REALTIME_UNAVAILABLE", StatusCode::FORBIDDEN);
    };
    let Ok(Some(access)) = state.db.client_memory_access(&sess, &access_id).await else {
        return error_reply("REALTIME_UNAVAILABLE", StatusCode::FORBIDDEN);
    };
    if access.client_key.is_empty() || access.device_memory_key.is_empty() {
        return error_reply("REALTIME_UNAVAILABLE", StatusCode::FORBIDDEN);
    }
    let Some(route) = state
        .exchanges
        .get_exchange(&access_id, &exchange_id)
        .await
        .and_then(|entry| entry.reply_route)
    else {
        return error_reply("REALTIME_UNAVAILABLE", StatusCode::FORBIDDEN);
    };
    let Some(slot) = state.realtime.try_acquire_slot() else {
        return error_reply("REALTIME_BUSY", StatusCode::SERVICE_UNAVAILABLE);
    };
    state.realtime.upgrade(ws, slot, route, "reply")
}
