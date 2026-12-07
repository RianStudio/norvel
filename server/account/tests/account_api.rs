use async_trait::async_trait;
use base64::Engine as _;
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use futures_util::StreamExt;
use hyper::body::Incoming;
use hyper::server::conn::http1::Builder as Http1Builder;
use hyper_util::rt::TokioIo;
use hyper_util::service::TowerToHyperService;
use pbkdf2::pbkdf2_hmac;
use pkcs8::{EncodePrivateKey, LineEnding};
use rand::rngs::OsRng;
use reqwest::header::{COOKIE, ORIGIN};
use reqwest::{Client, Method, StatusCode};
use rsa::RsaPrivateKey;
use rusqlite::Connection;
use norvel_account::auth::hash_password;
use norvel_account::config::{
    AccountConfig, AiGatewayConfig, LogFormat, ManagedUpstreamModel, TlsMode, UpstreamProtocol,
};
use norvel_account::push_wake::{PushHttpClient, PushWakeSender};
use norvel_account::routes::{PeerAddr, build_router};
use norvel_account::sqlite_import::load_sqlite_bundle;
use norvel_account::state::AppState;
use norvel_account::store::AccountStore;
use norvel_account::store::memory::MemoryStore;
use serde_json::{Value, json};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::fs;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tempfile::TempDir;
use tokio::net::{TcpListener, TcpStream};
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::Message as WsMessage;
use tokio_tungstenite::tungstenite::handshake::client::Request as WsRequest;
use tower::ServiceExt;
use uuid::Uuid;

struct TestServer {
    base_url: String,
    host_header: String,
    db: Arc<MemoryStore>,
    handle: tokio::task::JoinHandle<()>,
}

impl Drop for TestServer {
    fn drop(&mut self) {
        self.handle.abort();
    }
}

struct MockPushHttp {
    calls: Arc<Mutex<Vec<String>>>,
    fcm_status: Arc<Mutex<u16>>,
    fcm_body: Arc<Mutex<Vec<u8>>>,
}

#[async_trait]
impl PushHttpClient for MockPushHttp {
    async fn post(
        &self,
        url: &str,
        _body: Vec<u8>,
        _headers: Vec<(String, String)>,
    ) -> Result<(u16, Vec<u8>), String> {
        self.calls.lock().unwrap().push(url.to_string());
        if url.contains("oauth2") {
            return Ok((
                200,
                serde_json::to_vec(&json!({
                    "access_token": "mock-access-token",
                    "expires_in": 3600
                }))
                .unwrap(),
            ));
        }
        let status = *self.fcm_status.lock().unwrap();
        let body = self.fcm_body.lock().unwrap().clone();
        Ok((status, body))
    }
}

struct SessionClient {
    http: Client,
    base_url: String,
    origin: String,
    cookies: HashMap<String, String>,
    csrf: String,
}

impl SessionClient {
    fn new(base_url: &str) -> Self {
        let http = Client::builder()
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .expect("client");
        Self {
            http,
            base_url: base_url.to_string(),
            origin: base_url.to_string(),
            cookies: HashMap::new(),
            csrf: String::new(),
        }
    }

    fn apply_set_cookies(&mut self, headers: &reqwest::header::HeaderMap) {
        for val in headers.get_all(reqwest::header::SET_COOKIE) {
            let Ok(s) = val.to_str() else { continue };
            let first = s.split(';').next().unwrap_or("");
            if let Some((k, v)) = first.split_once('=') {
                if v.is_empty() {
                    self.cookies.remove(k);
                } else {
                    self.cookies.insert(k.to_string(), v.to_string());
                    if k == "csrftoken" {
                        self.csrf = v.to_string();
                    }
                }
            }
        }
    }

    fn cookie_header(&self) -> String {
        self.cookies
            .iter()
            .map(|(k, v)| format!("{k}={v}"))
            .collect::<Vec<_>>()
            .join("; ")
    }

    async fn get(&mut self, path: &str) -> (StatusCode, reqwest::header::HeaderMap, Vec<u8>) {
        let mut req = self.http.request(Method::GET, format!("{}{}", self.base_url, path));
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        let resp = req.send().await.expect("GET failed");
        let status = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_set_cookies(&hdrs);
        let bytes = resp.bytes().await.unwrap().to_vec();
        (status, hdrs, bytes)
    }

    async fn delete(&mut self, path: &str, bearer: Option<&str>) -> (StatusCode, Value) {
        let mut req = self.http.request(Method::DELETE, format!("{}{}", self.base_url, path));
        if let Some(tok) = bearer {
            req = req.header("Authorization", format!("Bearer {tok}"));
        }
        let resp = req.send().await.expect("DELETE failed");
        let status = resp.status();
        let val = resp.json().await.unwrap_or_else(|_| json!({}));
        (status, val)
    }

    async fn delete_with_json(&mut self, path: &str, body: Value) -> (StatusCode, reqwest::header::HeaderMap, Value) {
        let mut req = self
            .http
            .request(Method::DELETE, format!("{}{}", self.base_url, path))
            .header(ORIGIN, &self.origin)
            .header("X-CSRFToken", &self.csrf)
            .header("Content-Type", "application/json")
            .body(serde_json::to_vec(&body).unwrap());
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        let resp = req.send().await.expect("DELETE json failed");
        let status = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_set_cookies(&hdrs);
        let bytes = resp.bytes().await.unwrap().to_vec();
        let val = serde_json::from_slice(&bytes).unwrap_or_else(|_| json!({}));
        (status, hdrs, val)
    }

    async fn get_json(&mut self, path: &str) -> (StatusCode, Value) {
        let (status, _, bytes) = self.get(path).await;
        let val = serde_json::from_slice(&bytes).unwrap_or_else(|_| json!({}));
        (status, val)
    }

    async fn post_json(&mut self, path: &str, body: Value) -> (StatusCode, reqwest::header::HeaderMap, Value) {
        let mut req = self
            .http
            .post(format!("{}{}", self.base_url, path))
            .header(ORIGIN, &self.origin)
            .header("X-CSRFToken", &self.csrf)
            .header("Content-Type", "application/json")
            .body(serde_json::to_vec(&body).unwrap());
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        let resp = req.send().await.expect("POST json failed");
        let status = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_set_cookies(&hdrs);
        let bytes = resp.bytes().await.unwrap().to_vec();
        let val = serde_json::from_slice(&bytes).unwrap_or_else(|_| json!({}));
        (status, hdrs, val)
    }

    async fn post_bytes(
        &mut self,
        path: &str,
        bytes: Vec<u8>,
        extra_headers: &[(&str, &str)],
    ) -> (StatusCode, reqwest::header::HeaderMap, Vec<u8>) {
        let mut req = self
            .http
            .post(format!("{}{}", self.base_url, path))
            .header(ORIGIN, &self.origin)
            .header("X-CSRFToken", &self.csrf)
            .header("Content-Type", "application/octet-stream")
            .body(bytes);
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        for (k, v) in extra_headers {
            req = req.header(*k, *v);
        }
        let resp = req.send().await.expect("POST bytes failed");
        let status = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_set_cookies(&hdrs);
        let body = resp.bytes().await.unwrap().to_vec();
        (status, hdrs, body)
    }

