use crate::config::ManagedUpstreamModel;
use crate::http_util::error_reply;
use crate::http_util::json_reply;
use crate::routes::{check_get, check_post_json, read_body_limited};
use crate::state::AppState;
use crate::store::QuotaStatus;
use axum::body::Body;
use axum::extract::State;
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use serde_json::{Value, json};

const AI_BODY_LIMIT: usize = 768 * 1024;

fn model_json(m: &ManagedUpstreamModel) -> Value {
    json!({
        "id": m.id,
        "provider": m.provider,
        "model": m.upstream_model,
        "label": m.label,
        "supports_images": m.supports_images,
    })
}

fn quota_json(q: &QuotaStatus) -> Value {
    json!({
        "tier": q.tier,
        "daily_request_limit": q.daily_request_limit,
        "daily_requests_used": q.daily_requests_used,
        "monthly_token_limit": q.monthly_token_limit,
        "monthly_tokens_used": q.monthly_tokens_used,
    })
}

pub async fn list_models(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };

    let Ok(quota) = state
        .db
        .get_quota_status(
            sess.user_id,
            state.config.ai_gateway.free_daily_requests,
            state.config.ai_gateway.free_monthly_tokens,
        )
        .await
    else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };

    let models: Vec<Value> = state.config.ai_gateway.models.iter().map(model_json).collect();
    let default_id = state
        .config
        .ai_gateway
        .resolved_default_model()
        .map(|m| m.id.clone());

    json_reply(
        json!({
            "enabled": state.config.ai_gateway.is_enabled(),
            "default_model": default_id,
            "models": models,
            "quota": quota_json(&quota),
        }),
        StatusCode::OK,
    )
}

pub async fn get_quota(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };

    let Ok(quota) = state
        .db
        .get_quota_status(
            sess.user_id,
            state.config.ai_gateway.free_daily_requests,
            state.config.ai_gateway.free_monthly_tokens,
        )
        .await
    else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };

    json_reply(json!({ "quota": quota_json(&quota) }), StatusCode::OK)
}

pub async fn chat_completions(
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

    if !state.config.ai_gateway.is_enabled() {
        return error_reply("AI_GATEWAY_DISABLED", StatusCode::SERVICE_UNAVAILABLE);
    }

    if state
        .rate_limiter
        .exceeds(&format!("aichat:{}", sess.user_id), 20, 60)
        .await
    {
        state.metrics.inc_ai_rate_limited();
        return error_reply("TRY_LATER", StatusCode::TOO_MANY_REQUESTS);
    }

    let raw = match read_body_limited(body, AI_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Ok(req_json) = serde_json::from_slice::<Value>(&raw) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if !req_json.is_object() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }

    let requested_model = req_json
        .get("model")
        .and_then(|v| v.as_str())
        .map(str::trim)
        .unwrap_or("");
    let model = if requested_model.is_empty() {
        state.config.ai_gateway.resolved_default_model()
    } else {
        state.config.ai_gateway.resolve_model(requested_model)
    };
    let Some(model) = model else {
        return error_reply("INVALID_MODEL", StatusCode::BAD_REQUEST);
    };

    match state
        .db
        .check_quota(
            sess.user_id,
            state.config.ai_gateway.free_daily_requests,
            state.config.ai_gateway.free_monthly_tokens,
        )
        .await
    {
        Ok(Ok(_)) => {}
        Ok(Err(q)) => {
            state.metrics.inc_ai_quota_exceeded();
            return json_reply(
                json!({ "error": "QUOTA_EXCEEDED", "quota": quota_json(&q) }),
                StatusCode::PAYMENT_REQUIRED,
            );
        }
        Err(_) => return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }

    state
        .ai_gateway
        .stream_chat_completion(
            &state.config.ai_gateway,
            state.db.clone(),
            state.metrics.clone(),
            sess.user_id,
            model,
            &req_json,
        )
        .await
}
