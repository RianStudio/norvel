use base64::Engine as _;
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use futures_util::StreamExt;
use hyper::body::Incoming;
use hyper::server::conn::http1::Builder as Http1Builder;
use hyper_util::rt::TokioIo;
use hyper_util::service::TowerToHyperService;
use pbkdf2::pbkdf2_hmac;
use reqwest::header::{COOKIE, ORIGIN};
use reqwest::{Client, StatusCode};
use rusqlite::Connection;
use norvel_account::config::{AccountConfig, AiGatewayConfig, LogFormat, TlsMode};
use norvel_account::routes::{PeerAddr, build_router};
use norvel_account::state::AppState;
use serde_json::{Value, json};
use sha2::Sha256;
use std::collections::HashMap;
use std::env;
use std::io::Write as _;
use std::path::PathBuf;
use std::process::{Command, Stdio};
use std::time::Duration;
use tempfile::TempDir;
use tokio::net::{TcpListener, TcpStream};
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::Message as WsMessage;
use tokio_tungstenite::tungstenite::handshake::client::Request as WsRequest;
use tower::ServiceExt;
use uuid::Uuid;

struct Replica {
    base_url: String,
    host_header: String,
    server_task: tokio::task::JoinHandle<()>,
    wake_task: tokio::task::JoinHandle<()>,
}

impl Drop for Replica {
    fn drop(&mut self) {
        self.server_task.abort();
        self.wake_task.abort();
    }
}

