use axum::Extension;
use hyper::body::Incoming;
use hyper::server::conn::http1::Builder as Http1Builder;
use hyper_util::rt::TokioIo;
use hyper_util::service::TowerToHyperService;
use rustls::ServerConfig;
use norvel_account::auth::{hash_password, is_valid_username, validate_password};
use norvel_account::config::{AccountConfig, LogFormat, TlsMode};
use norvel_account::routes::{PeerAddr, build_router};
use norvel_account::sqlite_import::load_sqlite_bundle;
use norvel_account::state::AppState;
use norvel_account::store::postgres::PostgresStore;
use norvel_account::store::{AccountStore, CreateUserError};
use std::env;
use std::fs::File;
use std::io::{BufReader, Read};
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Duration;
use tokio::net::TcpListener;
use tokio::sync::Notify;
use tokio_rustls::TlsAcceptor;
use tower::ServiceExt;
use tracing::{error, info, warn};
use tracing_subscriber::EnvFilter;

fn init_tracing(format: LogFormat) {
    let filter = EnvFilter::try_from_default_env()
        .unwrap_or_else(|_| EnvFilter::new("norvel_account=info,warn"));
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

fn load_tls_config(cert_path: &Path, key_path: &Path) -> Result<Arc<ServerConfig>, String> {
    let cert_file = File::open(cert_path)
        .map_err(|e| format!("failed to open certificate {}: {e}", cert_path.display()))?;
    let mut cert_reader = BufReader::new(cert_file);
    let certs: Vec<_> = rustls_pemfile::certs(&mut cert_reader)
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| format!("failed to parse certificate {}: {e}", cert_path.display()))?;
    if certs.is_empty() {
        return Err(format!("no certificates found in {}", cert_path.display()));
    }

    let key_file = File::open(key_path)
        .map_err(|e| format!("failed to open private key {}: {e}", key_path.display()))?;
    let mut key_reader = BufReader::new(key_file);
    let key = rustls_pemfile::private_key(&mut key_reader)
        .map_err(|e| format!("failed to parse private key {}: {e}", key_path.display()))?
        .ok_or_else(|| format!("no private key found in {}", key_path.display()))?;

    let mut cfg = ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .map_err(|e| format!("invalid TLS certificate/key pair: {e}"))?;
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(Arc::new(cfg))
}

async fn run_create_account(args: &[String]) -> Result<(), String> {
    let mut username: Option<String> = None;
    let mut password_stdin = false;
    for arg in args {
        match arg.as_str() {
            "--password-stdin" => password_stdin = true,
            other if other.starts_with('-') => {
                return Err(format!("unknown option: {other}"));
            }
            other => {
                if username.is_some() {
                    return Err("expected a single username argument".to_string());
                }
                username = Some(other.to_string());
            }
        }
    }
    let username = username.ok_or_else(|| {
        "usage: norvel-account createaccount <username> [--password-stdin]".to_string()
    })?;
    if !is_valid_username(&username) {
        return Err("Enter a valid username (letters, digits, and @/./+/-/_ up to 150 chars).".to_string());
    }

    let db_url = env::var("DATABASE_URL")
        .ok()
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty())
        .ok_or_else(|| "DATABASE_URL must be set".to_string())?;
    let store = PostgresStore::connect(&db_url, 1, 4).await?;
    if store.user_exists_ci(&username).await? {
        return Err(format!("An account named '{username}' already exists."));
    }

    let password = if password_stdin {
        let mut buf = String::new();
        std::io::stdin()
            .read_to_string(&mut buf)
            .map_err(|e| format!("failed to read password from stdin: {e}"))?;
        let trimmed = buf.trim_end_matches(['\r', '\n']).to_string();
        if trimmed.is_empty() {
            return Err("Password must not be empty.".to_string());
        }
        trimmed
    } else {
        let first = rpassword::prompt_password("Password: ")
            .map_err(|e| format!("failed to read password: {e}"))?;
        let second = rpassword::prompt_password("Password (again): ")
            .map_err(|e| format!("failed to confirm password: {e}"))?;
        if first != second {
            return Err("Passwords do not match.".to_string());
        }
        if first.is_empty() {
            return Err("Password must not be empty.".to_string());
        }
        first
    };

    if let Err(msg) = validate_password(&password, &username) {
        return Err(msg.to_string());
    }
    let hashed = tokio::task::spawn_blocking(move || hash_password(&password))
        .await
        .map_err(|e| e.to_string())??;
    match store.create_user(&username, &hashed).await {
        Ok(_) => {
            println!("Created account {username}");
            Ok(())
        }
        Err(CreateUserError::UsernameTaken) => {
            Err(format!("An account named '{username}' already exists."))
        }
        Err(CreateUserError::Other(e)) => Err(e),
    }
}

