use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde::Deserialize;
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::io::Read;
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt, BufReader, copy_bidirectional};
use tokio::net::TcpStream;
use tokio::sync::{Notify, Semaphore, oneshot};
use tokio::time::{Instant, sleep, timeout, timeout_at};
use tokio_rustls::server::TlsStream;

pub const PROTOCOL: &str = "norvel-relay-v1";
pub const OFFER_TTL: Duration = Duration::from_secs(30);
pub const OFFER_GRACE: Duration = Duration::from_millis(500);
pub const ACCEPT_TIMEOUT: Duration = Duration::from_secs(3);
pub const REQUEST_TTL: Duration = Duration::from_secs(15);
pub const READ_HEADER_TIMEOUT: Duration = Duration::from_secs(4);
pub const MAX_HEADER_BYTES: usize = 4096;
pub const MAX_OPEN_CONNS: usize = 4096;

#[derive(Clone, Copy, Debug)]
pub struct BrokerConfig {
    pub max_conns: usize,
    pub offer_ttl: Duration,
    pub request_ttl: Duration,
}

impl Default for BrokerConfig {
    fn default() -> Self {
        Self {
            max_conns: MAX_OPEN_CONNS,
            offer_ttl: OFFER_TTL,
            request_ttl: REQUEST_TTL,
        }
    }
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RouteConfig {
    device_sha256: String,
    client_sha256: Vec<String>,
}

type AuthenticatedStream = BufReader<TlsStream<TcpStream>>;

struct Attempt {
    ready: oneshot::Sender<Option<AuthenticatedStream>>,
}

struct Route {
    waiter: Mutex<Option<oneshot::Sender<Attempt>>>,
    notify: Notify,
}

impl Route {
    fn new() -> Self {
        Self {
            waiter: Mutex::new(None),
            notify: Notify::new(),
        }
    }
}

#[derive(Clone)]
struct Peer {
    route: Arc<Route>,
    is_device: bool,
}

#[derive(Clone)]
pub struct Broker {
    credentials: Arc<HashMap<[u8; 32], Peer>>,
    slots: Arc<Semaphore>,
    config: BrokerConfig,
}

impl Broker {
    pub fn from_reader<R: Read>(reader: R) -> Result<Self, String> {
        Self::from_reader_with_config(reader, BrokerConfig::default())
    }

    pub fn from_reader_with_config<R: Read>(mut reader: R, config: BrokerConfig) -> Result<Self, String> {
        let mut buf = Vec::new();
        reader
            .read_to_end(&mut buf)
            .map_err(|e| format!("failed to read route configuration: {e}"))?;
        let routes: Vec<RouteConfig> = serde_json::from_slice(&buf)
            .map_err(|_| "expected a nonempty array of device routes".to_string())?;
        if routes.is_empty() {
            return Err("expected a nonempty array of device routes".to_string());
        }
        let mut credentials = HashMap::new();
        for (i, cfg) in routes.iter().enumerate() {
            if cfg.client_sha256.is_empty() {
                return Err(format!("route {i} has no clients"));
            }
            let route = Arc::new(Route::new());
            let mut all_digests = Vec::with_capacity(1 + cfg.client_sha256.len());
            all_digests.push((true, &cfg.device_sha256));
            for c in &cfg.client_sha256 {
                all_digests.push((false, c));
            }
            for (is_device, encoded) in all_digests {
                let raw = hex::decode(encoded)
                    .map_err(|_| format!("invalid credential digest on route {i}"))?;
                let digest: [u8; 32] = raw
                    .try_into()
                    .map_err(|_| format!("invalid credential digest on route {i}"))?;
                if credentials.contains_key(&digest) {
                    return Err(format!("duplicate credential digest on route {i}"));
                }
                credentials.insert(
                    digest,
                    Peer {
                        route: route.clone(),
                        is_device,
                    },
                );
            }
        }
        Ok(Self {
            credentials: Arc::new(credentials),
            slots: Arc::new(Semaphore::new(config.max_conns.max(1))),
            config,
        })
    }

    pub fn slots(&self) -> Arc<Semaphore> {
        self.slots.clone()
    }