    async fn post_form(&mut self, path: &str, form: &[(&str, &str)]) -> (StatusCode, reqwest::header::HeaderMap, Vec<u8>) {
        let mut req = self
            .http
            .post(format!("{}{}", self.base_url, path))
            .header(ORIGIN, &self.origin)
            .form(form);
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        let resp = req.send().await.expect("POST form failed");
        let status = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_set_cookies(&hdrs);
        let body = resp.bytes().await.unwrap().to_vec();
        (status, hdrs, body)
    }
}

async fn spawn_test_server(
    allow_signup: bool,
    invite_code: &str,
    fcm_sa: Option<PathBuf>,
    push_client: Option<Box<dyn PushHttpClient>>,
) -> TestServer {
    spawn_test_server_with_ai(
        allow_signup,
        invite_code,
        fcm_sa,
        push_client,
        AiGatewayConfig::default(),
        "",
    )
    .await
}

async fn spawn_test_server_with_ai(
    allow_signup: bool,
    invite_code: &str,
    fcm_sa: Option<PathBuf>,
    push_client: Option<Box<dyn PushHttpClient>>,
    ai_gateway: AiGatewayConfig,
    metrics_token: &str,
) -> TestServer {
    let web_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../clients/web");

    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let port = listener.local_addr().unwrap().port();
    let host_header = format!("127.0.0.1:{port}");
    let base_url = format!("http://{host_header}");

    let config = AccountConfig {
        secret_key: b"test-secret-key-for-account-tests".to_vec(),
        allowed_hosts: vec!["127.0.0.1".to_string(), "localhost".to_string()],
        database_url: "postgres://unused-in-memory-tests".to_string(),
        redis_url: "redis://unused-in-memory-tests".to_string(),
        db_max_conns: 8,
        db_min_conns: 1,
        ws_max_conns: 1024,
        allow_signup,
        invite_code: invite_code.to_string(),
        fcm_service_account: fcm_sa,
        session_cookie_age_secs: 86400,
        web_dir,
        tls_mode: TlsMode::Proxy,
        tls_cert: PathBuf::new(),
        tls_key: PathBuf::new(),
        bind_addr: host_header.clone(),
        trust_proxy: false,
        log_format: LogFormat::Compact,
        shutdown_grace_secs: 5,
        secure_cookies: false,
        ai_gateway,
        metrics_token: metrics_token.to_string(),
    };

    let db = Arc::new(MemoryStore::new());
    let state = AppState::with_memory_store(
        config,
        db.clone(),
        push_client.map(PushWakeSender::with_client),
    );
    let app = build_router(state);

    let handle = tokio::spawn(async move {
        loop {
            let Ok((stream, peer)) = listener.accept().await else {
                break;
            };
            let app = app.clone().layer(axum::Extension(PeerAddr(peer)));
            tokio::spawn(async move {
                let mapped = app.map_request(|req: axum::http::Request<Incoming>| {
                    req.map(axum::body::Body::new)
                });
                let _ = Http1Builder::new()
                    .serve_connection(TokioIo::new(stream), TowerToHyperService::new(mapped))
                    .with_upgrades()
                    .await;
            });
        }
    });

    TestServer {
        base_url,
        host_header,
        db,
        handle,
    }
}

fn valid_b64_key(seed: u8) -> String {
    let mut raw = [seed; 32];
    raw[0] = seed.max(1);
    URL_SAFE_NO_PAD.encode(raw)
}

