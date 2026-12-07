use crate::http_util::{error_reply, json_reply};
use crate::routes::{JSON_BODY_LIMIT, check_get, check_post_json, read_body_limited};
use crate::state::AppState;
use crate::store::{InitSyncVaultError, SyncPushItem, SyncRecord, SyncVaultMeta};
use axum::body::Body;
use axum::extract::{Query, State};
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use serde::Deserialize;
use serde_json::{Value, json};
use std::collections::HashMap;

const SYNC_PUSH_BODY_LIMIT: usize = 2 * 1024 * 1024;
const MAX_PUSH_ITEMS: usize = 100;
const MAX_CIPHERTEXT_BYTES: usize = 65_536;
const MIN_CIPHERTEXT_BYTES: usize = 16;
const NONCE_BYTES: usize = 12;
const MAX_PULL_LIMIT: i64 = 200;
const DEFAULT_PULL_LIMIT: i64 = 100;

#[derive(Deserialize)]
struct InitVaultPayload {
    kdf_alg: String,
    kdf_salt_b64: String,
    kdf_params_json: String,
    key_check_b64: String,
    key_check_nonce_b64: String,
}

#[derive(Deserialize)]
struct PushPayload {
    #[serde(default)]
    source_device_id: String,
    items: Vec<PushItemPayload>,
}

#[derive(Deserialize)]
struct PushItemPayload {
    entity_type: String,
    entity_id: String,
    base_version: i64,
    deleted: bool,
    ciphertext_b64: String,
    nonce_b64: String,
}

fn valid_entity_type(value: &str) -> bool {
    matches!(
        value,
        "persona_profile" | "companion_memory" | "episode" | "memory"
    )
}

fn valid_entity_id(value: &str) -> bool {
    !value.is_empty()
        && value.len() <= 128
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.' | b':'))
}

fn valid_source_device_id(value: &str) -> bool {
    value.len() <= 64
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.' | b':'))
}

fn vault_json(meta: &SyncVaultMeta) -> Value {
    json!({
        "initialized": true,
        "kdf_alg": meta.kdf_alg,
        "kdf_salt_b64": STANDARD.encode(&meta.kdf_salt),
        "kdf_params_json": meta.kdf_params_json,
        "key_check_b64": STANDARD.encode(&meta.key_check),
        "key_check_nonce_b64": STANDARD.encode(&meta.key_check_nonce),
        "latest_version": meta.vault_version,
        "updated_at_ms": meta.updated_at_ms,
    })
}

fn record_json(rec: &SyncRecord) -> Value {
    json!({
        "entity_type": rec.entity_type,
        "entity_id": rec.entity_id,
        "version": rec.version,
        "deleted": rec.deleted,
        "ciphertext_b64": STANDARD.encode(&rec.ciphertext),
        "nonce_b64": STANDARD.encode(&rec.nonce),
        "source_device_id": rec.source_device_id,
        "updated_at_ms": rec.updated_at_ms,
    })
}

pub async fn get_vault(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };

    match state.db.get_sync_vault(sess.user_id).await {
        Ok(Some(meta)) => json_reply(vault_json(&meta), StatusCode::OK),
        Ok(None) => json_reply(json!({ "initialized": false }), StatusCode::OK),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn init_vault(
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
    let Ok(payload) = serde_json::from_slice::<InitVaultPayload>(&raw) else {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    };

    if payload.kdf_alg != "argon2id-v1"
        || payload.kdf_params_json.is_empty()
        || payload.kdf_params_json.len() > 512
        || serde_json::from_str::<Value>(&payload.kdf_params_json).is_err()
    {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    }

    let Ok(kdf_salt) = STANDARD.decode(payload.kdf_salt_b64.trim()) else {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    };
    if !(16..=32).contains(&kdf_salt.len()) {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    }

    let Ok(key_check) = STANDARD.decode(payload.key_check_b64.trim()) else {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    };
    if !(MIN_CIPHERTEXT_BYTES..=256).contains(&key_check.len()) {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    }

    let Ok(key_check_nonce) = STANDARD.decode(payload.key_check_nonce_b64.trim()) else {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    };
    if key_check_nonce.len() != NONCE_BYTES {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    }

    match state
        .db
        .init_sync_vault(
            sess.user_id,
            &payload.kdf_alg,
            &kdf_salt,
            &payload.kdf_params_json,
            &key_check,
            &key_check_nonce,
        )
        .await
    {
        Ok(meta) => json_reply(vault_json(&meta), StatusCode::CREATED),
        Err(InitSyncVaultError::AlreadyInitialized) => {
            error_reply("VAULT_ALREADY_INITIALIZED", StatusCode::CONFLICT)
        }
        Err(InitSyncVaultError::Other(_)) => {
            error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR)
        }
    }
}

