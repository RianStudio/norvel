use crate::config::{AiGatewayConfig, ManagedUpstreamModel, UpstreamProtocol};
use crate::http_util::error_reply;
use crate::metrics::Metrics;
use crate::store::AccountStore;
use axum::body::{Body, Bytes};
use axum::http::header::{CACHE_CONTROL, CONTENT_TYPE, RETRY_AFTER};
use axum::http::{HeaderValue, StatusCode};
use axum::response::Response;
use futures_util::Stream;
use serde_json::{Value, json};
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};
use std::time::Duration;
use tokio::sync::mpsc;

const MAX_SSE_LINE_BYTES: usize = 256 * 1024;
const MAX_COMPLETION_TOKENS: u64 = 4096;

#[derive(Clone)]
pub struct AiGateway {
    http: reqwest::Client,
}

impl Default for AiGateway {
    fn default() -> Self {
        Self::new()
    }
}

impl AiGateway {
    pub fn new() -> Self {
        let http = reqwest::Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .connect_timeout(Duration::from_secs(15))
            .timeout(Duration::from_secs(90))
            .build()
            .expect("ai gateway reqwest client");
        Self { http }
    }

    pub async fn stream_chat_completion(
        &self,
        config: &AiGatewayConfig,
        db: Arc<dyn AccountStore>,
        metrics: Arc<Metrics>,
        user_id: i64,
        model: &ManagedUpstreamModel,
        req_json: &Value,
    ) -> Response {
        let max_tokens = req_json
            .get("max_tokens")
            .or_else(|| req_json.get("max_completion_tokens"))
            .and_then(|v| v.as_u64())
            .map(|v| v.clamp(1, MAX_COMPLETION_TOKENS))
            .unwrap_or(MAX_COMPLETION_TOKENS);

        let Some(messages) = req_json.get("messages").and_then(|v| v.as_array()) else {
            return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
        };
        if messages.is_empty() {
            return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
        }

        let upstream_req = match model.protocol {
            UpstreamProtocol::OpenAiCompatible => {
                let mut payload = json!({
                    "model": model.upstream_model,
                    "messages": messages,
                    "stream": true,
                    "max_tokens": max_tokens,
                });
                // OpenAI / DeepSeek / Gemini OpenAI-compat support stream_options.include_usage
                if let Some(obj) = payload.as_object_mut() {
                    obj.insert("stream_options".to_string(), json!({ "include_usage": true }));
                }
                self.http
                    .post(&model.endpoint)
                    .bearer_auth(&model.api_key)
                    .header("Accept", "text/event-stream")
                    .json(&payload)
            }
            UpstreamProtocol::Anthropic => {
                let Some(payload) = build_anthropic_payload(&model.upstream_model, max_tokens, messages) else {
                    return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
                };
                self.http
                    .post(&model.endpoint)
                    .header("x-api-key", &model.api_key)
                    .header("anthropic-version", "2023-06-01")
                    .header("Accept", "text/event-stream")
                    .json(&payload)
            }
        };

        let upstream_resp = match upstream_req.send().await {
            Ok(r) => r,
            Err(_) => {
                metrics.inc_ai_upstream_error();
                return error_reply("UPSTREAM_ERROR", StatusCode::BAD_GATEWAY);
            }
        };

        let status = upstream_resp.status();
        if !status.is_success() {
            if status == StatusCode::TOO_MANY_REQUESTS {
                metrics.inc_ai_rate_limited();
                let retry_after = upstream_resp
                    .headers()
                    .get("retry-after")
                    .and_then(|v| v.to_str().ok())
                    .map(str::to_string);
                let mut resp = error_reply("RATE_LIMITED", StatusCode::TOO_MANY_REQUESTS);
                if let Some(val) = retry_after
                    && let Ok(hv) = HeaderValue::from_str(&val)
                {
                    resp.headers_mut().insert(RETRY_AFTER, hv);
                }
                return resp;
            }
            if status == StatusCode::REQUEST_TIMEOUT || status == StatusCode::GATEWAY_TIMEOUT {
                metrics.inc_ai_upstream_error();
                return error_reply("UPSTREAM_TIMEOUT", StatusCode::GATEWAY_TIMEOUT);
            }
            metrics.inc_ai_upstream_error();
            return error_reply("UPSTREAM_ERROR", StatusCode::BAD_GATEWAY);
        }

        let _ = config;
        let (tx, rx) = mpsc::channel::<Result<Bytes, std::io::Error>>(32);
        let provider = model.provider.clone();
        let model_id = model.id.clone();
        let protocol = model.protocol;

        tokio::spawn(async move {
            let mut usage = UsageTotals::default();
            let completed = match protocol {
                UpstreamProtocol::OpenAiCompatible => {
                    pump_openai_sse(upstream_resp, &tx, &mut usage).await
                }
                UpstreamProtocol::Anthropic => {
                    pump_anthropic_sse(upstream_resp, &tx, &mut usage).await
                }
            };
            if completed {
                metrics.inc_ai_ok();
                metrics.record_ai_tokens(
                    u64::try_from(usage.input_tokens.max(0)).unwrap_or(0),
                    u64::try_from(usage.output_tokens.max(0)).unwrap_or(0),
                    u64::try_from(usage.cached_input_tokens.max(0)).unwrap_or(0),
                );
                let _ = db
                    .record_ai_usage(
                        user_id,
                        &provider,
                        &model_id,
                        usage.input_tokens,
                        usage.output_tokens,
                        usage.cached_input_tokens,
                    )
                    .await;
            } else {
                metrics.inc_ai_upstream_error();
            }
        });

        Response::builder()
            .status(StatusCode::OK)
            .header(CONTENT_TYPE, "text/event-stream; charset=utf-8")
            .header(CACHE_CONTROL, "no-store")
            .header("X-Accel-Buffering", "no")
            .body(Body::from_stream(ChannelStream { rx }))
            .expect("sse response")
    }
}

