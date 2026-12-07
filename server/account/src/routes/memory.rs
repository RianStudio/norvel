use crate::http_util::{error_reply, json_reply, parse_json_strings};
use crate::routes::{JSON_BODY_LIMIT, check_get, check_post_json, parse_uuid_param, read_body_limited};
use crate::state::AppState;
use crate::store::{MemoryAccessRecord, checked_public_key};
use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use serde_json::{Value, json};

const MEMORY_SCOPES: [&str; 3] = ["memory:read", "memory:write", "memory:delete"];

fn describe_access(access: &MemoryAccessRecord) -> Value {
    let mut obj = json!({
        "id": access.id,
        "device_id": access.device_id,
        "scopes": MEMORY_SCOPES,
    });
    if !access.device_memory_key.is_empty()
        && !access.client_key.is_empty()
        && let Some(map) = obj.as_object_mut()
    {
        map.insert("device_key".to_string(), json!(access.device_memory_key));
        map.insert("client_key".to_string(), json!(access.client_key));
    }
    obj
}

pub async fn open_access(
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
    match state.db.open_memory_access(&sess, &device_id).await {
        Ok(Ok(access)) => json_reply(describe_access(&access), StatusCode::OK),
        Ok(Err("DEVICE_NOT_FOUND")) => error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND),
        Ok(Err(code)) => error_reply(code, StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn verify_access(
    State(state): State<AppState>,
    Path(access_id_raw): Path<String>,
    headers: HeaderMap,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Some(access_id) = parse_uuid_param(&access_id_raw) else {
        return error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND);
    };
    match state.db.device_memory_access(&sess, &access_id).await {
        Ok(Some(access)) => json_reply(describe_access(&access), StatusCode::OK),
        Ok(None) => error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn client_access(
    State(state): State<AppState>,
    Path(access_id_raw): Path<String>,
    headers: HeaderMap,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Some(access_id) = parse_uuid_param(&access_id_raw) else {
        return error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND);
    };
    match state.db.client_memory_access(&sess, &access_id).await {
        Ok(Some(access)) => json_reply(describe_access(&access), StatusCode::OK),
        Ok(None) => error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn foreground_key_get(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    match state.db.current_device(&sess).await {
        Ok(Some(dev)) => json_reply(json!({ "key": dev.memory_key }), StatusCode::OK),
        Ok(None) => error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn foreground_key_post(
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
    let Some(values) = parse_json_strings(&headers, &raw, &["previous", "key"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let prev = &values["previous"];
    let key = &values["key"];
    if checked_public_key(key).is_none() || (!prev.is_empty() && checked_public_key(prev).is_none()) {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    match state.db.rotate_foreground_device_key(&sess, prev, key).await {
        Ok(Ok(())) => json_reply(json!({}), StatusCode::OK),
        Ok(Err(code)) => error_reply(code, StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn retire_client_key(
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
    let Some(values) = parse_json_strings(&headers, &raw, &["key"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if checked_public_key(&values["key"]).is_none() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    if state.db.retire_client_key(&sess, &values["key"]).await.is_err() {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    }
    json_reply(json!({}), StatusCode::OK)
}

pub async fn bind_device_key(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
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
    let Some(values) = parse_json_strings(&headers, &raw, &["key"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if checked_public_key(&values["key"]).is_none() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    match state.db.bind_device_memory_key(&sess, &values["key"]).await {
        Ok(true) => json_reply(json!({ "realtime_inbox": true }), StatusCode::OK),
        Ok(false) => error_reply("DEVICE_SESSION_CONFLICT", StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn bind_client_key(
    State(state): State<AppState>,
    Path(access_id_raw): Path<String>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Some(access_id) = parse_uuid_param(&access_id_raw) else {
        return error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND);
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(values) = parse_json_strings(&headers, &raw, &["key"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if checked_public_key(&values["key"]).is_none() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    match state
        .db
        .bind_client_memory_key(&sess, &access_id, &values["key"])
        .await
    {
        Ok(Ok(access)) => json_reply(describe_access(&access), StatusCode::OK),
        Ok(Err("MEMORY_ACCESS_UNAVAILABLE")) => {
            error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND)
        }
        Ok(Err(code)) => error_reply(code, StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn release_access(
    State(state): State<AppState>,
    Path(access_id_raw): Path<String>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Some(access_id) = parse_uuid_param(&access_id_raw) else {
        return error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND);
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    if parse_json_strings(&headers, &raw, &[]).is_none() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    match state.db.release_memory_access(&sess, &access_id).await {
        Ok(true) => json_reply(json!({}), StatusCode::OK),
        Ok(false) => error_reply("MEMORY_ACCESS_UNAVAILABLE", StatusCode::NOT_FOUND),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}
