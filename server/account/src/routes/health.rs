use crate::auth::constant_time_str_eq;
use crate::http_util::{error_reply, json_reply};
use crate::state::AppState;
use axum::body::Body;
use axum::extract::State;
use axum::http::header::{AUTHORIZATION, CACHE_CONTROL, CONTENT_TYPE};
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use serde_json::json;

pub async fn healthz() -> Response {
    json_reply(json!({ "status": "ok" }), StatusCode::OK)
}

pub async fn readyz(State(state): State<AppState>) -> Response {
    let db_ok = state.db.ping().await.is_ok();
    let redis_ok = state.wake_bus.ping().await.is_ok();
    if db_ok && redis_ok {
        json_reply(
            json!({ "status": "ready", "db": "ok", "redis": "ok" }),
            StatusCode::OK,
        )
    } else {
        json_reply(
            json!({
                "status": "degraded",
                "db": if db_ok { "ok" } else { "error" },
                "redis": if redis_ok { "ok" } else { "error" },
            }),
            StatusCode::SERVICE_UNAVAILABLE,
        )
    }
}

pub async fn metrics(State(state): State<AppState>, headers: HeaderMap) -> Response {
    if !state.config.metrics_token.is_empty() {
        let provided = headers
            .get(AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .and_then(|v| v.strip_prefix("Bearer "))
            .map(str::trim)
            .unwrap_or("");
        if !constant_time_str_eq(provided, &state.config.metrics_token) {
            return error_reply("UNAUTHORIZED", StatusCode::UNAUTHORIZED);
        }
    }
    let body = state
        .metrics
        .render_prometheus(state.realtime.active_connections());
    Response::builder()
        .status(StatusCode::OK)
        .header(CONTENT_TYPE, "text/plain; version=0.0.4; charset=utf-8")
        .header(CACHE_CONTROL, "no-store")
        .body(Body::from(body))
        .expect("metrics response")
}
