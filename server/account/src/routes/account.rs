use crate::auth::{
    PasswordCheck, constant_time_str_eq, hash_password, is_valid_username, random_token,
    validate_password, verify_password,
};
use crate::http_util::{
    clear_csrf_cookie_header, clear_session_cookie_header, csrf_cookie_header, error_reply,
    format_iso_utc, is_valid_device_name, json_reply, parse_json_strings, session_cookie_header,
};
use crate::routes::{
    JSON_BODY_LIMIT, PeerAddr, check_get, check_post_json, csrf_for_response, parse_uuid_param,
    read_body_limited, source_addr_hash,
};
use crate::state::AppState;
use crate::store::{
    CONFIRMATION_TTL_MS, CreateUserError, DeviceRecord, PRESENCE_TTL_MS, UserRecord, now_ms,
};
use axum::Extension;
use axum::body::Body;
use axum::extract::{Path, State};
use axum::http::header::SET_COOKIE;
use axum::http::{HeaderMap, StatusCode};
use axum::response::Response;
use serde_json::{Value, json};
use uuid::Uuid;

pub fn device_summary_json(dev: &DeviceRecord, cutoff_ms: i64) -> Value {
    let online = dev.presence.is_some() && dev.last_seen_ms.is_some_and(|seen| seen > cutoff_ms);
    json!({
        "id": dev.id,
        "name": dev.name,
        "online": online,
    })
}

pub fn selected_device_json(state: &AppState, dev: &DeviceRecord, now: i64) -> Value {
    let cutoff = now - PRESENCE_TTL_MS;
    let online = dev.presence.is_some() && dev.last_seen_ms.is_some_and(|seen| seen > cutoff);
    let can_wake =
        !online && dev.push_provider == "fcm" && !dev.push_token.is_empty() && state.fcm_configured();
    let last_seen = dev.last_seen_ms.map(format_iso_utc);

    let mut obj = json!({
        "id": dev.id,
        "name": dev.name,
        "online": online,
        "last_seen": last_seen,
        "can_request_confirmation": online,
        "can_wake": can_wake,
    });

    if let Some(req_ms) = dev.requested_at_ms
        && let Some(map) = obj.as_object_mut()
    {
        let expired = req_ms <= now - CONFIRMATION_TTL_MS;
        let conf_state = if dev.confirmed_at_ms.is_some() {
            "confirmed"
        } else if expired {
            "expired"
        } else {
            "pending"
        };
        map.insert("can_request_confirmation".to_string(), json!(online && expired));
        map.insert(
            "confirmation".to_string(),
            json!({
                "state": conf_state,
                "requested_at": format_iso_utc(req_ms),
                "confirmed_at": dev.confirmed_at_ms.map(format_iso_utc),
            }),
        );
    }
    obj
}

pub enum StartSessionOutcome {
    Ok { session_key: String, csrf: String },
    BadInput,
    InvalidCredentials,
    RateLimited,
}

pub async fn perform_start_session(
    state: &AppState,
    existing_session_key: Option<&str>,
    source_hash: &str,
    username: &str,
    password: &str,
) -> Result<StartSessionOutcome, String> {
    if !(1..=150).contains(&username.chars().count()) || !(1..=1024).contains(&password.chars().count()) {
        return Ok(StartSessionOutcome::BadInput);
    }
    if state
        .rate_limiter
        .exceeds(&format!("login:{source_hash}"), 20, 60)
        .await
    {
        return Ok(StartSessionOutcome::RateLimited);
    }
    let Some(user) = state.db.authenticate_user(username, password).await? else {
        return Ok(StartSessionOutcome::InvalidCredentials);
    };
    state.db.end_session(existing_session_key).await?;
    let sess = state
        .db
        .create_session(&user, state.config.session_cookie_age_secs)
        .await?;
    Ok(StartSessionOutcome::Ok {
        session_key: sess.session_key,
        csrf: random_token(),
    })
}

pub fn attach_auth_cookies(
    mut resp: Response,
    session_key: &str,
    csrf: &str,
    max_age_secs: i64,
    secure: bool,
) -> Response {
    let hdrs = resp.headers_mut();
    hdrs.append(SET_COOKIE, session_cookie_header(session_key, max_age_secs, secure));
    hdrs.append(SET_COOKIE, csrf_cookie_header(csrf, secure));
    resp
}

