use chrono::Utc;
use rustls::ServerConfig;
use norvel_relay::broker::{Broker, BrokerConfig, MAX_OPEN_CONNS, OFFER_TTL, REQUEST_TTL};
use norvel_relay::certs::{check_certificates, load_identity};
use std::env;
use std::fs::File;
use std::path::PathBuf;
use std::process::ExitCode;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;
use tokio::net::TcpListener;
use tokio::sync::Notify;
use tokio_rustls::TlsAcceptor;
use tracing::{error, info};
use tracing_subscriber::EnvFilter;

#[derive(Clone, Copy, PartialEq, Eq)]
enum LogFormat {
    Compact,
    Json,
}

struct Args {
    listen: String,
    cert: Option<PathBuf>,
    key: Option<PathBuf>,
    routes: Option<PathBuf>,
    check: bool,
    check_origins: Vec<String>,
    max_conns: usize,
    offer_ttl_secs: u64,
    request_ttl_secs: u64,
    log_format: LogFormat,
}

fn usage() {
    eprintln!(
        "usage: norvel-relay [--listen ADDR] --cert CERT --key KEY --routes ROUTES [--max-conns N] [--offer-ttl SECS] [--request-ttl SECS] [--log-format compact|json] [--check] [--check-origin ORIGIN ...]"
    );
}

