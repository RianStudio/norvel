pub mod memory;
pub mod postgres;

use async_trait::async_trait;
use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use chrono::{Datelike, NaiveDate, TimeZone, Utc};
use uuid::Uuid;

pub const PRESENCE_TTL_MS: i64 = 60_000;
pub const CONFIRMATION_TTL_MS: i64 = 45_000;
pub const SESSION_TOUCH_INTERVAL_MS: i64 = 900_000; // 15 min throttle for session sliding expiry writes

#[derive(Debug, Clone)]
pub struct UserRecord {
    pub id: i64,
    pub username: String,
    pub password_hash: String,
    pub auth_hash: String,
    pub is_active: bool,
}

#[derive(Debug, Clone)]
pub struct SessionRecord {
    pub session_key: String,
    pub user_id: i64,
    pub username: String,
    pub auth_hash: String,
    pub device_presence: Option<String>,
    pub expires_at_ms: i64,
    pub touched_at_ms: i64,
}

#[derive(Debug, Clone)]
pub struct DeviceRecord {
    pub id: String,
    pub owner_id: i64,
    pub installation: String,
    pub name: String,
    pub presence: Option<String>,
    pub memory_key: String,
    pub last_seen_ms: Option<i64>,
    pub confirmation_id: Option<String>,
    pub requested_at_ms: Option<i64>,
    pub confirmed_at_ms: Option<i64>,
    pub push_provider: String,
    pub push_token: String,
    pub push_wake_at_ms: Option<i64>,
}

#[derive(Debug, Clone)]
pub struct MemoryAccessRecord {
    pub id: String,
    pub device_id: String,
    pub lease: String,
    pub client_key: String,
    pub client_session_key: String,
    pub device_memory_key: String,
}

#[derive(Debug, Clone)]
pub struct ReviewListenerRecord {
    pub id: i64,
    pub device_id: String,
    pub digest: String,
    pub device: DeviceRecord,
}

#[derive(Debug, Clone)]
pub enum CreateUserError {
    UsernameTaken,
    Other(String),
}

#[derive(Debug, Clone)]
pub struct ImportBundle {
    pub users: Vec<ImportUser>,
    pub devices: Vec<ImportDevice>,
    pub review_listeners: Vec<ImportReviewListener>,
}

#[derive(Debug, Clone)]
pub struct ImportUser {
    pub id: i64,
    pub username: String,
    pub password_hash: String,
    pub is_active: bool,
}

#[derive(Debug, Clone)]
pub struct ImportDevice {
    pub id: String,
    pub owner_id: i64,
    pub installation: String,
    pub name: String,
    pub push_provider: String,
    pub push_token: String,
}

#[derive(Debug, Clone)]
pub struct ImportReviewListener {
    pub id: i64,
    pub device_id: String,
    pub digest: String,
}