pub async fn session(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, cookies, sess) = match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let (csrf, should_set) = csrf_for_response(&cookies);
    let mut resp = json_reply(
        json!({
            "username": sess.map(|s| s.username),
            "csrf": csrf,
            "signup_enabled": state.config.allow_signup,
            "invite_required": !state.config.invite_code.is_empty(),
            "ai_gateway_enabled": state.config.ai_gateway.is_enabled(),
        }),
        StatusCode::OK,
    );
    if should_set {
        resp.headers_mut()
            .append(SET_COOKIE, csrf_cookie_header(&csrf, state.config.secure_cookies));
    }
    resp
}

pub async fn sign_in(
    State(state): State<AppState>,
    peer: Option<Extension<PeerAddr>>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, existing) = match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(values) = parse_json_strings(&headers, &raw, &["username", "password"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let username = values["username"].clone();
    let password = &values["password"];
    let src = source_addr_hash(
        &headers,
        peer.as_ref().map(|Extension(p)| p),
        state.config.trust_proxy,
    );
    match perform_start_session(
        &state,
        existing.as_ref().map(|s| s.session_key.as_str()),
        &src,
        &username,
        password,
    )
    .await
    {
        Ok(StartSessionOutcome::Ok { session_key, csrf }) => {
            let resp = json_reply(json!({ "username": username, "csrf": csrf }), StatusCode::OK);
            attach_auth_cookies(
                resp,
                &session_key,
                &csrf,
                state.config.session_cookie_age_secs,
                state.config.secure_cookies,
            )
        }
        Ok(StartSessionOutcome::BadInput) => error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST),
        Ok(StartSessionOutcome::InvalidCredentials) => {
            error_reply("INVALID_CREDENTIALS", StatusCode::UNAUTHORIZED)
        }
        Ok(StartSessionOutcome::RateLimited) => error_reply("TRY_LATER", StatusCode::TOO_MANY_REQUESTS),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn register(
    State(state): State<AppState>,
    peer: Option<Extension<PeerAddr>>,
    headers: HeaderMap,
    body: Body,
) -> Response {
    let (_host, _cookies, existing) = match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    if !state.config.allow_signup {
        return error_reply("SIGNUP_DISABLED", StatusCode::FORBIDDEN);
    }
    let src = source_addr_hash(
        &headers,
        peer.as_ref().map(|Extension(p)| p),
        state.config.trust_proxy,
    );
    if state
        .rate_limiter
        .exceeds(&format!("signup:{src}"), 10, 300)
        .await
    {
        return error_reply("TRY_LATER", StatusCode::TOO_MANY_REQUESTS);
    }
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let values = parse_json_strings(&headers, &raw, &["username", "password", "invite_code"])
        .or_else(|| parse_json_strings(&headers, &raw, &["username", "password"]));
    let Some(values) = values else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if !state.config.invite_code.is_empty() {
        let provided = values.get("invite_code").map(|s| s.trim()).unwrap_or("");
        if !constant_time_str_eq(provided, &state.config.invite_code) {
            return error_reply("INVALID_INVITE_CODE", StatusCode::FORBIDDEN);
        }
    }
    let username = values["username"].trim().to_string();
    if !is_valid_username(&username) {
        return error_reply("INVALID_USERNAME", StatusCode::BAD_REQUEST);
    }
    let password = values["password"].clone();
    if validate_password(&password, &username).is_err() {
        return error_reply("WEAK_PASSWORD", StatusCode::BAD_REQUEST);
    }
    if matches!(state.db.user_exists_ci(&username).await, Ok(true)) {
        return error_reply("USERNAME_TAKEN", StatusCode::CONFLICT);
    }
    let Ok(Ok(pw_hash)) = tokio::task::spawn_blocking(move || hash_password(&password)).await else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };
    let user: UserRecord = match state.db.create_user(&username, &pw_hash).await {
        Ok(u) => u,
        Err(CreateUserError::UsernameTaken) => {
            return error_reply("USERNAME_TAKEN", StatusCode::CONFLICT);
        }
        Err(_) => return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    };
    let _ = state
        .db
        .end_session(existing.as_ref().map(|s| s.session_key.as_str()))
        .await;
    let Ok(sess) = state
        .db
        .create_session(&user, state.config.session_cookie_age_secs)
        .await
    else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };
    let csrf = random_token();
    let resp = json_reply(json!({ "username": user.username, "csrf": csrf }), StatusCode::CREATED);
    attach_auth_cookies(
        resp,
        &sess.session_key,
        &csrf,
        state.config.session_cookie_age_secs,
        state.config.secure_cookies,
    )
}

