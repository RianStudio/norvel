use std::env;
use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum UpstreamProtocol {
    OpenAiCompatible,
    Anthropic,
}

#[derive(Clone)]
pub struct ManagedUpstreamModel {
    pub id: String,
    pub provider: String,
    pub upstream_model: String,
    pub label: String,
    pub supports_images: bool,
    pub protocol: UpstreamProtocol,
    pub endpoint: String,
    pub api_key: String,
}

impl fmt::Debug for ManagedUpstreamModel {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ManagedUpstreamModel")
            .field("id", &self.id)
            .field("provider", &self.provider)
            .field("upstream_model", &self.upstream_model)
            .field("label", &self.label)
            .field("supports_images", &self.supports_images)
            .field("protocol", &self.protocol)
            .field("endpoint", &self.endpoint)
            .field("api_key", &"[REDACTED]")
            .finish()
    }
}

#[derive(Clone, Debug)]
pub struct AiGatewayConfig {
    pub models: Vec<ManagedUpstreamModel>,
    pub default_model: Option<String>,
    pub free_daily_requests: i32,
    pub free_monthly_tokens: i64,
}

impl Default for AiGatewayConfig {
    fn default() -> Self {
        Self {
            models: Vec::new(),
            default_model: None,
            free_daily_requests: 30,
            free_monthly_tokens: 150_000,
        }
    }
}

impl AiGatewayConfig {
    pub fn is_enabled(&self) -> bool {
        !self.models.is_empty()
    }

    pub fn resolved_default_model(&self) -> Option<&ManagedUpstreamModel> {
        if let Some(target) = self.default_model.as_deref()
            && let Some(found) = self.resolve_model(target)
        {
            return Some(found);
        }
        self.models.first()
    }

    pub fn resolve_model(&self, requested: &str) -> Option<&ManagedUpstreamModel> {
        let needle = requested.trim();
        if needle.is_empty() {
            return None;
        }
        if let Some(exact) = self.models.iter().find(|m| m.id == needle) {
            return Some(exact);
        }
        let mut by_upstream = self.models.iter().filter(|m| m.upstream_model == needle);
        let first = by_upstream.next()?;
        if by_upstream.next().is_some() {
            return None;
        }
        Some(first)
    }