    pub async fn handle_tls_connection(&self, tls: TlsStream<TcpStream>) {
        let mut stream = BufReader::new(tls);
        let req = match timeout(READ_HEADER_TIMEOUT, read_http_request(&mut stream)).await {
            Ok(Ok(Some(r))) => r,
            _ => return,
        };

        if req.version != "HTTP/1.1"
            || req.method != "GET"
            || req.has_query
            || req.has_nonzero_body
            || (req.path != "/v1/device" && req.path != "/v1/connect")
        {
            let _ = write_error(&mut stream, 400, "Bad Request", "INVALID_REQUEST").await;
            return;
        }

        let peer = match req
            .authorization
            .as_deref()
            .and_then(|v| v.strip_prefix("Bearer "))
            .and_then(|token| {
                let decoded = URL_SAFE_NO_PAD.decode(token).ok()?;
                if decoded.len() != 32 || URL_SAFE_NO_PAD.encode(&decoded) != token {
                    return None;
                }
                let digest: [u8; 32] = Sha256::digest(token.as_bytes()).into();
                self.credentials.get(&digest).cloned()
            }) {
            Some(p) if p.is_device == (req.path == "/v1/device") => p,
            _ => {
                let _ = write_error(&mut stream, 403, "Forbidden", "DENIED").await;
                return;
            }
        };

        if !req
            .upgrade
            .as_deref()
            .is_some_and(|u| u.eq_ignore_ascii_case(PROTOCOL))
            || !has_upgrade_token(&req.connection)
        {
            let _ = write_error(&mut stream, 400, "Bad Request", "UPGRADE_REQUIRED").await;
            return;
        }

        if peer.is_device {
            handle_device_offer(&peer.route, stream, self.config.offer_ttl).await;
        } else {
            handle_client_connect(&peer.route, stream, self.config.request_ttl).await;
        }
    }
}

struct ParsedRequest {
    method: String,
    path: String,
    has_query: bool,
    version: String,
    has_nonzero_body: bool,
    authorization: Option<String>,
    upgrade: Option<String>,
    connection: Vec<String>,
}

async fn read_http_request<S: AsyncRead + Unpin>(
    stream: &mut BufReader<S>,
) -> Result<Option<ParsedRequest>, ()> {
    let mut total_bytes = 0usize;
    let mut request_line = String::new();
    let n = stream.read_line(&mut request_line).await.map_err(|_| ())?;
    if n == 0 {
        return Ok(None);
    }
    total_bytes += n;
    if total_bytes > MAX_HEADER_BYTES {
        return Err(());
    }
    let trimmed_line = request_line.trim_end_matches(['\r', '\n']);
    let mut parts = trimmed_line.split(' ');
    let method = parts.next().unwrap_or("").to_string();
    let target = parts.next().unwrap_or("");
    let version = parts.next().unwrap_or("").to_string();
    if parts.next().is_some() || method.is_empty() || target.is_empty() || version.is_empty() {
        return Err(());
    }

    let (path, has_query) = match target.split_once('?') {
        Some((p, _)) => (p.to_string(), true),
        None => (target.to_string(), false),
    };

    let mut has_nonzero_body = false;
    let mut authorization = None;
    let mut upgrade = None;
    let mut connection = Vec::new();

    loop {
        let mut line = String::new();
        let n = stream.read_line(&mut line).await.map_err(|_| ())?;
        if n == 0 {
            return Err(());
        }
        total_bytes += n;
        if total_bytes > MAX_HEADER_BYTES {
            return Err(());
        }
        let header_line = line.trim_end_matches(['\r', '\n']);
        if header_line.is_empty() {
            break;
        }
        let Some((name, val)) = header_line.split_once(':') else {
            return Err(());
        };
        let name = name.trim();
        let val = val.trim();
        if name.eq_ignore_ascii_case("authorization") {
            authorization = Some(val.to_string());
        } else if name.eq_ignore_ascii_case("upgrade") {
            upgrade = Some(val.to_string());
        } else if name.eq_ignore_ascii_case("connection") {
            connection.push(val.to_string());
        } else if name.eq_ignore_ascii_case("transfer-encoding")
            || (name.eq_ignore_ascii_case("content-length") && val != "0")
        {
            has_nonzero_body = true;
        }
    }

    Ok(Some(ParsedRequest {
        method,
        path,
        has_query,
        version,
        has_nonzero_body,
        authorization,
        upgrade,
        connection,
    }))
}

fn has_upgrade_token(headers: &[String]) -> bool {
    headers.iter().any(|h| {
        h.split(',')
            .any(|word| word.trim().eq_ignore_ascii_case("upgrade"))
    })
}

async fn write_error<S: AsyncWrite + Unpin>(
    stream: &mut S,
    status: u16,
    reason: &str,
    msg: &str,
) -> std::io::Result<()> {
    let body = format!("{msg}\n");
    let head = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: text/plain; charset=utf-8\r\nCache-Control: no-store\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    stream.write_all(head.as_bytes()).await?;
    stream.write_all(body.as_bytes()).await?;
    stream.flush().await
}

async fn write_no_content<S: AsyncWrite + Unpin>(stream: &mut S) -> std::io::Result<()> {
    stream
        .write_all(b"HTTP/1.1 204 No Content\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
        .await?;
    stream.flush().await
}

async fn write_upgrade<S: AsyncWrite + Unpin>(stream: &mut S) -> std::io::Result<()> {
    let head = format!(
        "HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: {PROTOCOL}\r\nCache-Control: no-store\r\n\r\n"
    );
    stream.write_all(head.as_bytes()).await?;
    stream.flush().await
}

async fn handle_device_offer(
    route: &Arc<Route>,
    mut stream: AuthenticatedStream,
    offer_ttl: Duration,
) {
    let (attempt_tx, attempt_rx) = oneshot::channel::<Attempt>();
    let registered = {
        let mut waiter = route.waiter.lock().expect("route mutex poisoned");
        if waiter.is_some() {
            false
        } else {
            *waiter = Some(attempt_tx);
            true
        }
    };
    if !registered {
        let _ = write_error(&mut stream, 409, "Conflict", "ALREADY_WAITING").await;
        return;
    }
    route.notify.notify_waiters();

    let timer = sleep(offer_ttl);
    tokio::pin!(timer);
    tokio::pin!(attempt_rx);

    let mut probe = [0u8; 1];
    let attempt = tokio::select! {
        res = &mut attempt_rx => match res {
            Ok(attempt) => attempt,
            Err(_) => return,
        },
        _ = &mut timer => {
            let still_waiting = route.waiter.lock().expect("route mutex poisoned").take().is_some();
            if !still_waiting {
                if let Ok(attempt) = attempt_rx.try_recv() {
                    let _ = attempt.ready.send(None);
                }
                return;
            }
            let _ = write_no_content(&mut stream).await;
            return;
        }
        _ = stream.read(&mut probe) => {
            let still_waiting = route.waiter.lock().expect("route mutex poisoned").take().is_some();
            if !still_waiting && let Ok(attempt) = attempt_rx.try_recv() {
                let _ = attempt.ready.send(None);
            }
            return;
        }
    };

    if timeout(ACCEPT_TIMEOUT, write_upgrade(&mut stream))
        .await
        .ok()
        .and_then(Result::ok)
        .is_none()
    {
        let _ = attempt.ready.send(None);
        return;
    }

    let mut ack = [0u8; 1];
    let ack_ok = matches!(
        timeout(ACCEPT_TIMEOUT, stream.read_exact(&mut ack)).await,
        Ok(Ok(_)) if ack[0] == 1
    );
    if ack_ok {
        let _ = attempt.ready.send(Some(stream));
    } else {
        let _ = attempt.ready.send(None);
        let _ = stream.into_inner().shutdown().await;
    }
}

async fn handle_client_connect(
    route: &Arc<Route>,
    mut client: AuthenticatedStream,
    request_ttl: Duration,
) {
    let deadline = Instant::now() + OFFER_GRACE;
    let ready_rx = loop {
        let notified = route.notify.notified();
        tokio::pin!(notified);
        let maybe_waiter = route.waiter.lock().expect("route mutex poisoned").take();
        if let Some(dev_tx) = maybe_waiter {
            let (ready_tx, ready_rx) = oneshot::channel();
            if dev_tx.send(Attempt { ready: ready_tx }).is_ok() {
                break ready_rx;
            }
            continue;
        }
        if timeout_at(deadline, notified).await.is_err() {
            let _ = write_error(&mut client, 503, "Service Unavailable", "DEVICE_UNAVAILABLE").await;
            return;
        }
    };

    let device = match timeout(ACCEPT_TIMEOUT, ready_rx).await {
        Ok(Ok(Some(dev))) => dev,
        _ => {
            let _ = write_error(&mut client, 503, "Service Unavailable", "DEVICE_UNAVAILABLE").await;
            return;
        }
    };

    if timeout(ACCEPT_TIMEOUT, write_upgrade(&mut client))
        .await
        .ok()
        .and_then(Result::ok)
        .is_none()
    {
        return;
    }

    let mut device = device;
    let _ = timeout(request_ttl, copy_bidirectional(&mut client, &mut device)).await;
    let _ = client.into_inner().shutdown().await;
    let _ = device.into_inner().shutdown().await;
}