pub async fn change_password(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
    let (_host, cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    if state
        .rate_limiter
        .exceeds(&format!("pwchange:{}", sess.user_id), 10, 300)
        .await
    {
        return error_reply("TRY_LATER", StatusCode::TOO_MANY_REQUESTS);
    }
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(values) = parse_json_strings(&headers, &raw, &["current_password", "new_password"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let current_pw = values["current_password"].clone();
    let new_pw = values["new_password"].clone();
    if current_pw.is_empty() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    let Ok(Some(stored_hash)) = state.db.get_user_password_hash(sess.user_id).await else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let cur_check = current_pw.clone();
    let pw_ok = tokio::task::spawn_blocking(move || verify_password(&cur_check, &stored_hash))
        .await
        .ok()
        .is_some_and(|r| !matches!(r, PasswordCheck::Invalid));
    if !pw_ok {
        return error_reply("INVALID_CREDENTIALS", StatusCode::UNAUTHORIZED);
    }
    if new_pw == current_pw {
        return error_reply("PASSWORD_UNCHANGED", StatusCode::BAD_REQUEST);
    }
    if validate_password(&new_pw, &sess.username).is_err() {
        return error_reply("WEAK_PASSWORD", StatusCode::BAD_REQUEST);
    }
    let Ok(Ok(new_hash)) = tokio::task::spawn_blocking(move || hash_password(&new_pw)).await else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };
    if state
        .db
        .update_password(sess.user_id, &sess.session_key, &new_hash)
        .await
        .is_err()
    {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    }
    let (csrf, should_set) = csrf_for_response(&cookies);
    let mut resp = json_reply(
        json!({ "username": sess.username, "csrf": csrf }),
        StatusCode::OK,
    );
    if should_set {
        resp.headers_mut()
            .append(SET_COOKIE, csrf_cookie_header(&csrf, state.config.secure_cookies));
    }
    resp
}

pub async fn sign_out(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, sess) = match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let _ = state
        .db
        .end_session(sess.as_ref().map(|s| s.session_key.as_str()))
        .await;
    let mut resp = json_reply(json!({}), StatusCode::OK);
    resp.headers_mut()
        .append(SET_COOKIE, clear_session_cookie_header(state.config.secure_cookies));
    resp.headers_mut()
        .append(SET_COOKIE, clear_csrf_cookie_header(state.config.secure_cookies));
    resp
}

pub async fn active_registration(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Ok(Some(dev)) = state.db.current_device(&sess).await else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT);
    };
    json_reply(
        json!({
            "id": dev.id,
            "installation": dev.installation,
            "username": sess.username,
        }),
        StatusCode::OK,
    )
}

pub async fn presence(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Ok(Some((dev, challenge))) = state.db.heartbeat_presence(&sess).await else {
        return error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT);
    };
    let mut obj = serde_json::Map::new();
    if let Some(cid) = challenge {
        obj.insert("confirmation_id".to_string(), json!(cid));
    }
    if let Some(review) = state
        .review_signals
        .pending_for_device(&dev.id, dev.presence.as_deref())
        .await
    {
        obj.insert("review_challenge".to_string(), json!(review));
    }
    json_reply(Value::Object(obj), StatusCode::OK)
}