struct ChannelStream {
    rx: mpsc::Receiver<Result<Bytes, std::io::Error>>,
}

impl Stream for ChannelStream {
    type Item = Result<Bytes, std::io::Error>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        self.rx.poll_recv(cx)
    }
}

#[derive(Default)]
struct UsageTotals {
    input_tokens: i32,
    output_tokens: i32,
    cached_input_tokens: i32,
}

async fn pump_openai_sse(
    mut resp: reqwest::Response,
    tx: &mpsc::Sender<Result<Bytes, std::io::Error>>,
    usage: &mut UsageTotals,
) -> bool {
    let mut line_buf: Vec<u8> = Vec::with_capacity(1024);
    let mut saw_done = false;

    while let Ok(Some(chunk)) = resp.chunk().await {
        for &b in &chunk {
            line_buf.push(b);
            if line_buf.len() > MAX_SSE_LINE_BYTES {
                return false;
            }
            if b == b'\n' {
                let line = String::from_utf8_lossy(&line_buf);
                let trimmed = line.trim_end_matches(['\r', '\n']);
                if let Some(payload) = trimmed.strip_prefix("data:").map(str::trim_start) {
                    if payload == "[DONE]" {
                        saw_done = true;
                    } else if let Ok(val) = serde_json::from_str::<Value>(payload) {
                        extract_openai_usage(&val, usage);
                    }
                }
                if tx.send(Ok(Bytes::copy_from_slice(&line_buf))).await.is_err() {
                    return false;
                }
                line_buf.clear();
            }
        }
    }
    if !line_buf.is_empty() {
        let line = String::from_utf8_lossy(&line_buf);
        let trimmed = line.trim_end_matches(['\r', '\n']);
        if let Some(payload) = trimmed.strip_prefix("data:").map(str::trim_start) {
            if payload == "[DONE]" {
                saw_done = true;
            } else if let Ok(val) = serde_json::from_str::<Value>(payload) {
                extract_openai_usage(&val, usage);
            }
        }
        if tx.send(Ok(Bytes::from(line_buf))).await.is_err() {
            return false;
        }
        let _ = tx.send(Ok(Bytes::from_static(b"\n\n"))).await;
    }
    saw_done || usage.output_tokens > 0 || usage.input_tokens > 0
}

fn extract_openai_usage(chunk: &Value, usage: &mut UsageTotals) {
    let Some(u) = chunk.get("usage").and_then(|v| v.as_object()) else {
        return;
    };
    if let Some(i) = u
        .get("prompt_tokens")
        .or_else(|| u.get("input_tokens"))
        .and_then(|v| v.as_i64())
    {
        usage.input_tokens = i.clamp(0, i64::from(i32::MAX)) as i32;
    }
    if let Some(o) = u
        .get("completion_tokens")
        .or_else(|| u.get("output_tokens"))
        .and_then(|v| v.as_i64())
    {
        usage.output_tokens = o.clamp(0, i64::from(i32::MAX)) as i32;
    }
    if let Some(c) = u
        .get("prompt_tokens_details")
        .and_then(|d| d.get("cached_tokens"))
        .or_else(|| u.get("prompt_cache_hit_tokens"))
        .and_then(|v| v.as_i64())
    {
        usage.cached_input_tokens = c.clamp(0, i64::from(i32::MAX)) as i32;
    }
}