fn parse_args() -> Result<Args, i32> {
    let env_max_conns = env::var("NORVEL_RELAY_MAX_CONNS")
        .ok()
        .and_then(|v| v.parse::<usize>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(MAX_OPEN_CONNS);
    let env_offer_ttl = env::var("NORVEL_RELAY_OFFER_TTL")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(OFFER_TTL.as_secs());
    let env_request_ttl = env::var("NORVEL_RELAY_REQUEST_TTL")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .filter(|&v| v > 0)
        .unwrap_or(REQUEST_TTL.as_secs());
    let env_log_format = match env::var("NORVEL_LOG_FORMAT")
        .ok()
        .as_deref()
        .map(|v| v.trim().to_ascii_lowercase())
        .as_deref()
    {
        Some("json") => LogFormat::Json,
        _ => LogFormat::Compact,
    };

    let mut args = Args {
        listen: "127.0.0.1:8444".to_string(),
        cert: None,
        key: None,
        routes: None,
        check: false,
        check_origins: Vec::new(),
        max_conns: env_max_conns,
        offer_ttl_secs: env_offer_ttl,
        request_ttl_secs: env_request_ttl,
        log_format: env_log_format,
    };
    let raw: Vec<String> = env::args().skip(1).collect();
    let mut i = 0;
    while i < raw.len() {
        let flag = &raw[i];
        let (name, inline_val) = if let Some(rest) = flag.strip_prefix("--") {
            match rest.split_once('=') {
                Some((n, v)) => (n, Some(v.to_string())),
                None => (rest, None),
            }
        } else if let Some(rest) = flag.strip_prefix('-') {
            match rest.split_once('=') {
                Some((n, v)) => (n, Some(v.to_string())),
                None => (rest, None),
            }
        } else {
            usage();
            return Err(2);
        };
        let mut take_val = || -> Result<String, i32> {
            if let Some(v) = inline_val.clone() {
                return Ok(v);
            }
            i += 1;
            if i >= raw.len() {
                usage();
                return Err(2);
            }
            Ok(raw[i].clone())
        };
        match name {
            "listen" => args.listen = take_val()?,
            "cert" => args.cert = Some(PathBuf::from(take_val()?)),
            "key" => args.key = Some(PathBuf::from(take_val()?)),
            "routes" => args.routes = Some(PathBuf::from(take_val()?)),
            "check" => args.check = true,
            "check-origin" => args.check_origins.push(take_val()?),
            "max-conns" => {
                args.max_conns = take_val()?
                    .parse::<usize>()
                    .ok()
                    .filter(|&v| v > 0)
                    .ok_or(2)?;
            }
            "offer-ttl" => {
                args.offer_ttl_secs = take_val()?
                    .parse::<u64>()
                    .ok()
                    .filter(|&v| v > 0)
                    .ok_or(2)?;
            }
            "request-ttl" => {
                args.request_ttl_secs = take_val()?
                    .parse::<u64>()
                    .ok()
                    .filter(|&v| v > 0)
                    .ok_or(2)?;
            }
            "log-format" => {
                args.log_format = match take_val()?.to_ascii_lowercase().as_str() {
                    "json" => LogFormat::Json,
                    "compact" => LogFormat::Compact,
                    _ => return Err(2),
                };
            }
            "help" | "h" => {
                usage();
                return Err(0);
            }
            _ => {
                usage();
                return Err(2);
            }
        }
        i += 1;
    }
    Ok(args)
}

fn init_tracing(format: LogFormat) {
    let filter = EnvFilter::try_from_default_env()
        .unwrap_or_else(|_| EnvFilter::new("norvel_relay=info,warn"));
    match format {
        LogFormat::Json => {
            tracing_subscriber::fmt()
                .with_env_filter(filter)
                .json()
                .with_current_span(false)
                .init();
        }
        LogFormat::Compact => {
            tracing_subscriber::fmt()
                .with_env_filter(filter)
                .with_target(false)
                .compact()
                .init();
        }
    }
}

async fn wait_shutdown_signal() {
    let ctrl_c = async {
        let _ = tokio::signal::ctrl_c().await;
    };
    #[cfg(unix)]
    let terminate = async {
        if let Ok(mut sig) =
            tokio::signal::unix::signal(tokio::signal::unix::SignalKind::terminate())
        {
            sig.recv().await;
        } else {
            std::future::pending::<()>().await;
        }
    };
    #[cfg(not(unix))]
    let terminate = std::future::pending::<()>();

    tokio::select! {
        _ = ctrl_c => {}
        _ = terminate => {}
    }
}

#[allow(deprecated)]
#[tokio::main]
async fn main() -> ExitCode {
    let _ = rustls::crypto::ring::default_provider().install_default();

    let args = match parse_args() {
        Ok(a) => a,
        Err(code) => return ExitCode::from(code as u8),
    };
    let (Some(routes_path), Some(cert_path), Some(key_path)) = (args.routes, args.cert, args.key)
    else {
        eprintln!("cannot open route configuration");
        return ExitCode::FAILURE;
    };

    let Ok(routes_file) = File::open(&routes_path) else {
        eprintln!("cannot open route configuration");
        return ExitCode::FAILURE;
    };
    let broker_cfg = BrokerConfig {
        max_conns: args.max_conns,
        offer_ttl: Duration::from_secs(args.offer_ttl_secs),
        request_ttl: Duration::from_secs(args.request_ttl_secs),
    };
    let broker = match Broker::from_reader_with_config(routes_file, broker_cfg) {
        Ok(b) => b,
        Err(err) => {
            eprintln!("{err}");
            return ExitCode::FAILURE;
        }
    };
    let (certs, key) = match load_identity(&cert_path, &key_path) {
        Ok(pair) => pair,
        Err(err) => {
            eprintln!("{err}");
            return ExitCode::FAILURE;
        }
    };

    if args.check || !args.check_origins.is_empty() {
        if let Err(err) = check_certificates(&certs, Utc::now(), &args.check_origins) {
            eprintln!("{err}");
            return ExitCode::FAILURE;
        }
        if !args.check_origins.is_empty() {
            println!(
                "Certificate matched {} configured origin(s).",
                args.check_origins.len()
            );
        }
        println!("Route configuration, TLS key pair and certificate dates checked successfully.");
        return ExitCode::SUCCESS;
    }

    init_tracing(args.log_format);

    let mut tls_cfg = ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .expect("validated cert pair");
    tls_cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    let acceptor = TlsAcceptor::from(Arc::new(tls_cfg));

    let bind_addr = if let Some(port) = args.listen.strip_prefix(':') {
        format!("0.0.0.0:{port}")
    } else {
        args.listen.clone()
    };
    let Ok(listener) = TcpListener::bind(&bind_addr).await else {
        error!(bind_addr = %bind_addr, "cannot listen on configured address");
        return ExitCode::FAILURE;
    };
    info!(
        bind_addr = %bind_addr,
        max_conns = args.max_conns,
        offer_ttl_secs = args.offer_ttl_secs,
        request_ttl_secs = args.request_ttl_secs,
        "norvel-relay listening"
    );

    let slots = broker.slots();
    let active_conns = Arc::new(AtomicUsize::new(0));
    let drained_notify = Arc::new(Notify::new());
    let shutdown = wait_shutdown_signal();
    tokio::pin!(shutdown);

    loop {
        tokio::select! {
            _ = &mut shutdown => {
                info!("shutdown signal received, draining relay connections");
                break;
            }
            permit_res = slots.clone().acquire_owned() => {
                let Ok(permit) = permit_res else {
                    break;
                };
                tokio::select! {
                    _ = &mut shutdown => {
                        drop(permit);
                        info!("shutdown signal received, draining relay connections");
                        break;
                    }
                    accept_res = listener.accept() => {
                        let Ok((tcp, _)) = accept_res else {
                            drop(permit);
                            continue;
                        };
                        let acceptor = acceptor.clone();
                        let broker = broker.clone();
                        let active = active_conns.clone();
                        let notify = drained_notify.clone();
                        active.fetch_add(1, Ordering::AcqRel);
                        tokio::spawn(async move {
                            struct Guard(Arc<AtomicUsize>, Arc<Notify>);
                            impl Drop for Guard {
                                fn drop(&mut self) {
                                    if self.0.fetch_sub(1, Ordering::AcqRel) == 1 {
                                        self.1.notify_waiters();
                                    }
                                }
                            }
                            let _guard = Guard(active, notify);
                            let _permit = permit;
                            let Ok(tls) = acceptor.accept(tcp).await else {
                                return;
                            };
                            broker.handle_tls_connection(tls).await;
                        });
                    }
                }
            }
        }
    }

    if active_conns.load(Ordering::Acquire) > 0 {
        let _ = tokio::time::timeout(Duration::from_secs(15), async {
            while active_conns.load(Ordering::Acquire) > 0 {
                drained_notify.notified().await;
            }
        })
        .await;
    }
    info!("norvel-relay stopped");
    ExitCode::SUCCESS
}