pub async fn confirm_presence(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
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
    let Some(values) = parse_json_strings(&headers, &raw, &["confirmation_id"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let Some(challenge) = parse_uuid_param(&values["confirmation_id"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    match state.db.confirm_presence(&sess, &challenge).await {
        Ok(true) => json_reply(json!({}), StatusCode::OK),
        Ok(false) => error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn rename_device(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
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
    let Some(values) = parse_json_strings(&headers, &raw, &["name"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if !is_valid_device_name(&values["name"]) {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    let trimmed = values["name"].trim().to_string();
    match state.db.rename_device(&sess, &trimmed).await {
        Ok(true) => json_reply(json!({ "name": trimmed }), StatusCode::OK),
        Ok(false) => error_reply("DEVICE_SESSION_REQUIRED", StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn devices_get(State(state): State<AppState>, headers: HeaderMap) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let Ok(list) = state.db.list_user_devices(sess.user_id).await else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };
    let cutoff = now_ms() - PRESENCE_TTL_MS;
    let items: Vec<Value> = list.iter().map(|d| device_summary_json(d, cutoff)).collect();
    json_reply(json!({ "devices": items }), StatusCode::OK)
}

pub async fn devices_post(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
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
    let Some(values) = parse_json_strings(&headers, &raw, &["installation", "name"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    if !is_valid_device_name(&values["name"]) {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    let Ok(installation) = Uuid::parse_str(values["installation"].trim()) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let name = values["name"].trim();
    match state.db.register_device(&sess, installation, name).await {
        Ok(Ok((dev, _))) => json_reply(json!({ "id": dev.id, "name": dev.name }), StatusCode::OK),
        Ok(Err(code)) => error_reply(code, StatusCode::CONFLICT),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn device_detail(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_get(&state, &headers).await {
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
    json_reply(selected_device_json(&state, &dev, now_ms()), StatusCode::OK)
}

pub async fn check_device(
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
    let Ok(opt) = state
        .db
        .request_device_confirmation(sess.user_id, &device_id)
        .await
    else {
        return error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR);
    };
    let Some(dev) = opt else {
        return error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND);
    };
    let now = now_ms();
    let detail = selected_device_json(&state, &dev, now);
    let online = detail.get("online").and_then(|v| v.as_bool()).unwrap_or(false);
    if !online || detail.get("confirmation").is_none() {
        return error_reply("DEVICE_UNAVAILABLE", StatusCode::CONFLICT);
    }
    json_reply(detail, StatusCode::OK)
}

pub async fn delete_device(
    State(state): State<AppState>,
    Path(device_id_raw): Path<String>,
    headers: HeaderMap,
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
    match state.db.delete_device(sess.user_id, &device_id).await {
        Ok(true) => json_reply(json!({ "deleted": true, "device_id": device_id }), StatusCode::OK),
        Ok(false) => error_reply("DEVICE_NOT_FOUND", StatusCode::NOT_FOUND),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}

pub async fn delete_account(State(state): State<AppState>, headers: HeaderMap, body: Body) -> Response {
    let (_host, _cookies, Some(sess)) = (match check_post_json(&state, &headers).await {
        Ok(v) => v,
        Err(r) => return r,
    }) else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    if state
        .rate_limiter
        .exceeds(&format!("acctdel:{}", sess.user_id), 10, 300)
        .await
    {
        return error_reply("TRY_LATER", StatusCode::TOO_MANY_REQUESTS);
    }
    let raw = match read_body_limited(body, JSON_BODY_LIMIT).await {
        Ok(v) => v,
        Err(r) => return r,
    };
    let Some(values) = parse_json_strings(&headers, &raw, &["password"]) else {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    };
    let password = values["password"].clone();
    if password.is_empty() {
        return error_reply("INVALID_INPUT", StatusCode::BAD_REQUEST);
    }
    let Ok(Some(stored_hash)) = state.db.get_user_password_hash(sess.user_id).await else {
        return error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED);
    };
    let pw_ok = tokio::task::spawn_blocking(move || verify_password(&password, &stored_hash))
        .await
        .ok()
        .is_some_and(|r| !matches!(r, PasswordCheck::Invalid));
    if !pw_ok {
        return error_reply("INVALID_PASSWORD", StatusCode::FORBIDDEN);
    }
    match state.db.delete_user(sess.user_id).await {
        Ok(true) => {
            let mut resp = json_reply(json!({ "deleted": true }), StatusCode::OK);
            resp.headers_mut()
                .append(SET_COOKIE, clear_session_cookie_header(state.config.secure_cookies));
            resp.headers_mut()
                .append(SET_COOKIE, clear_csrf_cookie_header(state.config.secure_cookies));
            resp
        }
        Ok(false) => error_reply("LOGIN_REQUIRED", StatusCode::UNAUTHORIZED),
        Err(_) => error_reply("INTERNAL_ERROR", StatusCode::INTERNAL_SERVER_ERROR),
    }
}
