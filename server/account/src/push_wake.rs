use crate::store::DeviceRecord;
use async_trait::async_trait;
use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use pkcs8::DecodePrivateKey;
use rsa::RsaPrivateKey;
use rsa::pkcs1v15::SigningKey;
use rsa::signature::{SignatureEncoding, Signer};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use sha2::Sha256;
use std::collections::HashMap;
use std::fs;
use std::path::Path;
use std::sync::Mutex;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const FCM_SCOPE: &str = "https://www.googleapis.com/auth/firebase.messaging";
const DEFAULT_TOKEN_URI: &str = "https://oauth2.googleapis.com/token";
pub const WAKE_COOLDOWN_MS: i64 = 15_000;

#[derive(Clone, Debug, Deserialize)]
pub struct FcmServiceAccount {
    pub project_id: String,
    pub client_email: String,
    pub private_key: String,
    #[serde(default)]
    pub token_uri: Option<String>,
}

impl FcmServiceAccount {
    pub fn load(path: &Path) -> Option<Self> {
        let raw = fs::read_to_string(path).ok()?;
        let parsed: Self = serde_json::from_str(&raw).ok()?;
        if parsed.project_id.trim().is_empty()
            || parsed.client_email.trim().is_empty()
            || !parsed.private_key.contains("BEGIN PRIVATE KEY")
        {
            return None;
        }
        Some(parsed)
    }

    pub fn effective_token_uri(&self) -> &str {
        self.token_uri
            .as_deref()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(DEFAULT_TOKEN_URI)
    }
}

#[async_trait]
pub trait PushHttpClient: Send + Sync {
    async fn post(&self, url: &str, body: Vec<u8>, headers: Vec<(String, String)>) -> Result<(u16, Vec<u8>), String>;
}

pub struct ReqwestPushClient {
    client: reqwest::Client,
}

impl Default for ReqwestPushClient {
    fn default() -> Self {
        Self::new()
    }
}

impl ReqwestPushClient {
    pub fn new() -> Self {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(8))
            .build()
            .expect("reqwest client build failed");
        Self { client }
    }
}