async fn run_import_sqlite(args: &[String]) -> Result<(), String> {
    if args.len() != 1 || args[0].starts_with('-') {
        return Err("usage: norvel-account import-sqlite <sqlite_path>".to_string());
    }
    let sqlite_path = PathBuf::from(&args[0]);
    let db_url = env::var("DATABASE_URL")
        .ok()
        .map(|v| v.trim().to_string())
        .filter(|v| !v.is_empty())
        .ok_or_else(|| "DATABASE_URL must be set".to_string())?;

    let bundle = tokio::task::spawn_blocking(move || load_sqlite_bundle(&sqlite_path))
        .await
        .map_err(|e| e.to_string())??;
    let store = PostgresStore::connect(&db_url, 1, 4).await?;
    let stats = store.import_bundle(bundle).await?;
    println!(
        "Imported SQLite data into PostgreSQL: {} users, {} devices, {} review listeners",
        stats.users_inserted, stats.devices_inserted, stats.listeners_inserted
    );
    Ok(())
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

async fn run_server() -> Result<(), String> {
    let config = AccountConfig::from_env()?;
    init_tracing(config.log_format);

    let tls_acceptor = match config.tls_mode {
        TlsMode::Direct => {
            let tls_cfg = load_tls_config(&config.tls_cert, &config.tls_key)?;
            Some(TlsAcceptor::from(tls_cfg))
        }
        TlsMode::Proxy => None,
    };

    let bind_addr = config.bind_addr.clone();
    let grace_secs = config.shutdown_grace_secs;
    let (state, wake_task) = AppState::connect_production(config).await?;

    let purge_store = state.db.clone();
    let purge_task = tokio::spawn(async move {
        let mut interval = tokio::time::interval(Duration::from_secs(600));
        loop {
            interval.tick().await;
            match purge_store.purge_expired_sessions().await {
                Ok(n) if n > 0 => info!(removed = n, "purged expired sessions"),
                Ok(_) => {}
                Err(err) => warn!("failed to purge expired sessions: {err}"),
            }
        }
    });

    let app = build_router(state);
    let listener = TcpListener::bind(&bind_addr)
        .await
        .map_err(|e| format!("failed to bind {bind_addr}: {e}"))?;
    info!(
        bind_addr = %bind_addr,
        tls = tls_acceptor.is_some(),
        "norvel-account listening"
    );

    let active_conns = Arc::new(AtomicUsize::new(0));
    let drained_notify = Arc::new(Notify::new());
    let shutdown = wait_shutdown_signal();
    tokio::pin!(shutdown);

    loop {
        tokio::select! {
            _ = &mut shutdown => {
                info!("shutdown signal received, draining connections");
                break;
            }
            accepted = listener.accept() => {
                let (stream, peer) = match accepted {
                    Ok(v) => v,
                    Err(err) => {
                        error!("accept error: {err}");
                        continue;
                    }
                };
                let app = app.clone().layer(Extension(PeerAddr(peer)));
                let acceptor = tls_acceptor.clone();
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

                    let mapped = app.map_request(|req: axum::http::Request<Incoming>| {
                        req.map(axum::body::Body::new)
                    });
                    let svc = TowerToHyperService::new(mapped);
                    let builder = Http1Builder::new();
                    if let Some(acceptor) = acceptor {
                        let Ok(tls) = acceptor.accept(stream).await else {
                            return;
                        };
                        let io = TokioIo::new(tls);
                        if let Err(err) = builder.serve_connection(io, svc).with_upgrades().await {
                            tracing::debug!("connection from {peer} ended: {err}");
                        }
                    } else {
                        let io = TokioIo::new(stream);
                        if let Err(err) = builder.serve_connection(io, svc).with_upgrades().await {
                            tracing::debug!("connection from {peer} ended: {err}");
                        }
                    }
                });
            }
        }
    }

    wake_task.abort();
    purge_task.abort();
    if active_conns.load(Ordering::Acquire) > 0 {
        let _ = tokio::time::timeout(Duration::from_secs(grace_secs), async {
            while active_conns.load(Ordering::Acquire) > 0 {
                drained_notify.notified().await;
            }
        })
        .await;
    }
    info!("norvel-account stopped");
    Ok(())
}

#[allow(deprecated)]
#[tokio::main]
async fn main() -> ExitCode {
    let _ = rustls::crypto::ring::default_provider().install_default();

    let args: Vec<String> = env::args().collect();
    if let Some(cmd) = args.get(1).map(String::as_str) {
        match cmd {
            "createaccount" => {
                return match run_create_account(&args[2..]).await {
                    Ok(()) => ExitCode::SUCCESS,
                    Err(err) => {
                        eprintln!("{err}");
                        ExitCode::FAILURE
                    }
                };
            }
            "import-sqlite" => {
                return match run_import_sqlite(&args[2..]).await {
                    Ok(()) => ExitCode::SUCCESS,
                    Err(err) => {
                        eprintln!("{err}");
                        ExitCode::FAILURE
                    }
                };
            }
            "serve" => {}
            other => {
                eprintln!(
                    "unknown subcommand '{other}'; expected 'serve', 'createaccount', or 'import-sqlite'"
                );
                return ExitCode::from(2);
            }
        }
    }

    match run_server().await {
        Ok(()) => ExitCode::SUCCESS,
        Err(err) => {
            eprintln!("{err}");
            ExitCode::FAILURE
        }
    }
}
