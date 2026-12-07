use crate::http_util::{error_reply, json_reply, parse_json_strings};
use crate::push_wake::{WAKE_COOLDOWN_MS, WakeOutcome, valid_push_token};
use crate::routes::{JSON_BODY_LIMIT, check_post_json, parse_uuid_param, read_body_limited};
use crate::state::AppState;
use crate::store::{PRESENCE_TTL_MS, now_ms};
use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use serde_json::json;

pub async fn register_token(
    State(state): State<AppState>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(values) = parse_json_strings(&headers, &raw, &["provider", "token"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let provider = values["provider"].trim();
    let token = values["token"].trim();
    if provider.is_empty() && token.is_empty() {
        return match state.db.set_push_token(&sess, "", "").await {
            Ok(true) => json_reply(json!({ "provider": "", "registered": false }), StatusCode::OK),
            Ok(false) => error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT),
            Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
        };
    }
    if provider != "fcm" || !valid_push_token(token) {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    match state.db.set_push_token(&sess, "fcm", token).await {
        Ok(true) => json_reply(json!({ "provider": "fcm", "registered": true }), StatusCode::OK),
        Ok(false) => error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn wake_device(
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
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    if parse_json_strings(&headers, &raw, &[]).is_none() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    let Ok(Some(dev)) = state.db.get_user_device(sess.user_id, &device_id).await else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let now = now_ms();
    let online = dev.presence.is_some() && dev.last_seen_ms.is_some_and(|s| s > now - PRESENCE_TTL_MS);
    if online {
        return json_reply(json!({ "state": "already_online" }), StatusCode::OK);
    }
    if dev.push_provider != "fcm" || dev.push_token.is_empty() {
        return error_reply("PUSH_WAKE_UNAVAILABLE", StatusCode::CONFLICT);
    }
    if !state.fcm_configured() {
        return error_reply("PUSH_WAKE_UNCONFIGURED", StatusCode::SERVICE_UNAVAILABLE);
    }
    if let Some(wake_at) = dev.push_wake_at_ms {
        let elapsed = now - wake_at;
        if elapsed < WAKE_COOLDOWN_MS {
            let rem_ms = WAKE_COOLDOWN_MS - elapsed;
            let remaining = ((rem_ms + 999) / 1000).max(1);
            return json_reply(
                json!({ "error": "WAKE_RATE_LIMITED", "retry_after_seconds": remaining }),
                StatusCode::TOO_MANY_REQUESTS,
            );
        }
    }

    match state
        .push_sender
        .send_fcm_wake(state.config.fcm_service_account.as_deref(), &dev, now)
        .await
    {
        WakeOutcome::Sent => {
            let _ = state.db.update_push_wake_at(&dev.id, now).await;
            json_reply(json!({ "state": "wake_sent" }), StatusCode::ACCEPTED)
        }
        WakeOutcome::Unregistered => {
            let _ = state.db.clear_push_token_by_id(&dev.id).await;
            error_reply("PUSH_WAKE_UNAVAILABLE", StatusCode::CONFLICT)
        }
        WakeOutcome::Failed => error_reply("PUSH_WAKE_FAILED", StatusCode::BAD_GATEWAY),
    }
}