#[async_trait]
impl PushHttpClient for ReqwestPushClient {
    async fn post(&self, url: &str, body: Vec<u8>, headers: Vec<(String, String)>) -> Result<(u16, Vec<u8>), String> {
        let mut req = self.client.post(url).body(body);
        for (k, v) in headers {
            req = req.header(k, v);
        }
        let resp = req.send().await.map_err(|e| e.to_string())?;
        let status = resp.status().as_u16();
        let bytes = resp.bytes().await.map_err(|e| e.to_string())?.to_vec();
        Ok((status, bytes))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum WakeOutcome {
    Sent,
    Unregistered,
    Failed,
}

pub struct PushWakeSender {
    http: Box<dyn PushHttpClient>,
    token_cache: Mutex<HashMap<String, (String, u64)>>,
}

impl PushWakeSender {
    pub fn with_client(http: Box<dyn PushHttpClient>) -> Self {
        Self {
            http,
            token_cache: Mutex::new(HashMap::new()),
        }
    }

    pub fn sign_jwt(sa: &FcmServiceAccount, now_secs: u64) -> Result<String, String> {
        let header = URL_SAFE_NO_PAD.encode(r#"{"alg":"RS256","typ":"JWT"}"#.as_bytes());
        #[derive(Serialize)]
        struct Claims<'a> {
            iss: &'a str,
            scope: &'a str,
            aud: &'a str,
            iat: u64,
            exp: u64,
        }
        let claims_json = serde_json::to_vec(&Claims {
            iss: &sa.client_email,
            scope: FCM_SCOPE,
            aud: sa.effective_token_uri(),
            iat: now_secs,
            exp: now_secs + 3600,
        })
        .map_err(|e| e.to_string())?;
        let claims = URL_SAFE_NO_PAD.encode(claims_json);
        let signing_input = format!("{header}.{claims}");
        let private_key = RsaPrivateKey::from_pkcs8_pem(&sa.private_key)
            .map_err(|e| format!("invalid FCM private key: {e}"))?;
        let signing_key = SigningKey::<Sha256>::new(private_key);
        let signature = signing_key.sign(signing_input.as_bytes());
        Ok(format!("{signing_input}.{}", URL_SAFE_NO_PAD.encode(signature.to_bytes())))
    }

    async fn mint_access_token(&self, sa: &FcmServiceAccount, now_secs: u64) -> Result<String, String> {
        let cache_key = format!("{}:{}", sa.project_id, sa.client_email);
        if let Some((token, expires_at)) = self
            .token_cache
            .lock()
            .expect("push token cache lock poisoned")
            .get(&cache_key)
            .cloned()
            && expires_at > now_secs + 300
        {
            return Ok(token);
        }

        let assertion = Self::sign_jwt(sa, now_secs)?;
        let form = format!(
            "grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion={assertion}"
        );
        let (status, raw) = self
            .http
            .post(
                sa.effective_token_uri(),
                form.into_bytes(),
                vec![("Content-Type".to_string(), "application/x-www-form-urlencoded".to_string())],
            )
            .await?;
        if status != 200 {
            return Err(format!("OAuth token exchange failed with status {status}"));
        }
        let parsed: Value = serde_json::from_slice(&raw).map_err(|e| e.to_string())?;
        let token = parsed
            .get("access_token")
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .ok_or_else(|| "Missing access_token".to_string())?
            .to_string();
        let expires_in = parsed
            .get("expires_in")
            .and_then(|v| v.as_u64())
            .unwrap_or(3600)
            .max(60);
        self.token_cache
            .lock()
            .expect("push token cache lock poisoned")
            .insert(cache_key, (token.clone(), now_secs + expires_in));
        Ok(token)
    }

    pub async fn send_fcm_wake(
        &self,
        sa_path: Option<&Path>,
        device: &DeviceRecord,
        now_ms: i64,
    ) -> WakeOutcome {
        let Some(sa_path) = sa_path else {
            return WakeOutcome::Failed;
        };
        let Some(sa) = FcmServiceAccount::load(sa_path) else {
            return WakeOutcome::Failed;
        };
        if device.push_provider != "fcm" || device.push_token.is_empty() {
            return WakeOutcome::Failed;
        }
        let now_secs = (now_ms.max(0) as u64) / 1000;
        let Ok(access_token) = self.mint_access_token(&sa, now_secs).await else {
            return WakeOutcome::Failed;
        };
        let payload = json!({
            "message": {
                "token": device.push_token,
                "data": {
                    "type": "norvel_wake",
                    "device_id": device.id,
                    "requested_at": now_secs.to_string(),
                },
                "android": {
                    "priority": "HIGH",
                    "ttl": "60s",
                }
            }
        });
        let Ok(body) = serde_json::to_vec(&payload) else {
            return WakeOutcome::Failed;
        };
        let url = format!("https://fcm.googleapis.com/v1/projects/{}/messages:send", sa.project_id);
        let headers = vec![
            ("Content-Type".to_string(), "application/json; charset=UTF-8".to_string()),
            ("Authorization".to_string(), format!("Bearer {access_token}")),
        ];
        let Ok((status, raw)) = self.http.post(&url, body, headers).await else {
            return WakeOutcome::Failed;
        };
        if (200..300).contains(&status) {
            return WakeOutcome::Sent;
        }
        if status == 404 {
            return WakeOutcome::Unregistered;
        }
        if status == 400 {
            let text = String::from_utf8_lossy(&raw);
            if text.contains("UNREGISTERED") || text.contains("INVALID_ARGUMENT") {
                return WakeOutcome::Unregistered;
            }
        }
        WakeOutcome::Failed
    }
}

pub fn valid_push_token(value: &str) -> bool {
    (16..=512).contains(&value.len()) && value.bytes().all(|b| (33..=126).contains(&b))
}

pub fn now_unix_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}