async fn spawn_replica(db_url: &str, redis_url: &str) -> Replica {
    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let port = listener.local_addr().unwrap().port();
    let host_header = format!("127.0.0.1:{port}");
    let base_url = format!("http://{host_header}");
    let web_dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../clients/web");

    let config = AccountConfig {
        secret_key: b"pg-redis-e2e-shared-secret".to_vec(),
        allowed_hosts: vec!["127.0.0.1".to_string(), "localhost".to_string()],
        database_url: db_url.to_string(),
        redis_url: redis_url.to_string(),
        db_max_conns: 10,
        db_min_conns: 1,
        ws_max_conns: 256,
        allow_signup: true,
        invite_code: String::new(),
        fcm_service_account: None,
        session_cookie_age_secs: 86400,
        web_dir,
        tls_mode: TlsMode::Proxy,
        tls_cert: PathBuf::new(),
        tls_key: PathBuf::new(),
        bind_addr: host_header.clone(),
        trust_proxy: true,
        log_format: LogFormat::Compact,
        shutdown_grace_secs: 5,
        secure_cookies: false,
        ai_gateway: AiGatewayConfig::default(),
        metrics_token: String::new(),
    };

    let (state, wake_task) = AppState::connect_production(config)
        .await
        .expect("connect_production");
    let app = build_router(state);

    let server_task = tokio::spawn(async move {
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

    // Brief pause so Redis Pub/Sub subscription is active before tests send messages
    tokio::time::sleep(Duration::from_millis(150)).await;

    Replica {
        base_url,
        host_header,
        server_task,
        wake_task,
    }
}

struct CookieClient {
    http: Client,
    cookies: HashMap<String, String>,
    csrf: String,
}

impl CookieClient {
    fn new() -> Self {
        Self {
            http: Client::builder()
                .redirect(reqwest::redirect::Policy::none())
                .build()
                .unwrap(),
            cookies: HashMap::new(),
            csrf: String::new(),
        }
    }

    fn apply_headers(&mut self, headers: &reqwest::header::HeaderMap) {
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

    async fn get(&mut self, base: &str, path: &str) -> (StatusCode, Vec<u8>) {
        let mut req = self.http.get(format!("{base}{path}"));
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        let resp = req.send().await.unwrap();
        let st = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_headers(&hdrs);
        (st, resp.bytes().await.unwrap().to_vec())
    }

    async fn post_json(&mut self, base: &str, path: &str, val: Value) -> (StatusCode, Value) {
        let mut req = self
            .http
            .post(format!("{base}{path}"))
            .header(ORIGIN, base)
            .header("X-CSRFToken", &self.csrf)
            .json(&val);
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        let resp = req.send().await.unwrap();
        let st = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_headers(&hdrs);
        let v = resp.json().await.unwrap_or_else(|_| json!({}));
        (st, v)
    }

    async fn post_bytes(
        &mut self,
        base: &str,
        path: &str,
        bytes: Vec<u8>,
        extra: &[(&str, &str)],
    ) -> StatusCode {
        let mut req = self
            .http
            .post(format!("{base}{path}"))
            .header(ORIGIN, base)
            .header("X-CSRFToken", &self.csrf)
            .header("Content-Type", "application/octet-stream")
            .body(bytes);
        if !self.cookies.is_empty() {
            req = req.header(COOKIE, self.cookie_header());
        }
        for (k, v) in extra {
            req = req.header(*k, *v);
        }
        let resp = req.send().await.unwrap();
        let st = resp.status();
        let hdrs = resp.headers().clone();
        self.apply_headers(&hdrs);
        st
    }
}

#[allow(deprecated)]
#[tokio::test]
#[ignore = "requires live TEST_DATABASE_URL and TEST_REDIS_URL containers"]
async fn multi_replica_postgres_redis_e2e() {
    let _ = rustls::crypto::ring::default_provider().install_default();
    let db_url = env::var("TEST_DATABASE_URL").expect("TEST_DATABASE_URL required");
    let redis_url = env::var("TEST_REDIS_URL").expect("TEST_REDIS_URL required");

    let pod_a = spawn_replica(&db_url, &redis_url).await;
    let pod_b = spawn_replica(&db_url, &redis_url).await;

    // 1. /readyz passes against real PostgreSQL + Redis on both pods
    assert_eq!(
        Client::new()
            .get(format!("{}/readyz", pod_a.base_url))
            .send()
            .await
            .unwrap()
            .status(),
        StatusCode::OK
    );
    assert_eq!(
        Client::new()
            .get(format!("{}/readyz", pod_b.base_url))
            .send()
            .await
            .unwrap()
            .status(),
        StatusCode::OK
    );

    // 2. import-sqlite CLI imports legacy Django SQLite DB with pbkdf2_sha256 -> upgrades to Argon2id on login!
    let dir = TempDir::new().unwrap();
    let sqlite_path = dir.path().join("legacy.sqlite3");
    let legacy_pw = "ImportedLegacyPassword42!";
    let salt = "impSalt12345";
    let mut dk = [0u8; 32];
    pbkdf2_hmac::<Sha256>(legacy_pw.as_bytes(), salt.as_bytes(), 100_000, &mut dk);
    let legacy_hash = format!("pbkdf2_sha256$100000${salt}${}", STANDARD.encode(dk));
    {
        let conn = Connection::open(&sqlite_path).unwrap();
        conn.execute_batch(&format!(
            "CREATE TABLE auth_user (id INTEGER PRIMARY KEY, username TEXT UNIQUE NOT NULL, password TEXT NOT NULL, is_active INTEGER NOT NULL);
             INSERT INTO auth_user (id, username, password, is_active) VALUES (42, 'imported_user', '{legacy_hash}', 1);"
        )).unwrap();
    }
    let bin = env!("CARGO_BIN_EXE_norvel-account");
    let imp_out = Command::new(bin)
        .args(["import-sqlite", sqlite_path.to_str().unwrap()])
        .env("DATABASE_URL", &db_url)
        .output()
        .unwrap();
    assert!(
        imp_out.status.success(),
        "import-sqlite stderr: {}",
        String::from_utf8_lossy(&imp_out.stderr)
    );

    // 3. createaccount CLI creates new user cleanly in PostgreSQL after seq reset
    let mut create_cmd = Command::new(bin)
        .args(["createaccount", "pgcliuser", "--password-stdin"])
        .env("DATABASE_URL", &db_url)
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    create_cmd
        .stdin
        .take()
        .unwrap()
        .write_all(b"PgCliPassword123!\n")
        .unwrap();
    assert!(create_cmd.wait_with_output().unwrap().status.success());

    // 4. Sign in with imported user on Pod A, immediately read session on Pod B
    let mut device = CookieClient::new();
    device.get(&pod_a.base_url, "/v1/account/session").await;
    let (st, _) = device
        .post_json(
            &pod_a.base_url,
            "/v1/account/login",
            json!({"username":"imported_user","password":legacy_pw}),
        )
        .await;
    assert_eq!(st, StatusCode::OK);

    let (st, b_sess_bytes) = device.get(&pod_b.base_url, "/v1/account/session").await;
    assert_eq!(st, StatusCode::OK);
    let b_sess: Value = serde_json::from_slice(&b_sess_bytes).unwrap();
    assert_eq!(b_sess["username"], "imported_user");

    // 5. Register device + bind key on Pod A, open inbox WebSocket on Pod A
    let (_, dev_reg) = device
        .post_json(
            &pod_a.base_url,
            "/v1/account/devices",
            json!({"installation": Uuid::new_v4().hyphenated().to_string(), "name": "Cluster Pad"}),
        )
        .await;
    let device_id = dev_reg["id"].as_str().unwrap().to_string();
    let dev_key = URL_SAFE_NO_PAD.encode([11u8; 32]);
    let cli_key = URL_SAFE_NO_PAD.encode([22u8; 32]);
    assert_eq!(
        device
            .post_json(&pod_a.base_url, "/v1/account/device/memory-key", json!({"key": dev_key}))
            .await
            .0,
        StatusCode::OK
    );

    let inbox_url = format!("ws://{}/v1/realtime/inbox", pod_a.host_header);
    let inbox_req = WsRequest::builder()
        .uri(&inbox_url)
        .header("Host", &pod_a.host_header)
        .header("Cookie", device.cookie_header())
        .header("Connection", "Upgrade")
        .header("Upgrade", "websocket")
        .header("Sec-WebSocket-Version", "13")
        .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
        .body(())
        .unwrap();
    let (mut inbox_ws, _) = tokio_tungstenite::client_async(
        inbox_req,
        TcpStream::connect(&pod_a.host_header).await.unwrap(),
    )
    .await
    .unwrap();
    assert_eq!(
        timeout(Duration::from_secs(2), inbox_ws.next())
            .await
            .unwrap()
            .unwrap()
            .unwrap(),
        WsMessage::Text("inbox".into())
    );

    // 6. Client signs in on Pod B, opens access + binds key on Pod B, posts exchange on Pod B -> wakes Device WS on Pod A via Redis Pub/Sub!
    let mut client = CookieClient::new();
    client.get(&pod_b.base_url, "/v1/account/session").await;
    assert_eq!(
        client
            .post_json(
                &pod_b.base_url,
                "/v1/account/login",
                json!({"username":"imported_user","password":legacy_pw}),
            )
            .await
            .0,
        StatusCode::OK
    );

    let (st, access_obj) = client
        .post_json(
            &pod_b.base_url,
            &format!("/v1/account/devices/{device_id}/memory-access"),
            json!({}),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    let access_id = access_obj["id"].as_str().unwrap().to_string();
    assert_eq!(
        client
            .post_json(
                &pod_b.base_url,
                &format!("/v1/account/memory-access/{access_id}/key"),
                json!({"key": cli_key}),
            )
            .await
            .0,
        StatusCode::OK
    );

    let ex_id = Uuid::new_v4().hyphenated().to_string();
    let st = client
        .post_bytes(
            &pod_b.base_url,
            &format!("/v1/account/memory-access/{access_id}/exchange/{ex_id}"),
            vec![0x77u8; 64],
            &[("X-Norvel-Stream", "1"), ("X-Norvel-Reply-Wake", "1")],
        )
        .await;
    assert_eq!(st, StatusCode::ACCEPTED);

    // Cross-replica wakeup: Pod B published -> Pod A inbox WebSocket receives "inbox"!
    let cross_wake = timeout(Duration::from_secs(3), inbox_ws.next())
        .await
        .expect("timed out waiting for cross-pod wake")
        .unwrap()
        .unwrap();
    assert_eq!(cross_wake, WsMessage::Text("inbox".into()));

    // Client connects reply WebSocket to Pod B; Device posts response on Pod A -> wakes Pod B reply WS!
    let reply_url = format!("ws://{}/v1/realtime/reply", pod_b.host_header);
    let reply_req = WsRequest::builder()
        .uri(&reply_url)
        .header("Host", &pod_b.host_header)
        .header("Cookie", client.cookie_header())
        .header("X-Norvel-Access", &access_id)
        .header("X-Norvel-Exchange", &ex_id)
        .header("Connection", "Upgrade")
        .header("Upgrade", "websocket")
        .header("Sec-WebSocket-Version", "13")
        .header("Sec-WebSocket-Key", "dGhlIHNhbXBsZSBub25jZQ==")
        .body(())
        .unwrap();
    let (mut reply_ws, _) = tokio_tungstenite::client_async(
        reply_req,
        TcpStream::connect(&pod_b.host_header).await.unwrap(),
    )
    .await
    .unwrap();
    assert_eq!(
        timeout(Duration::from_secs(2), reply_ws.next())
            .await
            .unwrap()
            .unwrap()
            .unwrap(),
        WsMessage::Text("reply".into())
    );

    let final_bytes = vec![0x88u8; 64];
    assert_eq!(
        device
            .post_bytes(
                &pod_a.base_url,
                &format!("/v1/account/device/memory-access/{access_id}/exchange/{ex_id}"),
                final_bytes.clone(),
                &[],
            )
            .await,
        StatusCode::OK
    );
    let rep_wake = timeout(Duration::from_secs(3), reply_ws.next())
        .await
        .expect("timed out waiting for cross-pod reply wake")
        .unwrap()
        .unwrap();
    assert_eq!(rep_wake, WsMessage::Text("reply".into()));

    // Client retrieves binary response from Pod B (posted by device on Pod A)
    let (st, fetched) = client
        .get(
            &pod_b.base_url,
            &format!("/v1/account/memory-access/{access_id}/exchange/{ex_id}"),
        )
        .await;
    assert_eq!(st, StatusCode::OK);
    assert_eq!(fetched, final_bytes);
}