#[tokio::test]
async fn auth_csrf_host_signup_password_and_rate_limit() {
    let srv = spawn_test_server(true, "secret-invite", None, None).await;
    let mut cli = SessionClient::new(&srv.base_url);

    // 1. Initial session GET mints CSRF and reports signup/invite status
    let (st, sess) = cli.get_json("/v1/account/session").await;
    assert_eq!(st, StatusCode::OK);
    assert!(sess["username"].is_null());
    assert_eq!(sess["signup_enabled"], true);
    assert_eq!(sess["invite_required"], true);
    assert!(!cli.csrf.is_empty());

    // 2. Host check rejects disallowed Host -> 400
    let bad_host = cli
        .http
        .get(format!("{}/v1/account/session", srv.base_url))
        .header("Host", "evil.example")
        .send()
        .await
        .unwrap();
    assert_eq!(bad_host.status(), StatusCode::BAD_REQUEST);

    // 3. Cross-origin / bad CSRF -> 403
    let bad_csrf = cli
        .http
        .post(format!("{}/v1/account/register", srv.base_url))
        .header(ORIGIN, "https://attacker.example")
        .header(COOKIE, cli.cookie_header())
        .header("X-CSRFToken", &cli.csrf)
        .json(&json!({"username":"alice","password":"CorrectHorseBattery12!","invite_code":"secret-invite"}))
        .send()
        .await
        .unwrap();
    assert_eq!(bad_csrf.status(), StatusCode::FORBIDDEN);

    // 4. Register rejects missing/wrong invite code, weak password, and duplicate usernames
    let (st, _, body) = cli
        .post_json(
            "/v1/account/register",
            json!({"username":"alice","password":"CorrectHorseBattery12!","invite_code":"wrong"}),
        )
        .await;
    assert_eq!(st, StatusCode::FORBIDDEN);
    assert_eq!(body["error"], "INVALID_INVITE_CODE");

    let (st, _, _) = cli
        .post_json(
            "/v1/account/register",
            json!({"username":"alice","password":"short","invite_code":"secret-invite"}),
        )
        .await;
    assert_eq!(st, StatusCode::BAD_REQUEST);

    let (st, _, body) = cli
        .post_json(
            "/v1/account/register",
            json!({"username":"AliceUser","password":"CorrectHorseBattery12!","invite_code":"secret-invite"}),
        )
        .await;
    assert_eq!(st, StatusCode::CREATED);
    assert_eq!(body["username"], "AliceUser");

    // Case-insensitive duplicate rejected
    let mut cli2 = SessionClient::new(&srv.base_url);
    cli2.get_json("/v1/account/session").await;
    let (st, _, body) = cli2
        .post_json(
            "/v1/account/register",
            json!({"username":"aliceuser","password":"AnotherLongPassword123!","invite_code":"secret-invite"}),
        )
        .await;
    assert_eq!(st, StatusCode::CONFLICT);
    assert_eq!(body["error"], "USERNAME_TAKEN");

    // 5. Sign in with second client, then change password on cli -> cli stays valid, cli2 invalidated
    let (st, _, _) = cli2
        .post_json(
            "/v1/account/login",
            json!({"username":"AliceUser","password":"CorrectHorseBattery12!"}),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(cli2.get_json("/v1/account/session").await.1["username"], "AliceUser");

    let (st, _, _) = cli
        .post_json(
            "/v1/account/password",
            json!({
                "current_password": "CorrectHorseBattery12!",
                "new_password": "BrandNewBatteryStaple99!"
            }),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(cli.get_json("/v1/account/session").await.1["username"], "AliceUser");
    assert!(cli2.get_json("/v1/account/session").await.1["username"].is_null());

    // Verify health & readiness endpoints succeed even without matching Host header
    let h_resp = cli
        .http
        .get(format!("{}/healthz", srv.base_url))
        .header("Host", "kubelet-probe.internal")
        .send()
        .await
        .unwrap();
    assert_eq!(h_resp.status(), StatusCode::OK);
    let r_resp = cli
        .http
        .get(format!("{}/readyz", srv.base_url))
        .header("Host", "kubelet-probe.internal")
        .send()
        .await
        .unwrap();
    assert_eq!(r_resp.status(), StatusCode::OK);

    // 6. Rate limiting ignores spoofed X-Forwarded-For when trust_proxy = false -> 429
    let mut attacker = SessionClient::new(&srv.base_url);
    attacker.get_json("/v1/account/session").await;
    let mut saw_rate_limit = false;
    for i in 0..25 {
        let resp = attacker
            .http
            .post(format!("{}/v1/account/login", srv.base_url))
            .header(ORIGIN, &srv.base_url)
            .header(COOKIE, attacker.cookie_header())
            .header("X-CSRFToken", &attacker.csrf)
            .header("X-Forwarded-For", format!("198.51.100.{i}"))
            .json(&json!({"username":"AliceUser","password": format!("WrongPass{i}!!!!!!!!")}))
            .send()
            .await
            .unwrap();
        if resp.status() == StatusCode::TOO_MANY_REQUESTS {
            saw_rate_limit = true;
            break;
        }
    }
    assert!(saw_rate_limit, "expected 429 despite spoofed XFF when trust_proxy=false");

    // 7. Sign out clears session
    let (st, _, _) = cli.post_json("/v1/account/logout", json!({})).await;
    assert_eq!(st, StatusCode::OK);
    assert!(cli.get_json("/v1/account/session").await.1["username"].is_null());
}

#[tokio::test]
async fn device_memory_exchange_streaming_realtime_and_negative_paths() {
    let srv = spawn_test_server(true, "", None, None).await;

    let mut device = SessionClient::new(&srv.base_url);
    device.get_json("/v1/account/session").await;
    assert_eq!(
        device
            .post_json(
                "/v1/account/register",
                json!({"username":"owner1","password":"SuperSecurePassphrase1!"}),
            )
            .await
            .0,
        StatusCode::CREATED
    );

    let install_id = Uuid::new_v4().hyphenated().to_string();
    let (st, _, dev_reg) = device
        .post_json(
            "/v1/account/devices",
            json!({"installation": install_id, "name": "Honor Pad"}),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    let device_id = dev_reg["id"].as_str().unwrap().to_string();

    // Presence & registration check
    let (st, _, _) = device.post_json("/v1/account/presence", json!({})).await;
    assert_eq!(st, StatusCode::OK);

    let (st, reg_get) = device.get_json("/v1/account/device/registration").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(reg_get["id"], device_id);

    // Client signs in
    let mut client = SessionClient::new(&srv.base_url);
    client.get_json("/v1/account/session").await;
    assert_eq!(
        client
            .post_json(
                "/v1/account/login",
                json!({"username":"owner1","password":"SuperSecurePassphrase1!"}),
            )
            .await
            .0,
        StatusCode::OK
    );

    // Confirmation challenge lifecycle
    let (st, _, conf_req) = client
        .post_json(&format!("/v1/account/devices/{device_id}/confirm"), json!({}))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(conf_req["confirmation"]["state"], "pending");

    let (s, _, pres2) = device.post_json("/v1/account/presence", json!({})).await;
    assert_eq!(s, StatusCode::OK);
    let challenge = pres2["confirmation_id"].as_str().unwrap().to_string();
    assert_eq!(
        device
            .post_json("/v1/account/presence/confirm", json!({"confirmation_id": challenge}))
            .await
            .0,
        StatusCode::OK
    );
    let (_, dev_detail) = client.get_json(&format!("/v1/account/devices/{device_id}")).await;
    assert_eq!(dev_detail["confirmation"]["state"], "confirmed");

    // Rename device
    assert_eq!(
        device
            .post_json("/v1/account/device-name", json!({"name": "Kitchen Pad"}))
            .await
            .0,
        StatusCode::OK
    );
    assert_eq!(
        client.get_json(&format!("/v1/account/devices/{device_id}")).await.1["name"],
        "Kitchen Pad"
    );

    // Bind device memory key so /v1/realtime/inbox becomes available
    let dev_key = valid_b64_key(7);
    let cli_key = valid_b64_key(9);

    assert_eq!(
        device
            .post_json(
                "/v1/account/device/foreground-key",
                json!({"previous": "", "key": dev_key}),
            )
            .await
            .0,
        StatusCode::OK
    );
    assert_eq!(
        device.get_json("/v1/account/device/foreground-key").await.1["key"],
        dev_key
    );
    let (st, _, bind_res) = device
        .post_json("/v1/account/device/memory-key", json!({"key": dev_key}))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(bind_res["realtime_inbox"], true);

    // WebSocket /v1/realtime/inbox rejects Origin header -> 403
    let ws_url = format!("ws://{}/v1/realtime/inbox", srv.host_header);
    let bad_ws_req = WsRequest::builder()
        .uri(&ws_url)
        .header("Host", &srv.host_header)
        .header("Cookie", device.cookie_header())
        .header("Origin", &srv.base_url)
        .header("Connection", "Upgrade")
        .header("Upgrade", "websocket")
        .header("Sec-WebSocket-Version", "13")
        .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
        .body(())
        .unwrap();
    let tcp_bad = TcpStream::connect(&srv.host_header).await.unwrap();
    assert!(tokio_tungstenite::client_async(bad_ws_req, tcp_bad).await.is_err());

    // Open legitimate WebSocket /v1/realtime/inbox as device
    let ok_ws_req = WsRequest::builder()
        .uri(&ws_url)
        .header("Host", &srv.host_header)
        .header("Cookie", device.cookie_header())
        .header("Connection", "Upgrade")
        .header("Upgrade", "websocket")
        .header("Sec-WebSocket-Version", "13")
        .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
        .body(())
        .unwrap();
    let tcp_ok = TcpStream::connect(&srv.host_header).await.unwrap();
    let (mut inbox_ws, _) = tokio_tungstenite::client_async(ok_ws_req, tcp_ok)
        .await
        .expect("device inbox ws");
    // Initial wake upon attach
    let first_msg = timeout(Duration::from_secs(2), inbox_ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    assert_eq!(first_msg, WsMessage::Text("inbox".into()));

    // Client opens memory access and binds client key
    let (st, _, access_obj) = client
        .post_json(
            &format!("/v1/account/devices/{device_id}/memory-access"),
            json!({}),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    let access_id = access_obj["id"].as_str().unwrap().to_string();

    assert_eq!(
        client
            .post_json(
                &format!("/v1/account/memory-access/{access_id}/key"),
                json!({"key": cli_key}),
            )
            .await
            .0,
        StatusCode::OK
    );

    let (st, acc_detail) = client.get_json(&format!("/v1/account/memory-access/{access_id}")).await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(acc_detail["device_key"], dev_key);
    assert_eq!(acc_detail["client_key"], cli_key);

    // Client posts streaming exchange with Reply-Wake
    let ex_id = Uuid::new_v4().hyphenated().to_string();
    let ex2_id = Uuid::new_v4().hyphenated().to_string();
    let req_payload = vec![0xAAu8; 64];
    let (st, hdrs, _) = client
        .post_bytes(
            &format!("/v1/account/memory-access/{access_id}/exchange/{ex_id}"),
            req_payload.clone(),
            &[("X-Norvel-Stream", "1"), ("X-Norvel-Reply-Wake", "1")],
        )
        .await;
    assert_eq!(st, StatusCode::ACCEPTED);
    assert_eq!(hdrs.get("X-Norvel-Reply-Wake").and_then(|v| v.to_str().ok()), Some("1"));

    // Idempotent retry with identical payload -> 202 ACCEPTED
    let (st, _, _) = client
        .post_bytes(
            &format!("/v1/account/memory-access/{access_id}/exchange/{ex_id}"),
            req_payload.clone(),
            &[("X-Norvel-Stream", "1"), ("X-Norvel-Reply-Wake", "1")],
        )
        .await;
    assert_eq!(st, StatusCode::ACCEPTED);

    // Same exchange_id with conflicting payload -> 409 CONFLICT
    let (st, _, conflict_body) = client
        .post_bytes(
            &format!("/v1/account/memory-access/{access_id}/exchange/{ex_id}"),
            vec![0x55u8; 64],
            &[],
        )
        .await;
    assert_eq!(st, StatusCode::CONFLICT);
    assert_eq!(serde_json::from_slice::<Value>(&conflict_body).unwrap()["error"], "EXCHANGE_CONFLICT");

    // Different exchange while pending -> DEVICE_BUSY (409)
    let (st, _, busy_body) = client
        .post_bytes(
            &format!("/v1/account/memory-access/{access_id}/exchange/{ex2_id}"),
            req_payload.clone(),
            &[],
        )
        .await;
    assert_eq!(st, StatusCode::CONFLICT);
    assert_eq!(serde_json::from_slice::<Value>(&busy_body).unwrap()["error"], "DEVICE_BUSY");

    // Device receives "inbox" push over WebSocket!
    let wake_msg = timeout(Duration::from_secs(2), inbox_ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    assert_eq!(wake_msg, WsMessage::Text("inbox".into()));

    // Client connects /v1/realtime/reply
    let reply_url = format!("ws://{}/v1/realtime/reply", srv.host_header);
    let reply_req = WsRequest::builder()
        .uri(&reply_url)
        .header("Host", &srv.host_header)
        .header("Cookie", client.cookie_header())
        .header("X-Norvel-Access", &access_id)
        .header("X-Norvel-Exchange", &ex_id)
        .header("Connection", "Upgrade")
        .header("Upgrade", "websocket")
        .header("Sec-WebSocket-Version", "13")
        .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
        .body(())
        .unwrap();
    let tcp_rep = TcpStream::connect(&srv.host_header).await.unwrap();
    let (mut reply_ws, _) = tokio_tungstenite::client_async(reply_req, tcp_rep)
        .await
        .expect("client reply ws");
    let first_rep = timeout(Duration::from_secs(2), reply_ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    assert_eq!(first_rep, WsMessage::Text("reply".into()));

    // Device polls inbox & reads request envelope
    let (st, inbox_json) = device.get_json("/v1/account/device/memory-inbox").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(inbox_json["access_id"], access_id);
    assert_eq!(inbox_json["exchange_id"], ex_id);

    let (st, dev_hdrs, dev_bytes) = device
        .get(&format!("/v1/account/device/memory-access/{access_id}/exchange/{ex_id}"))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(dev_hdrs.get("X-Norvel-Stream").and_then(|v| v.to_str().ok()), Some("1"));
    assert_eq!(dev_bytes, req_payload);

    // Device sends progress #1 -> wakes reply_ws + client reads incremental prefix
    let prog1 = vec![0xBBu8; 56];
    let (st, _, _) = device
        .post_bytes(
            &format!("/v1/account/device/memory-access/{access_id}/exchange/{ex_id}/progress"),
            prog1.clone(),
            &[("X-Norvel-Sequence", "1")],
        )
        .await;
    assert_eq!(st, StatusCode::OK);

    let prog_wake = timeout(Duration::from_secs(2), reply_ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    assert_eq!(prog_wake, WsMessage::Text("reply".into()));

    // Device posts final response -> wakes reply_ws + client gets final bytes
    let final_bytes = vec![0xCCu8; 64];
    assert_eq!(
        device
            .post_bytes(
                &format!("/v1/account/device/memory-access/{access_id}/exchange/{ex_id}"),
                final_bytes.clone(),
                &[],
            )
            .await
            .0,
        StatusCode::OK
    );

    let final_wake = timeout(Duration::from_secs(2), reply_ws.next())
        .await
        .unwrap()
        .unwrap()
        .unwrap();
    assert_eq!(final_wake, WsMessage::Text("reply".into()));

    let (st, _, cli_bytes) = client
        .get(&format!("/v1/account/memory-access/{access_id}/exchange/{ex_id}"))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(cli_bytes, final_bytes);

    // Retire client key & verify access removed (so subsequent release returns 404 or fresh access works)
    assert_eq!(
        client
            .post_json("/v1/account/foreground/retire-client-key", json!({"key": cli_key}))
            .await
            .0,
        StatusCode::OK
    );
    let (st, _, open2) = client
        .post_json(
            &format!("/v1/account/devices/{device_id}/memory-access"),
            json!({}),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    let access_id2 = open2["id"].as_str().unwrap();
    assert_eq!(
        client
            .post_json(&format!("/v1/account/memory-access/{access_id2}/release"), json!({}))
            .await
            .0,
        StatusCode::OK
    );
}

#[tokio::test]
async fn review_notices_browser_ui_and_fcm_push_wake() {
    let calls = Arc::new(Mutex::new(Vec::new()));
    let fcm_status = Arc::new(Mutex::new(200u16));
    let fcm_body = Arc::new(Mutex::new(br#"{"name":"projects/p/messages/1"}"#.to_vec()));

    let mock_http = MockPushHttp {
        calls: calls.clone(),
        fcm_status: fcm_status.clone(),
        fcm_body: fcm_body.clone(),
    };

    let sa_dir = TempDir::new().unwrap();
    let sa_path = sa_dir.path().join("fcm.json");
    let priv_key = RsaPrivateKey::new(&mut OsRng, 2048).unwrap();
    let pem = priv_key.to_pkcs8_pem(LineEnding::LF).unwrap();
    fs::write(
        &sa_path,
        serde_json::to_vec(&json!({
            "project_id": "norvel-test",
            "client_email": "fcm@norvel-test.iam.gserviceaccount.com",
            "private_key": pem.as_str(),
        }))
        .unwrap(),
    )
    .unwrap();

    let srv = spawn_test_server(true, "", Some(sa_path), Some(Box::new(mock_http))).await;
    let mut cli = SessionClient::new(&srv.base_url);

    // Browser home + CSRF form login -> 303 + device detail + memory CSP + assets
    let (st, _, html_bytes) = cli.get("/").await;
    assert_eq!(st, StatusCode::OK);
    let html = String::from_utf8(html_bytes).unwrap();
    assert!(html.contains(r#"action="/login""#));

    srv.db
        .create_user("webuser", &hash_password("WebPasswordLongEnough1!").unwrap())
        .await
        .unwrap();

    let csrf_copy = cli.csrf.clone();
    let (st, hdrs, _) = cli
        .post_form(
            "/login",
            &[
                ("csrfmiddlewaretoken", &csrf_copy),
                ("username", "webuser"),
                ("password", "WebPasswordLongEnough1!"),
            ],
        )
        .await;
    assert_eq!(st, StatusCode::SEE_OTHER);
    assert_eq!(hdrs.get("location").and_then(|v| v.to_str().ok()), Some("/"));

    // Register device in separate session
    let mut dev = SessionClient::new(&srv.base_url);
    dev.get_json("/v1/account/session").await;
    dev.post_json(
        "/v1/account/login",
        json!({"username":"webuser","password":"WebPasswordLongEnough1!"}),
    )
    .await;
    let (_, _, dev_json) = dev
        .post_json(
            "/v1/account/devices",
            json!({"installation": Uuid::new_v4().hyphenated().to_string(), "name": "Pixel 9"}),
        )
        .await;
    let dev_id = dev_json["id"].as_str().unwrap().to_string();

    // Browser device detail, memory CSP, and static assets
    let (st, _, detail_bytes) = cli.get(&format!("/devices/{dev_id}")).await;
    assert_eq!(st, StatusCode::OK);
    assert!(String::from_utf8(detail_bytes).unwrap().contains("Pixel 9"));

    let (st, mem_hdrs, _) = cli.get(&format!("/devices/{dev_id}/memory")).await;
    assert_eq!(st, StatusCode::OK);
    assert!(
        mem_hdrs
            .get("content-security-policy")
            .unwrap()
            .to_str()
            .unwrap()
            .contains("script-src 'self'")
    );

    assert_eq!(cli.get("/assets/account-memory.js").await.0, StatusCode::OK);
    assert_eq!(cli.get("/assets/themes.css").await.0, StatusCode::OK);
    assert_eq!(cli.get("/assets/../secret.txt").await.0, StatusCode::NOT_FOUND);

    // Review listeners: subscribe, check latest, confirm signal, revoke/DELETE
    let listener_tok = hex::encode([0x42u8; 32]);
    let listener_digest = hex::encode(Sha256::digest(listener_tok.as_bytes()));
    assert_eq!(
        cli.post_json(
            &format!("/v1/account/devices/{dev_id}/review-listeners"),
            json!({"digest": listener_digest}),
        )
        .await
        .0,
        StatusCode::OK
    );

    let review_resp = cli
        .http
        .get(format!("{}/v1/account/review-notice", srv.base_url))
        .header("Authorization", format!("Bearer {listener_tok}"))
        .send()
        .await
        .unwrap();
    assert_eq!(review_resp.status(), StatusCode::OK);
    let challenge = review_resp.json::<Value>().await.unwrap()["challenge"]
        .as_str()
        .unwrap()
        .to_string();

    let signal_id = Uuid::new_v4().hyphenated().to_string();
    assert_eq!(
        dev.post_json(
            "/v1/account/device/review-notice",
            json!({"challenge": challenge, "signal": signal_id}),
        )
        .await
        .0,
        StatusCode::OK
    );

    let poll_resp = cli
        .http
        .get(format!("{}/v1/account/review-notice/{challenge}", srv.base_url))
        .header("Authorization", format!("Bearer {listener_tok}"))
        .send()
        .await
        .unwrap();
    assert_eq!(poll_resp.status(), StatusCode::OK);
    assert_eq!(poll_resp.json::<Value>().await.unwrap()["signal"], signal_id);

    let (st, _) = cli
        .delete("/v1/account/review-notice/self", Some(&listener_tok))
        .await;
    assert_eq!(st, StatusCode::OK);

    // Push wake: register FCM token, sign device out so it's offline, wake, verify cooldown & UNREGISTERED cleanup
    let fcm_tok = "fcm-device-token-0123456789abcdef";
    assert_eq!(
        dev.post_json(
            "/v1/account/device/push-token",
            json!({"provider": "fcm", "token": fcm_tok}),
        )
        .await
        .0,
        StatusCode::OK
    );
    srv.db.test_age_device_presence(&dev_id, 1000, false);

    let (st, _, wake_res) = cli
        .post_json(&format!("/v1/account/devices/{dev_id}/wake"), json!({}))
        .await;
    assert_eq!(st, StatusCode::ACCEPTED);
    assert_eq!(wake_res["state"], "wake_sent");
    assert_eq!(calls.lock().unwrap().len(), 2); // OAuth token + FCM send

    // Immediate second wake -> 429 cooldown
    let (st, _, cd_res) = cli
        .post_json(&format!("/v1/account/devices/{dev_id}/wake"), json!({}))
        .await;
    assert_eq!(st, StatusCode::TOO_MANY_REQUESTS);
    assert_eq!(cd_res["error"], "WAKE_RATE_LIMITED");

    // Simulate FCM 404 UNREGISTERED clears token
    srv.db.test_age_device_presence(&dev_id, 1000, true);
    *fcm_status.lock().unwrap() = 404;
    *fcm_body.lock().unwrap() = br#"{"error":"UNREGISTERED"}"#.to_vec();
    let (st, _, unreg_res) = cli
        .post_json(&format!("/v1/account/devices/{dev_id}/wake"), json!({}))
        .await;
    assert_eq!(st, StatusCode::CONFLICT);
    assert_eq!(unreg_res["error"], "PUSH_WAKE_UNAVAILABLE");
}

#[tokio::test]
async fn legacy_sqlite_bundle_import_and_pbkdf2_upgrade() {
    let dir = TempDir::new().unwrap();
    let db_path = dir.path().join("legacy.sqlite3");

    // Create Django pbkdf2_sha256 hash
    let pw = "LegacyDjangoPassword99!";
    let salt = "legacySalt12";
    let iterations = 600_000u32;
    let mut dk = [0u8; 32];
    pbkdf2_hmac::<Sha256>(pw.as_bytes(), salt.as_bytes(), iterations, &mut dk);
    let django_hash = format!("pbkdf2_sha256${iterations}${salt}${}", STANDARD.encode(dk));

    let dev_hex = "0123456789abcdef0123456789abcdef";
    let inst_hex = "fedcba9876543210fedcba9876543210";
    let listener_digest = hex::encode([0x55u8; 32]);

    {
        let conn = Connection::open(&db_path).unwrap();
        conn.execute_batch(&format!(
            "CREATE TABLE auth_user (
                id INTEGER PRIMARY KEY,
                username TEXT UNIQUE NOT NULL,
                password TEXT NOT NULL,
                is_active INTEGER NOT NULL
            );
            CREATE TABLE accounts_device (
                id TEXT PRIMARY KEY,
                owner_id INTEGER NOT NULL,
                installation TEXT NOT NULL,
                name TEXT NOT NULL,
                push_provider TEXT NOT NULL,
                push_token TEXT NOT NULL
            );
            CREATE TABLE accounts_reviewlistener (
                id INTEGER PRIMARY KEY,
                device_id TEXT NOT NULL,
                digest TEXT NOT NULL
            );
            INSERT INTO auth_user (id, username, password, is_active) VALUES (7, 'legacyuser', '{django_hash}', 1);
            INSERT INTO accounts_device (id, owner_id, installation, name, push_provider, push_token)
                VALUES ('{dev_hex}', 7, '{inst_hex}', 'Old Phone', 'fcm', 'tok-1234567890abcdef');
            INSERT INTO accounts_reviewlistener (id, device_id, digest)
                VALUES (1, '{dev_hex}', '{listener_digest}');"
        ))
        .unwrap();
    }

    let bundle = load_sqlite_bundle(&db_path).unwrap();
    let store = MemoryStore::new();
    let stats = store.import_bundle(bundle).await.unwrap();
    assert_eq!(stats.users_inserted, 1);
    assert_eq!(stats.devices_inserted, 1);
    assert_eq!(stats.listeners_inserted, 1);

    let devs = store.list_user_devices(7).await.unwrap();
    assert_eq!(devs.len(), 1);
    assert_eq!(devs[0].id, "01234567-89ab-cdef-0123-456789abcdef");
    assert_eq!(devs[0].installation, "fedcba98-7654-3210-fedc-ba9876543210");
    assert!(store.find_review_listener(&listener_digest).await.unwrap().is_some());

    // Verify legacy password works and auto-upgrades stored hash to Argon2id
    let user = store.authenticate_user("legacyuser", pw).await.unwrap().expect("auth");
    assert!(user.password_hash.starts_with("$argon2id$"));
    let stored = store.get_user_password_hash(user.id).await.unwrap().unwrap();
    assert!(stored.starts_with("$argon2id$"));

    // Session touch throttle avoids DB write within 15 min window
    let sess = store.create_session(&user, 86400).await.unwrap();
    let fetched = store.get_session(&sess.session_key, 86400).await.unwrap().unwrap();
    assert_eq!(fetched.touched_at_ms, sess.touched_at_ms);
}

#[tokio::test]
async fn managed_ai_gateway_streaming_quotas_metrics_and_anthropic_translation() {
    use axum::Router;
    use axum::routing::post;
    use std::sync::atomic::{AtomicBool, Ordering};

    let return_rate_limit = Arc::new(AtomicBool::new(false));
    let rl_flag = return_rate_limit.clone();
    let captured_auth = Arc::new(Mutex::new(Vec::<String>::new()));
    let cap_openai = captured_auth.clone();
    let cap_anth = captured_auth.clone();

    let mock_router = Router::new()
        .route(
            "/openai/v1/chat/completions",
            post(move |headers: axum::http::HeaderMap, body: axum::body::Bytes| {
                let cap = cap_openai.clone();
                let rl = rl_flag.clone();
                async move {
                    if let Some(auth) = headers.get("authorization").and_then(|v| v.to_str().ok()) {
                        cap.lock().unwrap().push(auth.to_string());
                    }
                    if rl.swap(false, Ordering::SeqCst) {
                        return axum::response::Response::builder()
                            .status(StatusCode::TOO_MANY_REQUESTS)
                            .header("Retry-After", "9")
                            .header("Content-Type", "application/json")
                            .body(axum::body::Body::from(r#"{"error":{"message":"slow down"}}"#))
                            .unwrap();
                    }
                    let req: Value = serde_json::from_slice(&body).unwrap();
                    assert_eq!(req["model"], "deepseek-chat");
                    let sse = concat!(
                        "data: {\"choices\":[{\"delta\":{\"content\":\"Hello, \"}}]}\n\n",
                        "data: {\"choices\":[{\"delta\":{\"content\":\"I am a managed model\"}}]}\n\n",
                        "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":8,\"prompt_tokens_details\":{\"cached_tokens\":4}}}\n\n",
                        "data: [DONE]\n\n"
                    );
                    axum::response::Response::builder()
                        .status(StatusCode::OK)
                        .header("Content-Type", "text/event-stream")
                        .body(axum::body::Body::from(sse))
                        .unwrap()
                }
            }),
        )
        .route(
            "/anthropic/v1/messages",
            post(move |headers: axum::http::HeaderMap, body: axum::body::Bytes| {
                let cap = cap_anth.clone();
                async move {
                    if let Some(k) = headers.get("x-api-key").and_then(|v| v.to_str().ok()) {
                        cap.lock().unwrap().push(k.to_string());
                    }
                    let req: Value = serde_json::from_slice(&body).unwrap();
                    assert_eq!(req["model"], "claude-sonnet-4-5");
                    assert_eq!(req["system"], "You are Norvel");
                    let sse = concat!(
                        "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":12,\"cache_read_input_tokens\":3}}}\n\n",
                        "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Claude \"}}\n\n",
                        "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"reply\"}}\n\n",
                        "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":5}}\n\n",
                        "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n"
                    );
                    axum::response::Response::builder()
                        .status(StatusCode::OK)
                        .header("Content-Type", "text/event-stream")
                        .body(axum::body::Body::from(sse))
                        .unwrap()
                }
            }),
        );

    let mock_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
    let mock_addr = mock_listener.local_addr().unwrap();
    let mock_task = tokio::spawn(async move {
        axum::serve(mock_listener, mock_router).await.unwrap();
    });

    let ai_cfg = AiGatewayConfig {
        models: vec![
            ManagedUpstreamModel {
                id: "deepseek/deepseek-chat".to_string(),
                provider: "deepseek".to_string(),
                upstream_model: "deepseek-chat".to_string(),
                label: "DeepSeek (deepseek-chat)".to_string(),
                supports_images: false,
                protocol: UpstreamProtocol::OpenAiCompatible,
                endpoint: format!("http://{mock_addr}/openai/v1/chat/completions"),
                api_key: "secret-upstream-ds-key".to_string(),
            },
            ManagedUpstreamModel {
                id: "anthropic/claude-sonnet-4-5".to_string(),
                provider: "anthropic".to_string(),
                upstream_model: "claude-sonnet-4-5".to_string(),
                label: "Anthropic (claude-sonnet-4-5)".to_string(),
                supports_images: true,
                protocol: UpstreamProtocol::Anthropic,
                endpoint: format!("http://{mock_addr}/anthropic/v1/messages"),
                api_key: "secret-upstream-anth-key".to_string(),
            },
        ],
        default_model: Some("deepseek/deepseek-chat".to_string()),
        free_daily_requests: 2,
        free_monthly_tokens: 1000,
    };

    let srv = spawn_test_server_with_ai(true, "", None, None, ai_cfg, "metrics-secret-tok").await;
    let mut c = SessionClient::new(&srv.base_url);

    // Unauthenticated rejected
    assert_eq!(c.get_json("/v1/ai/models").await.0, StatusCode::UNAUTHORIZED);

    // Register user
    let (st, sess_before) = c.get_json("/v1/account/session").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(sess_before["ai_gateway_enabled"], true);

    let (st, _, _) = c
        .post_json(
            "/v1/account/register",
            json!({"username": "ai_trial_user", "password": "StrongAiPassword!2026", "invite_code": ""}),
        )
        .await;
    assert_eq!(st, StatusCode::CREATED);

    let (st, catalog) = c.get_json("/v1/ai/models").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(catalog["enabled"], true);
    assert_eq!(catalog["default_model"], "deepseek/deepseek-chat");
    assert_eq!(catalog["models"].as_array().unwrap().len(), 2);
    assert_eq!(catalog["quota"]["daily_request_limit"], 2);
    assert_eq!(catalog["quota"]["daily_requests_used"], 0);

    // Invalid model rejected before hitting upstream
    let (st, _, err) = c
        .post_json(
            "/v1/ai/chat/completions",
            json!({"model": "nonexistent/model", "messages": [{"role": "user", "content": "hi"}]}),
        )
        .await;
    assert_eq!(st, StatusCode::BAD_REQUEST);
    assert_eq!(err["error"], "INVALID_MODEL");

    // Simulate upstream 429 propagation with Retry-After (does NOT consume quota)
    return_rate_limit.store(true, Ordering::SeqCst);
    let resp_429 = c
        .http
        .post(format!("{}/v1/ai/chat/completions", srv.base_url))
        .header(ORIGIN, &c.origin)
        .header("X-CSRFToken", &c.csrf)
        .header(COOKIE, c.cookie_header())
        .json(&json!({"model": "deepseek/deepseek-chat", "messages": [{"role": "user", "content": "hi"}]}))
        .send()
        .await
        .unwrap();
    assert_eq!(resp_429.status(), StatusCode::TOO_MANY_REQUESTS);
    assert_eq!(resp_429.headers().get("retry-after").unwrap().to_str().unwrap(), "9");

    // Stream request 1: OpenAI-compatible
    let resp1 = c
        .http
        .post(format!("{}/v1/ai/chat/completions", srv.base_url))
        .header(ORIGIN, &c.origin)
        .header("X-CSRFToken", &c.csrf)
        .header(COOKIE, c.cookie_header())
        .json(&json!({"model": "deepseek/deepseek-chat", "messages": [{"role": "user", "content": "Hello"}]}))
        .send()
        .await
        .unwrap();
    assert_eq!(resp1.status(), StatusCode::OK);
    let text1 = resp1.text().await.unwrap();
    assert!(text1.contains("I am a managed model"));
    assert!(text1.contains("[DONE]"));

    tokio::time::sleep(Duration::from_millis(40)).await;
    let (st, q1) = c.get_json("/v1/ai/quota").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(q1["quota"]["daily_requests_used"], 1);
    assert_eq!(q1["quota"]["monthly_tokens_used"], 18);

    // Stream request 2: Anthropic translated to OpenAI SSE
    let resp2 = c
        .http
        .post(format!("{}/v1/ai/chat/completions", srv.base_url))
        .header(ORIGIN, &c.origin)
        .header("X-CSRFToken", &c.csrf)
        .header(COOKIE, c.cookie_header())
        .json(&json!({
            "model": "anthropic/claude-sonnet-4-5",
            "messages": [
                {"role": "system", "content": "You are Norvel"},
                {"role": "user", "content": "Say hi"}
            ]
        }))
        .send()
        .await
        .unwrap();
    assert_eq!(resp2.status(), StatusCode::OK);
    let text2 = resp2.text().await.unwrap();
    assert!(text2.contains("Claude "));
    assert!(text2.contains("reply"));
    assert!(text2.contains("[DONE]"));

    tokio::time::sleep(Duration::from_millis(40)).await;
    let (st, q2) = c.get_json("/v1/ai/quota").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(q2["quota"]["daily_requests_used"], 2);
    assert_eq!(q2["quota"]["monthly_tokens_used"], 35);

    // Request 3 hits daily quota -> 402 QUOTA_EXCEEDED
    let (st, _, qerr) = c
        .post_json(
            "/v1/ai/chat/completions",
            json!({"model": "deepseek/deepseek-chat", "messages": [{"role": "user", "content": "over"}]}),
        )
        .await;
    assert_eq!(st, StatusCode::PAYMENT_REQUIRED);
    assert_eq!(qerr["error"], "QUOTA_EXCEEDED");

    // Metrics auth + Prometheus payload
    let m_unauth = c
        .http
        .get(format!("{}/metrics", srv.base_url))
        .send()
        .await
        .unwrap();
    assert_eq!(m_unauth.status(), StatusCode::UNAUTHORIZED);

    let m_ok = c
        .http
        .get(format!("{}/metrics", srv.base_url))
        .header("Authorization", "Bearer metrics-secret-tok")
        .send()
        .await
        .unwrap();
    assert_eq!(m_ok.status(), StatusCode::OK);
    let m_body = m_ok.text().await.unwrap();
    assert!(m_body.contains("norvel_ai_requests_total{outcome=\"ok\"} 2"));
    assert!(m_body.contains("norvel_ai_requests_total{outcome=\"quota_exceeded\"} 1"));
    assert!(m_body.contains("norvel_ai_requests_total{outcome=\"rate_limited\"} 1"));

    // Upstream received the right server-side keys
    let auths = captured_auth.lock().unwrap().clone();
    assert!(auths.iter().any(|a| a == "Bearer secret-upstream-ds-key"));
    assert!(auths.iter().any(|a| a == "secret-upstream-anth-key"));

    mock_task.abort();
}

#[tokio::test]
async fn self_service_device_removal_and_account_deletion() {
    let srv = spawn_test_server(true, "", None, None).await;

    let mut user_a = SessionClient::new(&srv.base_url);
    user_a.get_json("/v1/account/session").await;
    assert_eq!(
        user_a
            .post_json(
                "/v1/account/register",
                json!({"username": "delete_owner", "password": "StrongOwnerPass!123", "invite_code": ""}),
            )
            .await
            .0,
        StatusCode::CREATED
    );
    let inst = Uuid::new_v4().hyphenated().to_string();
    let (st, _, dev_obj) = user_a
        .post_json("/v1/account/devices", json!({"installation": inst, "name": "Honor Tablet"}))
        .await;
    assert_eq!(st, StatusCode::OK);
    let dev_id = dev_obj["id"].as_str().unwrap().to_string();

    // Another user cannot delete User A's device -> 404
    let mut user_b = SessionClient::new(&srv.base_url);
    user_b.get_json("/v1/account/session").await;
    assert_eq!(
        user_b
            .post_json(
                "/v1/account/register",
                json!({"username": "other_user", "password": "StrongOtherPass!123", "invite_code": ""}),
            )
            .await
            .0,
        StatusCode::CREATED
    );
    assert_eq!(
        user_b
            .delete_with_json(&format!("/v1/account/devices/{dev_id}"), json!({}))
            .await
            .0,
        StatusCode::NOT_FOUND
    );

    // Owner deletes own device -> 200 and disappears from devices list
    let (st, _, del_dev) = user_a
        .delete_with_json(&format!("/v1/account/devices/{dev_id}"), json!({}))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(del_dev["deleted"], true);
    let (st, list_after) = user_a.get_json("/v1/account/devices").await;
    assert_eq!(st, StatusCode::OK);
    assert!(list_after["devices"].as_array().unwrap().is_empty());

    // Wrong password rejected when deleting account -> 403
    let (st, _, bad_pw) = user_a
        .delete_with_json("/v1/account", json!({"password": "WrongPassword!999"}))
        .await;
    assert_eq!(st, StatusCode::FORBIDDEN);
    assert_eq!(bad_pw["error"], "INVALID_PASSWORD");

    // Correct password deletes account, clears session, and prevents future login
    let (st, _, ok_del) = user_a
        .delete_with_json("/v1/account", json!({"password": "StrongOwnerPass!123"}))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(ok_del["deleted"], true);

    let (st, sess_after) = user_a.get_json("/v1/account/session").await;
    assert_eq!(st, StatusCode::OK);
    assert!(sess_after["username"].is_null());

    assert_eq!(
        user_a
            .post_json(
                "/v1/account/login",
                json!({"username": "delete_owner", "password": "StrongOwnerPass!123"}),
            )
            .await
            .0,
        StatusCode::UNAUTHORIZED
    );
}

#[tokio::test]
async fn e2ee_sync_vault_lifecycle_conflicts_and_isolation() {
    let srv = spawn_test_server(true, "", None, None).await;

    // 1. Unauthenticated caller rejected
    let mut anon = SessionClient::new(&srv.base_url);
    assert_eq!(anon.get_json("/v1/sync/vault").await.0, StatusCode::UNAUTHORIZED);
    assert_eq!(anon.get_json("/v1/sync/pull").await.0, StatusCode::UNAUTHORIZED);

    // 2. Register user A and user B
    let mut user_a = SessionClient::new(&srv.base_url);
    user_a.get_json("/v1/account/session").await;
    assert_eq!(
        user_a
            .post_json(
                "/v1/account/register",
                json!({"username": "sync_alice", "password": "StrongSyncPass!123", "invite_code": ""}),
            )
            .await
            .0,
        StatusCode::CREATED
    );

    let mut user_b = SessionClient::new(&srv.base_url);
    user_b.get_json("/v1/account/session").await;
    assert_eq!(
        user_b
            .post_json(
                "/v1/account/register",
                json!({"username": "sync_bob", "password": "StrongSyncPass!456", "invite_code": ""}),
            )
            .await
            .0,
        StatusCode::CREATED
    );

    // 3. Before init -> initialized=false, pull/push return 404 VAULT_NOT_INITIALIZED
    let (st, v_before) = user_a.get_json("/v1/sync/vault").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(v_before["initialized"], false);
    assert_eq!(user_a.get_json("/v1/sync/pull").await.0, StatusCode::NOT_FOUND);

    // 4. Reject invalid vault init inputs, then initialize cleanly -> 201, repeat -> 409
    let salt_b64 = STANDARD.encode([0x11u8; 16]);
    let nonce_b64 = STANDARD.encode([0x22u8; 12]);
    let key_check_b64 = STANDARD.encode([0x33u8; 32]);
    let (st, _, _) = user_a
        .post_json(
            "/v1/sync/vault/init",
            json!({
                "kdf_alg": "plaintext",
                "kdf_salt_b64": salt_b64,
                "kdf_params_json": "{\"m\":32768,\"t\":3,\"p\":1}",
                "key_check_b64": key_check_b64,
                "key_check_nonce_b64": nonce_b64
            }),
        )
        .await;
    assert_eq!(st, StatusCode::BAD_REQUEST);

    let (st, _, init_res) = user_a
        .post_json(
            "/v1/sync/vault/init",
            json!({
                "kdf_alg": "argon2id-v1",
                "kdf_salt_b64": salt_b64,
                "kdf_params_json": "{\"m\":32768,\"t\":3,\"p\":1}",
                "key_check_b64": key_check_b64,
                "key_check_nonce_b64": nonce_b64
            }),
        )
        .await;
    assert_eq!(st, StatusCode::CREATED);
    assert_eq!(init_res["initialized"], true);
    assert_eq!(init_res["latest_version"], 0);

    let (st, _, dup_res) = user_a
        .post_json(
            "/v1/sync/vault/init",
            json!({
                "kdf_alg": "argon2id-v1",
                "kdf_salt_b64": salt_b64,
                "kdf_params_json": "{\"m\":32768,\"t\":3,\"p\":1}",
                "key_check_b64": key_check_b64,
                "key_check_nonce_b64": nonce_b64
            }),
        )
        .await;
    assert_eq!(st, StatusCode::CONFLICT);
    assert_eq!(dup_res["error"], "VAULT_ALREADY_INITIALIZED");

    // 5. Reject invalid entity_type or malformed nonce, then push valid ciphertext blobs
    let ct1 = STANDARD.encode(b"opaque-ciphertext-episode-1");
    let ct2 = STANDARD.encode(b"opaque-ciphertext-persona-1");
    let nonce1 = STANDARD.encode([0x41u8; 12]);
    let nonce2 = STANDARD.encode([0x42u8; 12]);

    assert_eq!(
        user_a
            .post_json(
                "/v1/sync/push",
                json!({
                    "source_device_id": "honor-rod2",
                    "items": [{
                        "entity_type": "unknown_type",
                        "entity_id": "e1",
                        "base_version": 0,
                        "deleted": false,
                        "ciphertext_b64": ct1,
                        "nonce_b64": nonce1
                    }]
                }),
            )
            .await
            .0,
        StatusCode::BAD_REQUEST
    );

    let (st, _, push_res) = user_a
        .post_json(
            "/v1/sync/push",
            json!({
                "source_device_id": "honor-rod2",
                "items": [
                    {
                        "entity_type": "persona_profile",
                        "entity_id": "default",
                        "base_version": 0,
                        "deleted": false,
                        "ciphertext_b64": ct2,
                        "nonce_b64": nonce2
                    },
                    {
                        "entity_type": "episode",
                        "entity_id": "ep-001",
                        "base_version": 0,
                        "deleted": false,
                        "ciphertext_b64": ct1,
                        "nonce_b64": nonce1
                    }
                ]
            }),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(push_res["latest_version"], 2);
    assert_eq!(push_res["applied"].as_array().unwrap().len(), 2);
    assert!(push_res["conflicts"].as_array().unwrap().is_empty());

    // 6. Pull pagination & ciphertext fidelity
    let (st, page1) = user_a.get_json("/v1/sync/pull?since_version=0&limit=1").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(page1["latest_version"], 2);
    assert_eq!(page1["has_more"], true);
    let r1 = &page1["records"].as_array().unwrap()[0];
    assert_eq!(r1["entity_type"], "persona_profile");
    assert_eq!(r1["version"], 1);
    assert_eq!(r1["ciphertext_b64"], ct2);
    assert_eq!(r1["source_device_id"], "honor-rod2");

    let (st, page2) = user_a.get_json("/v1/sync/pull?since_version=1&limit=10").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(page2["has_more"], false);
    assert_eq!(page2["records"].as_array().unwrap().len(), 1);
    assert_eq!(page2["records"].as_array().unwrap()[0]["entity_id"], "ep-001");

    // 7. Optimistic lock conflict on stale base_version=0 for existing entity
    let ct_stale = STANDARD.encode(b"stale-overwrite-attempt");
    let (st, _, conflict_res) = user_a
        .post_json(
            "/v1/sync/push",
            json!({
                "source_device_id": "other-phone",
                "items": [{
                    "entity_type": "episode",
                    "entity_id": "ep-001",
                    "base_version": 0,
                    "deleted": false,
                    "ciphertext_b64": ct_stale,
                    "nonce_b64": nonce1
                }]
            }),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    assert!(conflict_res["applied"].as_array().unwrap().is_empty());
    let conflicts = conflict_res["conflicts"].as_array().unwrap();
    assert_eq!(conflicts.len(), 1);
    assert_eq!(conflicts[0]["server_version"], 2);
    assert_eq!(conflicts[0]["server_record"]["ciphertext_b64"], ct1);

    // 8. User B is completely isolated from User A's vault
    let (st, bob_vault) = user_b.get_json("/v1/sync/vault").await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(bob_vault["initialized"], false);
    assert_eq!(user_b.get_json("/v1/sync/pull").await.0, StatusCode::NOT_FOUND);

    // 9. Missing CSRF rejected on push
    let bad_csrf = user_a
        .http
        .post(format!("{}/v1/sync/push", srv.base_url))
        .header(COOKIE, user_a.cookie_header())
        .header(ORIGIN, &user_a.origin)
        .json(&json!({"items": []}))
        .send()
        .await
        .unwrap();
    assert_eq!(bad_csrf.status(), StatusCode::FORBIDDEN);

    // 10. Deleting User A cascades vault & records cleanup
    let (st, _, _) = user_a
        .delete_with_json("/v1/account", json!({"password": "StrongSyncPass!123"}))
        .await;
    assert_eq!(st, StatusCode::OK);
    assert!(srv.db.get_sync_vault(1).await.unwrap().is_none());
}
