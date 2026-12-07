use crate::cache::{
    ClientPostOutcome, DevicePostOutcome, MAX_SEQUENCE, MIN_ENVELOPE_BYTES, PROGRESS_LIMIT,
    ProgressOutcome, REQUEST_LIMIT, RESPONSE_LIMIT,
};
use crate::http_util::{binary_reply, error_reply, json_reply};
use crate::routes::{check_get, check_post_json, parse_uuid_param, read_body_limited};
use crate::state::AppState;
use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::header::CONTENT_TYPE;
use axum::http::{HeaderMap, HeaderValue, StatusCode};
use axum::response::Response;
use serde_json::json;
use uuid::Uuid;

const STREAM_HEADER: &str = "X-Norvel-Stream";
const REPLY_WAKE_HEADER: &str = "X-Norvel-Reply-Wake";
const SEQUENCE_HEADER: &str = "X-Norvel-Sequence";

fn missing() -> Response {
    error_reply("MEMORY_EXCHANGE_UNAVAILABLE", StatusCode::NOT_FOUND)
}

fn check_binary_headers(headers: &HeaderMap) -> bool {
    headers
        .get(CONTENT_TYPE)
        .and_then(|v| v.to_str().ok())
        .and_then(|ct| ct.split(';').next())
        .map(str::trim)
        == Some("application/octet-stream")
}

fn header_eq_one(headers: &HeaderMap, name: &str) -> bool {
    headers
        .get(name)
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v == "1")
}

fn parse_seq_header(raw: &str, min: usize) -> Option<usize> {
    if raw.is_empty() || raw.len() > 3 || !raw.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let val = raw.parse::<usize>().ok()?;
    if val >= min && val <= MAX_SEQUENCE {
        Some(val)
    } else {
        None
    }
}

pub async fn client_get(
    State(state): State<AppState>,
    Path((access_raw, exchange_raw)): Path<(String, String)>,
    headers: HeaderMap,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let (Some(access_id), Some(exchange_id)) = (parse_uuid_param(&access_raw), parse_uuid_param(&exchange_raw)) else {
        return missing();
    };
    let Ok(Some(access)) = state.db.client_memory_access(&sess, &access_id).await else {
        return missing();
    };
    if access.client_key.is_empty() || access.device_memory_key.is_empty() {
        return missing();
    }
    let Some(entry) = state.exchanges.get_exchange(&access_id, &exchange_id).await else {
        return missing();
    };
    if let Some(final_bytes) = entry.final_response {
        return binary_reply(final_bytes);
    }
    if entry.streaming
        && let Some(after_val) = headers.get(SEQUENCE_HEADER)
    {
        let Ok(raw) = after_val.to_str() else {
            return error_reply("INVALID_SEQUENCE", StatusCode::BAD_REQUEST);
        };
        let Some(after) = parse_seq_header(raw, 0) else {
            return error_reply("INVALID_SEQUENCE", StatusCode::BAD_REQUEST);
        };
        if entry.sequence > after
            && let Some(prefix) = entry.prefix
        {
            let mut resp = binary_reply(prefix);
            resp.headers_mut().insert(
                SEQUENCE_HEADER,
                HeaderValue::from_str(&entry.sequence.to_string()).expect("valid sequence header"),
            );
            return resp;
        }
    }
    json_reply(json!({}), StatusCode::ACCEPTED)
}

pub async fn client_post(
    State(state): State<AppState>,
    Path((access_raw, exchange_raw)): Path<(String, String)>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let (Some(access_id), Some(exchange_id)) = (parse_uuid_param(&access_raw), parse_uuid_param(&exchange_raw)) else {
        return missing();
    };
    let Ok(Some(access)) = state.db.client_memory_access(&sess, &access_id).await else {
        return missing();
    };
    if access.client_key.is_empty() || access.device_memory_key.is_empty() {
        return missing();
    }
    if !check_binary_headers(&headers) {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    }
    let Ok(packet) = read_body_limited(body, REQUEST_LIMIT).await else {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    };
    if packet.len() < MIN_ENVELOPE_BYTES || packet.len() > REQUEST_LIMIT {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    }
    let streaming = header_eq_one(&headers, STREAM_HEADER);
    let notify = streaming && header_eq_one(&headers, REPLY_WAKE_HEADER);
    match state
        .exchanges
        .post_client_request(
            state.db.as_ref(),
            sess.user_id,
            &access.lease,
            &access_id,
            &exchange_id,
            packet,
            streaming,
            notify,
        )
        .await
    {
        ClientPostOutcome::Accepted { reply_wake, wake_lease } => {
            if wake_lease && let Ok(lease_uuid) = Uuid::parse_str(&access.lease) {
                state.wake_bus.publish(lease_uuid).await;
            }
            let mut resp = json_reply(json!({}), StatusCode::ACCEPTED);
            if reply_wake {
                resp.headers_mut()
                    .insert(REPLY_WAKE_HEADER, HeaderValue::from_static("1"));
            }
            resp
        }
        ClientPostOutcome::Conflict => error_reply("EXCHANGE_CONFLICT", StatusCode::CONFLICT),
        ClientPostOutcome::DeviceBusy => error_reply("DEVICE_BUSY", StatusCode::CONFLICT),
    }
}

