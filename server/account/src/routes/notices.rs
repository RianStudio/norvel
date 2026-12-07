use crate::auth::sha256_hex;
use crate::http_util::{error_reply, json_reply, parse_json_strings, validate_host};
use crate::routes::{JSON_BODY_LIMIT, check_post_json, parse_uuid_param, read_body_limited};
use crate::state::AppState;
use crate::store::{PRESENCE_TTL_MS, ReviewListenerRecord, now_ms};
use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::header::AUTHORIZATION;
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use serde_json::json;

fn is_hex_64(value: &str) -> bool {
    value.len() == 64 && value.bytes().all(|b| matches!(b, b'0'..=b'9' | b'a'..=b'f'))
}

async fn find_listener(state: &AppState, headers: &HeaderMap) -> Option<ReviewListenerRecord> {
    let auth = headers.get(AUTHORIZATION)?.to_str().ok()?;
    let token = auth.strip_prefix("Bearer ")?;
    if !is_hex_64(token) {
        return None;
    }
    let digest = sha256_hex(token.as_bytes());
    state.db.find_review_listener(&digest).await.ok().flatten()
}

pub async fn subscribe(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Some(device_id) = parse_uuid_param(&device_id_raw) else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let Ok(Some(dev)) = state.db.get_user_device(sess.user_id, &device_id).await else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(data) = parse_json_strings(&headers, &raw, &["digest"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let digest = &data["digest"];
    if !is_hex_64(digest) {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    match state.db.subscribe_review_listener(&dev.id, digest).await {
        Ok(Ok(())) => json_reply(json!({ "enabled": true }), StatusCode::OK),
        Ok(Err(code)) => error_reply(code, StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn revoke(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Some(device_id) = parse_uuid_param(&device_id_raw) else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let Ok(Some(dev)) = state.db.get_user_device(sess.user_id, &device_id).await else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    if parse_json_strings(&headers, &raw, &[]).is_none() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    if state.db.revoke_review_listeners(&dev.id).await.is_err() {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    }
    json_reply(json!({}), StatusCode::OK)
}

pub async fn check_latest(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(r) = validate_host(&headers, &state.config) {
        return r;
    }
    check_impl(&state, &headers, None).await
}

pub async fn check_challenge(
    State(state): State<AppState>,
    Path(challenge_raw): Path<String>,
    headers: HeaderMap,
) -> Response {
    if let Err(r) = validate_host(&headers, &state.config) {
        return r;
    }
    let Some(challenge) = parse_uuid_param(&challenge_raw) else {
        return error_reply("NOT_FOUND", StatusCode::NOT_FOUND);
    };
    check_impl(&state, &headers, Some(challenge)).await
}

async fn check_impl(state: &AppState, headers: &HeaderMap, challenge: Option<String>) -> Response {
    let Some(subscription) = find_listener(state, headers).await else {
        return error_reply("NOTICE_GRANT_REQUIRED", StatusCode::FORBIDDEN);
    };
    let dev = &subscription.device;
    let now = now_ms();
    let Some(lease) = dev.presence.as_deref() else {
        return error_reply("HOST_OFFLINE", StatusCode::CONFLICT);
    };
    if dev.last_seen_ms.is_none_or(|s| s <= now - PRESENCE_TTL_MS) {
        return error_reply("HOST_OFFLINE", StatusCode::CONFLICT);
    }
    match challenge {
        None => {
            let pending = state
                .review_signals
                .get_or_create_challenge(&dev.id, lease)
                .await;
            json_reply(json!({ "challenge": pending }), StatusCode::OK)
        }
        Some(ch) => match state
            .review_signals
            .read_signal(&dev.id, lease, &ch)
            .await
        {
            None => json_reply(json!({}), StatusCode::ACCEPTED),
            Some(signal) => json_reply(json!({ "signal": signal }), StatusCode::OK),
        },
    }
}

pub async fn confirm(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::FORBIDDEN);
    };
    let Ok(Some(dev)) = state.db.current_device(&sess).await else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::FORBIDDEN);
    };
    let Some(lease) = dev.presence.as_deref() else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::FORBIDDEN);
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(data) = parse_json_strings(&headers, &raw, &["challenge", "signal"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let Some(challenge) = parse_uuid_param(&data["challenge"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let signal = if data["signal"].is_empty() {
        String::new()
    } else {
        match parse_uuid_param(&data["signal"]) {
            Some(s) => s,
            None => return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST),
        }
    };
    if !state
        .review_signals
        .confirm_challenge(&dev.id, lease, &challenge, &signal)
        .await
    {
        return error_reply("EXPIRED", StatusCode::CONFLICT);
    }
    json_reply(json!({}), StatusCode::OK)
}

pub async fn release(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if let Err(r) = validate_host(&headers, &state.config) {
        return r;
    }
    // Cookie sessions have no authority on this Bearer-only revocation endpoint.
    let Some(subscription) = find_listener(&state, &headers).await else {
        return error_reply("NOTICE_GRANT_REQUIRED", StatusCode::FORBIDDEN);
    };
    if state.db.delete_review_listener(subscription.id).await.is_err() {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    }
    json_reply(json!({}), StatusCode::OK)
}