async fn pump_anthropic_sse(
    mut resp: reqwest::Response,
    tx: &mpsc::Sender<Result<Bytes, std::io::Error>>,
    usage: &mut UsageTotals,
) -> bool {
    let mut line_buf: Vec<u8> = Vec::with_capacity(1024);
    let mut current_event = String::new();
    let mut finish_reason: Option<String> = None;
    let mut sent_done = false;

    while let Ok(Some(chunk)) = resp.chunk().await {
        for &b in &chunk {
            line_buf.push(b);
            if line_buf.len() > MAX_SSE_LINE_BYTES {
                return false;
            }
            if b == b'\n' {
                let raw = String::from_utf8_lossy(&line_buf);
                let line = raw.trim_end_matches(['\r', '\n']);
                if let Some(ev) = line.strip_prefix("event:").map(str::trim) {
                    current_event = ev.to_string();
                } else if let Some(payload) = line.strip_prefix("data:").map(str::trim_start)
                    && let Ok(val) = serde_json::from_str::<Value>(payload)
                {
                    let kind = val
                        .get("type")
                        .and_then(|v| v.as_str())
                        .unwrap_or(current_event.as_str());
                    match kind {
                        "message_start" => {
                            if let Some(u) = val.get("message").and_then(|m| m.get("usage")) {
                                if let Some(i) = u.get("input_tokens").and_then(|v| v.as_i64()) {
                                    usage.input_tokens = i.clamp(0, i64::from(i32::MAX)) as i32;
                                }
                                if let Some(c) = u.get("cache_read_input_tokens").and_then(|v| v.as_i64()) {
                                    usage.cached_input_tokens = c.clamp(0, i64::from(i32::MAX)) as i32;
                                }
                            }
                        }
                        "content_block_delta" => {
                            if let Some(delta) = val.get("delta")
                                && delta.get("type").and_then(|v| v.as_str()) == Some("text_delta")
                                && let Some(text) = delta.get("text").and_then(|v| v.as_str())
                                && !text.is_empty()
                            {
                                let out = json!({
                                    "choices": [{ "delta": { "content": text } }]
                                });
                                let frame = format!("data: {}\n\n", out);
                                if tx.send(Ok(Bytes::from(frame))).await.is_err() {
                                    return false;
                                }
                            }
                        }
                        "message_delta" => {
                            if let Some(o) = val
                                .get("usage")
                                .and_then(|u| u.get("output_tokens"))
                                .and_then(|v| v.as_i64())
                            {
                                usage.output_tokens = o.clamp(0, i64::from(i32::MAX)) as i32;
                            }
                            if let Some(sr) = val
                                .get("delta")
                                .and_then(|d| d.get("stop_reason"))
                                .and_then(|v| v.as_str())
                            {
                                finish_reason = Some(match sr {
                                    "max_tokens" => "length".to_string(),
                                    "refusal" => "content_filter".to_string(),
                                    _ => "stop".to_string(),
                                });
                            }
                        }
                        "message_stop" => {
                            let fr = finish_reason.take().unwrap_or_else(|| "stop".to_string());
                            let final_chunk = json!({
                                "choices": [{ "delta": {}, "finish_reason": fr }],
                                "usage": {
                                    "prompt_tokens": usage.input_tokens,
                                    "completion_tokens": usage.output_tokens,
                                    "total_tokens": usage.input_tokens.saturating_add(usage.output_tokens),
                                    "prompt_tokens_details": { "cached_tokens": usage.cached_input_tokens },
                                }
                            });
                            let frame = format!("data: {}\n\ndata: [DONE]\n\n", final_chunk);
                            if tx.send(Ok(Bytes::from(frame))).await.is_err() {
                                return false;
                            }
                            sent_done = true;
                        }
                        _ => {}
                    }
                }
                line_buf.clear();
            }
        }
    }
    sent_done
}

fn build_anthropic_payload(model: &str, max_tokens: u64, messages: &[Value]) -> Option<Value> {
    let mut system_parts: Vec<String> = Vec::new();
    let mut converted: Vec<Value> = Vec::new();

    for msg in messages {
        let role = msg.get("role")?.as_str()?;
        let content = msg.get("content")?;
        if role == "system" {
            if let Some(s) = content.as_str() {
                if !s.is_empty() {
                    system_parts.push(s.to_string());
                }
            } else if let Some(arr) = content.as_array() {
                for item in arr {
                    if item.get("type").and_then(|v| v.as_str()) == Some("text")
                        && let Some(t) = item.get("text").and_then(|v| v.as_str())
                    {
                        system_parts.push(t.to_string());
                    }
                }
            }
            continue;
        }
        if role != "user" && role != "assistant" {
            return None;
        }
        if let Some(s) = content.as_str() {
            converted.push(json!({ "role": role, "content": s }));
        } else {
            let arr = content.as_array()?;
            let mut blocks = Vec::new();
            for item in arr {
                let kind = item.get("type").and_then(|v| v.as_str()).unwrap_or("");
                match kind {
                    "text" => {
                        let t = item.get("text")?.as_str()?;
                        blocks.push(json!({ "type": "text", "text": t }));
                    }
                    "image_url" => {
                        let url = item
                            .get("image_url")
                            .and_then(|u| u.get("url"))
                            .and_then(|v| v.as_str())?;
                        let rest = url.strip_prefix("data:")?;
                        let (mime, b64) = rest.split_once(";base64,")?;
                        blocks.push(json!({
                            "type": "image",
                            "source": {
                                "type": "base64",
                                "media_type": mime,
                                "data": b64,
                            }
                        }));
                    }
                    _ => return None,
                }
            }
            converted.push(json!({ "role": role, "content": blocks }));
        }
    }

    if converted.is_empty() {
        return None;
    }

    let mut out = json!({
        "model": model,
        "max_tokens": max_tokens,
        "stream": true,
        "messages": converted,
    });
    if !system_parts.is_empty()
        && let Some(obj) = out.as_object_mut()
    {
        obj.insert("system".to_string(), Value::String(system_parts.join("\n\n")));
    }
    Some(out)
}