    pub fn from_env() -> Self {
        let mut models = Vec::new();
        let specs = [
            (
                "gemini",
                "Google AI Studio",
                "NORVEL_AI_GEMINI_API_KEY",
                "NORVEL_AI_GEMINI_BASE_URL",
                "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
                "NORVEL_AI_GEMINI_MODELS",
                "gemini-2.5-flash,gemini-2.5-pro",
                UpstreamProtocol::OpenAiCompatible,
            ),
            (
                "deepseek",
                "DeepSeek",
                "NORVEL_AI_DEEPSEEK_API_KEY",
                "NORVEL_AI_DEEPSEEK_BASE_URL",
                "https://api.deepseek.com/chat/completions",
                "NORVEL_AI_DEEPSEEK_MODELS",
                "deepseek-chat,deepseek-reasoner",
                UpstreamProtocol::OpenAiCompatible,
            ),
            (
                "anthropic",
                "Anthropic",
                "NORVEL_AI_ANTHROPIC_API_KEY",
                "NORVEL_AI_ANTHROPIC_BASE_URL",
                "https://api.anthropic.com/v1/messages",
                "NORVEL_AI_ANTHROPIC_MODELS",
                "claude-sonnet-4-5",
                UpstreamProtocol::Anthropic,
            ),
            (
                "openai",
                "OpenAI",
                "NORVEL_AI_OPENAI_API_KEY",
                "NORVEL_AI_OPENAI_BASE_URL",
                "https://api.openai.com/v1/chat/completions",
                "NORVEL_AI_OPENAI_MODELS",
                "gpt-4o-mini",
                UpstreamProtocol::OpenAiCompatible,
            ),
        ];

        for (
            provider,
            provider_label,
            key_env,
            url_env,
            default_url,
            models_env,
            default_models,
            protocol,
        ) in specs
        {
            let Ok(api_key) = env::var(key_env).map(|v| v.trim().to_string()) else {
                continue;
            };
            if api_key.is_empty() {
                continue;
            }
            let endpoint = env::var(url_env)
                .ok()
                .map(|v| v.trim().to_string())
                .filter(|v| !v.is_empty())
                .unwrap_or_else(|| default_url.to_string());
            let raw_models = env::var(models_env)
                .ok()
                .map(|v| v.trim().to_string())
                .filter(|v| !v.is_empty())
                .unwrap_or_else(|| default_models.to_string());
            for m in raw_models.split(',').map(str::trim).filter(|s| !s.is_empty()) {
                let id = format!("{provider}/{m}");
                let supports_images = supports_images_for(provider, m);
                models.push(ManagedUpstreamModel {
                    id,
                    provider: provider.to_string(),
                    upstream_model: m.to_string(),
                    label: format!("{provider_label} ({m})"),
                    supports_images,
                    protocol,
                    endpoint: endpoint.clone(),
                    api_key: api_key.clone(),
                });
            }
        }

        let default_model = env::var("NORVEL_AI_DEFAULT_MODEL")
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty());
        let free_daily_requests = env::var("NORVEL_AI_FREE_DAILY_REQUESTS")
            .ok()
            .and_then(|v| v.trim().parse::<i32>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(30);
        let free_monthly_tokens = env::var("NORVEL_AI_FREE_MONTHLY_TOKENS")
            .ok()
            .and_then(|v| v.trim().parse::<i64>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(150_000);

        Self {
            models,
            default_model,
            free_daily_requests,
            free_monthly_tokens,
        }
    }
}

fn supports_images_for(provider: &str, model_id: &str) -> bool {
    let id = model_id.to_ascii_lowercase();
    match provider {
        "gemini" | "anthropic" => true,
        "deepseek" => false,
        "openai" => {
            id.starts_with("gpt-4o")
                || id.starts_with("gpt-4.1")
                || id.starts_with("gpt-4.5")
                || id.starts_with("gpt-5")
                || id.starts_with("o1")
                || id.starts_with("o3")
                || id.starts_with("o4")
        }
        _ => id.contains("vision") || id.contains("vl"),
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TlsMode {
    Direct,
    Proxy,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LogFormat {
    Compact,
    Json,
}

#[derive(Clone)]
pub struct AccountConfig {
    pub secret_key: Vec<u8>,
    pub allowed_hosts: Vec<String>,
    pub database_url: String,
    pub redis_url: String,
    pub db_max_conns: u32,
    pub db_min_conns: u32,
    pub ws_max_conns: usize,
    pub allow_signup: bool,
    pub invite_code: String,
    pub fcm_service_account: Option<PathBuf>,
    pub session_cookie_age_secs: i64,
    pub web_dir: PathBuf,
    pub tls_mode: TlsMode,
    pub tls_cert: PathBuf,
    pub tls_key: PathBuf,
    pub bind_addr: String,
    pub trust_proxy: bool,
    pub log_format: LogFormat,
    pub shutdown_grace_secs: u64,
    pub secure_cookies: bool,
    pub ai_gateway: AiGatewayConfig,
    pub metrics_token: String,
}

impl fmt::Debug for AccountConfig {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("AccountConfig")
            .field("secret_key", &"[REDACTED]")
            .field("allowed_hosts", &self.allowed_hosts)
            .field("db_max_conns", &self.db_max_conns)
            .field("db_min_conns", &self.db_min_conns)
            .field("ws_max_conns", &self.ws_max_conns)
            .field("allow_signup", &self.allow_signup)
            .field("tls_mode", &self.tls_mode)
            .field("bind_addr", &self.bind_addr)
            .field("trust_proxy", &self.trust_proxy)
            .field("log_format", &self.log_format)
            .field("shutdown_grace_secs", &self.shutdown_grace_secs)
            .field("secure_cookies", &self.secure_cookies)
            .field("ai_gateway", &self.ai_gateway)
            .field("metrics_token_set", &!self.metrics_token.is_empty())
            .finish()
    }
}

impl AccountConfig {
    pub fn from_env() -> Result<Self, String> {
        let secret = match env::var("NORVEL_ACCOUNT_SECRET") {
            Ok(val) if !val.trim().is_empty() => val.into_bytes(),
            _ => {
                let path = env::var("NORVEL_ACCOUNT_SECRET_FILE").map_err(|_| {
                    "NORVEL_ACCOUNT_SECRET or NORVEL_ACCOUNT_SECRET_FILE must be set"
                        .to_string()
                })?;
                let content = fs::read_to_string(&path)
                    .map_err(|e| format!("failed to read account secret file {path}: {e}"))?;
                let trimmed = content.trim().to_string();
                if trimmed.is_empty() {
                    return Err("account secret file must not be empty".to_string());
                }
                trimmed.into_bytes()
            }
        };

        let hosts_raw = env::var("NORVEL_ACCOUNT_HOSTS")
            .map_err(|_| "NORVEL_ACCOUNT_HOSTS must be set".to_string())?;
        let allowed_hosts: Vec<String> = hosts_raw
            .split(',')
            .map(|s| s.trim().to_ascii_lowercase())
            .filter(|s| !s.is_empty())
            .collect();
        if allowed_hosts.is_empty() {
            return Err("NORVEL_ACCOUNT_HOSTS must list at least one hostname".to_string());
        }

        let database_url = env::var("DATABASE_URL")
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
            .ok_or_else(|| "DATABASE_URL must be set (postgres://...)".to_string())?;

        let redis_url = env::var("REDIS_URL")
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
            .ok_or_else(|| "REDIS_URL must be set (redis://...)".to_string())?;

        let db_max_conns = env::var("NORVEL_DB_MAX_CONNS")
            .ok()
            .and_then(|v| v.trim().parse::<u32>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(32);

        let db_min_conns = env::var("NORVEL_DB_MIN_CONNS")
            .ok()
            .and_then(|v| v.trim().parse::<u32>().ok())
            .filter(|&v| v <= db_max_conns)
            .unwrap_or(2);

        let ws_max_conns = env::var("NORVEL_WS_MAX_CONNS")
            .ok()
            .and_then(|v| v.trim().parse::<usize>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(4096);

        let allow_signup = env::var("NORVEL_ALLOW_SIGNUP")
            .map(|v| !matches!(v.trim().to_ascii_lowercase().as_str(), "0" | "false" | "no" | "off"))
            .unwrap_or(true);

        let invite_code = env::var("NORVEL_INVITE_CODE")
            .map(|v| v.trim().to_string())
            .unwrap_or_default();

        let fcm_service_account = env::var("NORVEL_FCM_SERVICE_ACCOUNT")
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
            .map(PathBuf::from);

        let session_cookie_age_secs = env::var("NORVEL_SESSION_COOKIE_AGE")
            .ok()
            .and_then(|v| v.trim().parse::<i64>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(365 * 24 * 60 * 60);

        let web_dir = env::var("NORVEL_WEB_DIR")
            .ok()
            .map(PathBuf::from)
            .filter(|p| p.is_dir())
            .unwrap_or_else(discover_web_dir);

        let tls_mode = match env::var("NORVEL_TLS_MODE")
            .ok()
            .as_deref()
            .map(|v| v.trim().to_ascii_lowercase())
            .as_deref()
        {
            Some("proxy") => TlsMode::Proxy,
            _ => TlsMode::Direct,
        };

        let tls_cert = env::var("NORVEL_TLS_CERT")
            .map(PathBuf::from)
            .unwrap_or_else(|_| PathBuf::from("/run/norvel/tls.crt"));
        let tls_key = env::var("NORVEL_TLS_KEY")
            .map(PathBuf::from)
            .unwrap_or_else(|_| PathBuf::from("/run/norvel/tls.key"));
        if tls_mode == TlsMode::Direct {
            if !tls_cert.is_file() {
                return Err(format!("TLS certificate not found at {}", tls_cert.display()));
            }
            if !tls_key.is_file() {
                return Err(format!("TLS private key not found at {}", tls_key.display()));
            }
        }

        let bind_addr = env::var("NORVEL_BIND")
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
            .unwrap_or_else(|| "0.0.0.0:8443".to_string());

        let trust_proxy = matches!(
            env::var("NORVEL_TRUST_PROXY")
                .ok()
                .as_deref()
                .map(|v| v.trim().to_ascii_lowercase())
                .as_deref(),
            Some("1" | "true" | "yes" | "on")
        );

        let log_format = match env::var("NORVEL_LOG_FORMAT")
            .ok()
            .as_deref()
            .map(|v| v.trim().to_ascii_lowercase())
            .as_deref()
        {
            Some("json") => LogFormat::Json,
            _ => LogFormat::Compact,
        };

        let shutdown_grace_secs = env::var("NORVEL_SHUTDOWN_GRACE_SECS")
            .ok()
            .and_then(|v| v.trim().parse::<u64>().ok())
            .filter(|&v| v > 0)
            .unwrap_or(15);

        let secure_cookies = !matches!(
            env::var("NORVEL_INSECURE_DEV").ok().as_deref(),
            Some("1" | "true" | "TRUE")
        );

        let ai_gateway = AiGatewayConfig::from_env();
        let metrics_token = env::var("NORVEL_METRICS_TOKEN")
            .map(|v| v.trim().to_string())
            .unwrap_or_default();

        Ok(Self {
            secret_key: secret,
            allowed_hosts,
            database_url,
            redis_url,
            db_max_conns,
            db_min_conns,
            ws_max_conns,
            allow_signup,
            invite_code,
            fcm_service_account,
            session_cookie_age_secs,
            web_dir,
            tls_mode,
            tls_cert,
            tls_key,
            bind_addr,
            trust_proxy,
            log_format,
            shutdown_grace_secs,
            secure_cookies,
            ai_gateway,
            metrics_token,
        })
    }

    pub fn host_allowed(&self, raw_host: &str) -> bool {
        let host = strip_port(raw_host).to_ascii_lowercase();
        self.allowed_hosts.iter().any(|allowed| allowed == "*" || allowed == &host)
    }
}

pub fn strip_port(host: &str) -> &str {
    let trimmed = host.trim();
    if let Some(rest) = trimmed.strip_prefix('[') {
        if let Some(end) = rest.find(']') {
            return &trimmed[..end + 2];
        }
        return trimmed;
    }
    match trimmed.rsplit_once(':') {
        Some((h, port)) if !port.is_empty() && port.chars().all(|c| c.is_ascii_digit()) => h,
        _ => trimmed,
    }
}

pub fn discover_web_dir() -> PathBuf {
    let candidates = [
        Path::new("/opt/norvel/clients/web"),
        Path::new("clients/web"),
        Path::new("../clients/web"),
        Path::new("../../clients/web"),
    ];
    for candidate in candidates {
        if candidate.is_dir() {
            return candidate.to_path_buf();
        }
    }
    PathBuf::from("/opt/norvel/clients/web")
}