pub async fn inbox(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Ok(Some(dev)) = state.db.current_device(&sess).await else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT);
    };
    let Some(lease) = dev.presence.as_deref() else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT);
    };
    if let Some((access_id, exchange_id)) = state
        .exchanges
        .poll_inbox(state.db.as_ref(), &sess, lease)
        .await
    {
        json_reply(json!({ "access_id": access_id, "exchange_id": exchange_id }), StatusCode::OK)
    } else {
        json_reply(json!({}), StatusCode::OK)
    }
}

pub async fn device_get(
    State(state): State<AppState>,
    Path((access_raw, exchange_raw)): Path<(String, String)>,
    headers: HeaderMap,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let (Some(access_id), Some(exchange_id)) = (parse_uuid_param(&access_raw), parse_uuid_param(&exchange_raw)) else {
        return missing();
    };
    let Ok(Some(access)) = state.db.device_memory_access(&sess, &access_id).await else {
        return missing();
    };
    if access.client_key.is_empty() || access.device_memory_key.is_empty() {
        return missing();
    }
    let Some(entry) = state.exchanges.get_exchange(&access_id, &exchange_id).await else {
        return missing();
    };
    if entry.final_response.is_some() {
        return missing();
    }
    let mut resp = binary_reply(entry.request);
    if entry.streaming {
        resp.headers_mut()
            .insert(STREAM_HEADER, HeaderValue::from_static("1"));
    }
    resp
}

pub async fn device_post(
    State(state): State<AppState>,
    Path((access_raw, exchange_raw)): Path<(String, String)>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let (Some(access_id), Some(exchange_id)) = (parse_uuid_param(&access_raw), parse_uuid_param(&exchange_raw)) else {
        return missing();
    };
    let Ok(Some(access)) = state.db.device_memory_access(&sess, &access_id).await else {
        return missing();
    };
    if access.client_key.is_empty() || access.device_memory_key.is_empty() {
        return missing();
    }
    if !check_binary_headers(&headers) {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    }
    let Ok(packet) = read_body_limited(body, RESPONSE_LIMIT).await else {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    };
    if packet.len() < MIN_ENVELOPE_BYTES || packet.len() > RESPONSE_LIMIT {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    }
    match state
        .exchanges
        .post_device_response(&access.lease, &access_id, &exchange_id, packet)
        .await
    {
        DevicePostOutcome::Ok(route) => {
            if let Some(reply_route) = route {
                state.wake_bus.publish(reply_route).await;
            }
            json_reply(json!({}), StatusCode::OK)
        }
        DevicePostOutcome::Missing => missing(),
        DevicePostOutcome::Conflict => error_reply("EXCHANGE_CONFLICT", StatusCode::CONFLICT),
    }
}

pub async fn progress(
    State(state): State<AppState>,
    Path((access_raw, exchange_raw)): Path<(String, String)>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let (Some(access_id), Some(exchange_id)) = (parse_uuid_param(&access_raw), parse_uuid_param(&exchange_raw)) else {
        return missing();
    };
    let Ok(Some(access)) = state.db.device_memory_access(&sess, &access_id).await else {
        return missing();
    };
    if access.client_key.is_empty() || access.device_memory_key.is_empty() {
        return missing();
    }
    let Some(seq) = headers
        .get(SEQUENCE_HEADER)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| parse_seq_header(s, 1))
    else {
        return error_reply("INVALID_SEQUENCE", StatusCode::BAD_REQUEST);
    };
    if !check_binary_headers(&headers) {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    }
    let Ok(packet) = read_body_limited(body, PROGRESS_LIMIT).await else {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    };
    if packet.len() < MIN_ENVELOPE_BYTES || packet.len() > PROGRESS_LIMIT {
        return error_reply("INVALID_ENVELOPE", StatusCode::BAD_REQUEST);
    }
    match state
        .exchanges
        .post_device_progress(&access.lease, &access_id, &exchange_id, seq, packet)
        .await
    {
        ProgressOutcome::Ok(route) => {
            if let Some(reply_route) = route {
                state.wake_bus.publish(reply_route).await;
            }
            json_reply(json!({}), StatusCode::OK)
        }
        ProgressOutcome::Missing => missing(),
        ProgressOutcome::Conflict => error_reply("EXCHANGE_CONFLICT", StatusCode::CONFLICT),
    }
}
