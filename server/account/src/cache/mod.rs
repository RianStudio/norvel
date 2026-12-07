pub mod memory;
pub mod redis;

use crate::store::{AccountStore, SessionRecord};
use async_trait::async_trait;
use std::time::Duration;
use uuid::Uuid;

pub const EXCHANGE_TTL: Duration = Duration::from_secs(90);
pub const NOTICE_PENDING_TTL: Duration = Duration::from_secs(36);
pub const NOTICE_SIGNAL_TTL: Duration = Duration::from_secs(8);
pub const MAX_EXCHANGE_ENTRIES: usize = 128;
pub const REQUEST_LIMIT: usize = 512 * 1024 + 48;
pub const RESPONSE_LIMIT: usize = 512 * 1024;
pub const PROGRESS_LIMIT: usize = 8192 + 48;
pub const MIN_ENVELOPE_BYTES: usize = 49;
pub const MAX_SEQUENCE: usize = 256;

#[derive(Clone, Debug)]
pub struct ExchangeEntry {
    pub request: Vec<u8>,
    pub final_response: Option<Vec<u8>>,
    pub streaming: bool,
    pub sequence: usize,
    pub prefix: Option<Vec<u8>>,
    pub reply_route: Option<Uuid>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ClientPostOutcome {
    Accepted { reply_wake: bool, wake_lease: bool },
    Conflict,
    DeviceBusy,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProgressOutcome {
    Ok(Option<Uuid>),
    Missing,
    Conflict,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DevicePostOutcome {
    Ok(Option<Uuid>),
    Missing,
    Conflict,
}

#[async_trait]
pub trait RateLimiterBackend: Send + Sync {
    async fn exceeds(&self, key: &str, limit: usize, window_secs: u64) -> bool;
}

#[async_trait]
pub trait ExchangeBackend: Send + Sync {
    async fn get_exchange(&self, access_id: &str, exchange_id: &str) -> Option<ExchangeEntry>;

    #[allow(clippy::too_many_arguments)]
    async fn post_client_request(
        &self,
        store: &dyn AccountStore,
        user_id: i64,
        lease: &str,
        access_id: &str,
        exchange_id: &str,
        packet: Vec<u8>,
        streaming: bool,
        notify: bool,
    ) -> ClientPostOutcome;

    async fn poll_inbox(
        &self,
        store: &dyn AccountStore,
        session: &SessionRecord,
        lease: &str,
    ) -> Option<(String, String)>;

    async fn post_device_progress(
        &self,
        lease: &str,
        access_id: &str,
        exchange_id: &str,
        number: usize,
        packet: Vec<u8>,
    ) -> ProgressOutcome;

    async fn post_device_response(
        &self,
        lease: &str,
        access_id: &str,
        exchange_id: &str,
        packet: Vec<u8>,
    ) -> DevicePostOutcome;
}

#[async_trait]
pub trait ReviewSignalBackend: Send + Sync {
    async fn get_or_create_challenge(&self, device_id: &str, lease: &str) -> String;
    async fn pending_for_device(&self, device_id: &str, lease: Option<&str>) -> Option<String>;
    async fn confirm_challenge(
        &self,
        device_id: &str,
        lease: &str,
        challenge: &str,
        signal: &str,
    ) -> bool;
    async fn read_signal(&self, device_id: &str, lease: &str, challenge: &str) -> Option<String>;
}

#[async_trait]
pub trait WakeBus: Send + Sync {
    async fn publish(&self, route: Uuid);
    async fn ping(&self) -> Result<(), String>;
}