#[derive(Debug, Clone, Default)]
pub struct ImportStats {
    pub users_inserted: u64,
    pub devices_inserted: u64,
    pub listeners_inserted: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QuotaStatus {
    pub tier: String,
    pub daily_request_limit: i32,
    pub daily_requests_used: i64,
    pub monthly_token_limit: i64,
    pub monthly_tokens_used: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncVaultMeta {
    pub user_id: i64,
    pub kdf_alg: String,
    pub kdf_salt: Vec<u8>,
    pub kdf_params_json: String,
    pub key_check: Vec<u8>,
    pub key_check_nonce: Vec<u8>,
    pub vault_version: i64,
    pub updated_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncRecord {
    pub entity_type: String,
    pub entity_id: String,
    pub version: i64,
    pub deleted: bool,
    pub ciphertext: Vec<u8>,
    pub nonce: Vec<u8>,
    pub source_device_id: String,
    pub updated_at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncPushItem {
    pub entity_type: String,
    pub entity_id: String,
    pub base_version: i64,
    pub deleted: bool,
    pub ciphertext: Vec<u8>,
    pub nonce: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncAppliedItem {
    pub entity_type: String,
    pub entity_id: String,
    pub version: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncConflictItem {
    pub entity_type: String,
    pub entity_id: String,
    pub server_version: i64,
    pub server_record: SyncRecord,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncPushOutcome {
    pub latest_version: i64,
    pub applied: Vec<SyncAppliedItem>,
    pub conflicts: Vec<SyncConflictItem>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SyncPullOutcome {
    pub latest_version: i64,
    pub records: Vec<SyncRecord>,
    pub has_more: bool,
}

#[derive(Debug, Clone)]
pub enum InitSyncVaultError {
    AlreadyInitialized,
    Other(String),
}

pub fn now_ms() -> i64 {
    Utc::now().timestamp_millis()
}

pub fn utc_day_start_ms(at_ms: i64) -> i64 {
    let dt = chrono::DateTime::<Utc>::from_timestamp_millis(at_ms).unwrap_or_else(Utc::now);
    let date = dt.date_naive();
    Utc.from_utc_datetime(&date.and_hms_opt(0, 0, 0).expect("valid midnight"))
        .timestamp_millis()
}

pub fn utc_month_start_ms(at_ms: i64) -> i64 {
    let dt = chrono::DateTime::<Utc>::from_timestamp_millis(at_ms).unwrap_or_else(Utc::now);
    let date = NaiveDate::from_ymd_opt(dt.year(), dt.month(), 1).expect("valid month start");
    Utc.from_utc_datetime(&date.and_hms_opt(0, 0, 0).expect("valid midnight"))
        .timestamp_millis()
}

pub fn checked_public_key(value: &str) -> Option<&str> {
    if value.len() != 43 {
        return None;
    }
    let decoded = URL_SAFE_NO_PAD.decode(value).ok()?;
    if decoded.len() == 32 && decoded.iter().any(|&b| b != 0) && URL_SAFE_NO_PAD.encode(&decoded) == value {
        Some(value)
    } else {
        None
    }
}

#[async_trait]
pub trait AccountStore: Send + Sync {
    async fn ping(&self) -> Result<(), String>;
    async fn purge_expired_sessions(&self) -> Result<u64, String>;

    async fn create_user(&self, username: &str, password_hash: &str) -> Result<UserRecord, CreateUserError>;
    async fn user_exists_ci(&self, username: &str) -> Result<bool, String>;
    async fn authenticate_user(&self, username: &str, password: &str) -> Result<Option<UserRecord>, String>;
    async fn get_user_password_hash(&self, user_id: i64) -> Result<Option<String>, String>;
    async fn update_password(&self, user_id: i64, current_session_key: &str, new_hash: &str) -> Result<(), String>;

    async fn create_session(&self, user: &UserRecord, ttl_secs: i64) -> Result<SessionRecord, String>;
    async fn get_session(&self, session_key: &str, ttl_secs: i64) -> Result<Option<SessionRecord>, String>;
    async fn end_session(&self, session_key: Option<&str>) -> Result<(), String>;

    async fn current_device(&self, session: &SessionRecord) -> Result<Option<DeviceRecord>, String>;
    async fn register_device(
        &self,
        session: &SessionRecord,
        installation: Uuid,
        name: &str,
    ) -> Result<Result<(DeviceRecord, Option<String>), &'static str>, String>;
    async fn heartbeat_presence(&self, session: &SessionRecord) -> Result<Option<(DeviceRecord, Option<String>)>, String>;
    async fn confirm_presence(&self, session: &SessionRecord, challenge: &str) -> Result<bool, String>;
    async fn rename_device(&self, session: &SessionRecord, name: &str) -> Result<bool, String>;
    async fn list_user_devices(&self, user_id: i64) -> Result<Vec<DeviceRecord>, String>;
    async fn get_user_device(&self, user_id: i64, device_id: &str) -> Result<Option<DeviceRecord>, String>;
    async fn request_device_confirmation(&self, user_id: i64, device_id: &str) -> Result<Option<DeviceRecord>, String>;

    async fn set_push_token(&self, session: &SessionRecord, provider: &str, token: &str) -> Result<bool, String>;
    async fn update_push_wake_at(&self, device_id: &str, at_ms: i64) -> Result<(), String>;
    async fn clear_push_token_by_id(&self, device_id: &str) -> Result<(), String>;

    async fn open_memory_access(
        &self,
        session: &SessionRecord,
        device_id: &str,
    ) -> Result<Result<MemoryAccessRecord, &'static str>, String>;
    async fn client_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<Option<MemoryAccessRecord>, String>;
    async fn access_exists_for_owner(&self, user_id: i64, access_id: &str) -> Result<bool, String>;
    async fn device_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<Option<MemoryAccessRecord>, String>;

    async fn bind_device_memory_key(&self, session: &SessionRecord, key: &str) -> Result<bool, String>;
    async fn rotate_foreground_device_key(
        &self,
        session: &SessionRecord,
        previous: &str,
        key: &str,
    ) -> Result<Result<(), &'static str>, String>;
    async fn bind_client_memory_key(
        &self,
        session: &SessionRecord,
        access_id: &str,
        key: &str,
    ) -> Result<Result<MemoryAccessRecord, &'static str>, String>;
    async fn retire_client_key(&self, session: &SessionRecord, previous: &str) -> Result<(), String>;
    async fn release_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<bool, String>;

    async fn subscribe_review_listener(&self, device_id: &str, digest: &str) -> Result<Result<(), &'static str>, String>;
    async fn revoke_review_listeners(&self, device_id: &str) -> Result<(), String>;
    async fn find_review_listener(&self, digest: &str) -> Result<Option<ReviewListenerRecord>, String>;
    async fn delete_review_listener(&self, id: i64) -> Result<(), String>;

    async fn active_realtime_lease(&self, session: &SessionRecord) -> Result<Option<Uuid>, String>;
    async fn import_bundle(&self, bundle: ImportBundle) -> Result<ImportStats, String>;

    async fn delete_device(&self, user_id: i64, device_id: &str) -> Result<bool, String>;
    async fn delete_user(&self, user_id: i64) -> Result<bool, String>;
    async fn get_quota_status(
        &self,
        user_id: i64,
        default_daily_requests: i32,
        default_monthly_tokens: i64,
    ) -> Result<QuotaStatus, String>;
    async fn check_quota(
        &self,
        user_id: i64,
        default_daily_requests: i32,
        default_monthly_tokens: i64,
    ) -> Result<Result<QuotaStatus, QuotaStatus>, String>;
    async fn record_ai_usage(
        &self,
        user_id: i64,
        provider: &str,
        model_id: &str,
        input_tokens: i32,
        output_tokens: i32,
        cached_input_tokens: i32,
    ) -> Result<(), String>;

    async fn get_sync_vault(&self, user_id: i64) -> Result<Option<SyncVaultMeta>, String>;
    async fn init_sync_vault(
        &self,
        user_id: i64,
        kdf_alg: &str,
        kdf_salt: &[u8],
        kdf_params_json: &str,
        key_check: &[u8],
        key_check_nonce: &[u8],
    ) -> Result<SyncVaultMeta, InitSyncVaultError>;
    async fn pull_sync_records(
        &self,
        user_id: i64,
        since_version: i64,
        limit: i64,
    ) -> Result<Option<SyncPullOutcome>, String>;
    async fn push_sync_records(
        &self,
        user_id: i64,
        source_device_id: &str,
        items: Vec<SyncPushItem>,
    ) -> Result<Result<SyncPushOutcome, &'static str>, String>;
}