pub async fn pull(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(params): Query<HashMap<String, String>>,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };

    let since_version = match params.get("since_version") {
        Some(raw) => match raw.parse::<i64>() {
            Ok(v) if v >= 0 => v,
            _ => return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST),
        },
        None => 0,
    };
    let limit = match params.get("limit") {
        Some(raw) => match raw.parse::<i64>() {
            Ok(v) if v >= 1 => v.min(MAX_PULL_LIMIT),
            _ => return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST),
        },
        None => DEFAULT_PULL_LIMIT,
    };

    match state
        .db
        .pull_sync_records(sess.user_id, since_version, limit)
        .await
    {
        Ok(Some(outcome)) => {
            let records: Vec<Value> = outcome.records.iter().map(record_json).collect();
            json_reply(
                json!({
                    "latest_version": outcome.latest_version,
                    "has_more": outcome.has_more,
                    "records": records,
                }),
                StatusCode::OK,
            )
        }
        Ok(None) => error_reply("VAULT_NOT_INITIALIZED", StatusCode::NOT_FOUND),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn push(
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

    if state
        .rate_limiter
        .exceeds(&format!("syncpush:{}", sess.user_id), 60, 60)
        .await
    {
        return error_reply("TRY_LATER", StatusCode::TOO_MANY_REQUESTS);
    }

    let raw = match read_body_limited(body, SYNC_PUSH_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Ok(payload) = serde_json::from_slice::<PushPayload>(&raw) else {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    };

    if !valid_source_device_id(&payload.source_device_id) || payload.items.len() > MAX_PUSH_ITEMS {
        return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
    }

    let mut validated = Vec::with_capacity(payload.items.len());
    for item in payload.items {
        if !valid_entity_type(&item.entity_type)
            || !valid_entity_id(&item.entity_id)
            || item.base_version < 0
        {
            return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
        }
        let Ok(nonce) = STANDARD.decode(item.nonce_b64.trim()) else {
            return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
        };
        if nonce.len() != NONCE_BYTES {
            return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
        }
        let Ok(ciphertext) = STANDARD.decode(item.ciphertext_b64.trim()) else {
            return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
        };
        if !(MIN_CIPHERTEXT_BYTES..=MAX_CIPHERTEXT_BYTES).contains(&ciphertext.len()) {
            return error_reply("INVALID_REQUEST", StatusCode::BAD_REQUEST);
        }
        validated.push(SyncPushItem {
            entity_type: item.entity_type,
            entity_id: item.entity_id,
            base_version: item.base_version,
            deleted: item.deleted,
            ciphertext,
            nonce,
        });
    }

    match state
        .db
        .push_sync_records(sess.user_id, &payload.source_device_id, validated)
        .await
    {
        Ok(Ok(outcome)) => {
            let applied: Vec<Value> = outcome
                .applied
                .into_iter()
                .map(|a| {
                    json!({
                        "entity_type": a.entity_type,
                        "entity_id": a.entity_id,
                        "version": a.version,
                    })
                })
                .collect();
            let conflicts: Vec<Value> = outcome
                .conflicts
                .into_iter()
                .map(|c| {
                    json!({
                        "entity_type": c.entity_type,
                        "entity_id": c.entity_id,
                        "server_version": c.server_version,
                        "server_record": record_json(&c.server_record),
                    })
                })
                .collect();
            json_reply(
                json!({
                    "latest_version": outcome.latest_version,
                    "applied": applied,
                    "conflicts": conflicts,
                }),
                StatusCode::OK,
            )
        }
        Ok(Err("VAULT_NOT_INITIALIZED")) => {
            error_reply("VAULT_NOT_INITIALIZED", StatusCode::NOT_FOUND)
        }
        Ok(Err("INVALID_BASE_VERSION")) => {
            error_reply("INVALID_BASE_VERSION", StatusCode::CONFLICT)
        }
        Ok(Err(_)) | Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}
