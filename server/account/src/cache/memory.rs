use crate::cache::{
    ClientPostOutcome, DevicePostOutcome, EXCHANGE_TTL, ExchangeBackend, ExchangeEntry,
    MAX_EXCHANGE_ENTRIES, NOTICE_PENDING_TTL, NOTICE_SIGNAL_TTL, ProgressOutcome,
    RateLimiterBackend, ReviewSignalBackend, WakeBus,
};
use crate::realtime::RealtimeHub;
use crate::store::{AccountStore, SessionRecord};
use async_trait::async_trait;
use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};
use uuid::Uuid;

#[derive(Default)]
pub struct MemoryRateLimiter {
    buckets: Mutex<HashMap<String, Vec<Instant>>>,
}

impl MemoryRateLimiter {
    pub fn new() -> Self {
        Self::default()
    }
}

#[async_trait]
impl RateLimiterBackend for MemoryRateLimiter {
    async fn exceeds(&self, key: &str, limit: usize, window_secs: u64) -> bool {
        let now = Instant::now();
        let cutoff = now - Duration::from_secs(window_secs);
        let mut map = self.buckets.lock().expect("rate limiter mutex poisoned");
        let list = map.entry(key.to_string()).or_default();
        list.retain(|ts| *ts > cutoff);
        if list.len() >= limit {
            true
        } else {
            list.push(now);
            false
        }
    }
}

#[derive(Clone, Debug)]
struct StoredExchange {
    entry: ExchangeEntry,
    expires_at: Instant,
}

#[derive(Clone, Debug)]
struct SlotEntry {
    access_id: String,
    exchange_id: String,
    expires_at: Instant,
}

#[derive(Default)]
struct ExchangeInner {
    exchanges: HashMap<String, StoredExchange>,
    order: Vec<(String, Instant)>,
    slots: HashMap<String, SlotEntry>,
}

#[derive(Default)]
pub struct MemoryExchangeStore {
    inner: Mutex<ExchangeInner>,
}

impl MemoryExchangeStore {
    pub fn new() -> Self {
        Self::default()
    }

    fn key(access_id: &str, exchange_id: &str) -> String {
        format!("{access_id}:{exchange_id}")
    }

    fn prune_locked(inner: &mut ExchangeInner, now: Instant) {
        inner.exchanges.retain(|_, v| v.expires_at > now);
        inner.slots.retain(|_, v| v.expires_at > now);
        inner.order.retain(|(k, _)| inner.exchanges.contains_key(k));
    }

    fn set_exchange_locked(
        inner: &mut ExchangeInner,
        key: String,
        entry: ExchangeEntry,
        now: Instant,
    ) {
        Self::prune_locked(inner, now);
        while !inner.exchanges.contains_key(&key) && inner.exchanges.len() >= MAX_EXCHANGE_ENTRIES {
            if let Some((oldest_key, _)) = inner.order.first().cloned() {
                inner.order.remove(0);
                inner.exchanges.remove(&oldest_key);
            } else {
                break;
            }
        }
        inner.order.retain(|(k, _)| k != &key);
        let exp = now + EXCHANGE_TTL;
        inner.order.push((key.clone(), exp));
        inner.exchanges.insert(
            key,
            StoredExchange {
                entry,
                expires_at: exp,
            },
        );
    }
}

#[async_trait]
impl ExchangeBackend for MemoryExchangeStore {
    async fn get_exchange(&self, access_id: &str, exchange_id: &str) -> Option<ExchangeEntry> {
        let now = Instant::now();
        let mut inner = self.inner.lock().expect("exchange store lock poisoned");
        Self::prune_locked(&mut inner, now);
        inner
            .exchanges
            .get(&Self::key(access_id, exchange_id))
            .map(|s| s.entry.clone())
    }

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
    ) -> ClientPostOutcome {
        let pending_to_check = {
            let now = Instant::now();
            let key = Self::key(access_id, exchange_id);
            let mut inner = self.inner.lock().expect("exchange store lock poisoned");
            Self::prune_locked(&mut inner, now);

            if let Some(existing) = inner.exchanges.get(&key) {
                if existing.entry.request == packet {
                    return ClientPostOutcome::Accepted {
                        reply_wake: existing.entry.reply_route.is_some(),
                        wake_lease: true,
                    };
                }
                return ClientPostOutcome::Conflict;
            }

            inner.slots.get(lease).and_then(|pending| {
                let pending_key = Self::key(&pending.access_id, &pending.exchange_id);
                if inner.exchanges.contains_key(&pending_key) {
                    Some((pending.access_id.clone(), pending_key))
                } else {
                    None
                }
            })
        };

        let stale_pending_key = if let Some((pending_access, pending_key)) = pending_to_check {
            if store.access_exists_for_owner(user_id, &pending_access).await.unwrap_or(false) {
                return ClientPostOutcome::DeviceBusy;
            }
            Some(pending_key)
        } else {
            None
        };

        let now = Instant::now();
        let key = Self::key(access_id, exchange_id);
        let mut inner = self.inner.lock().expect("exchange store lock poisoned");
        Self::prune_locked(&mut inner, now);
        if let Some(stale) = stale_pending_key {
            inner.exchanges.remove(&stale);
        }
        if let Some(existing) = inner.exchanges.get(&key) {
            if existing.entry.request == packet {
                return ClientPostOutcome::Accepted {
                    reply_wake: existing.entry.reply_route.is_some(),
                    wake_lease: true,
                };
            }
            return ClientPostOutcome::Conflict;
        }
        if let Some(pending) = inner.slots.get(lease) {
            let pending_key = Self::key(&pending.access_id, &pending.exchange_id);
            if inner.exchanges.contains_key(&pending_key) {
                return ClientPostOutcome::DeviceBusy;
            }
        }

        let reply_route = if streaming && notify {
            Some(Uuid::new_v4())
        } else {
            None
        };
        let entry = ExchangeEntry {
            request: packet,
            final_response: None,
            streaming,
            sequence: 0,
            prefix: None,
            reply_route,
        };
        Self::set_exchange_locked(&mut inner, key, entry, now);
        inner.slots.insert(
            lease.to_string(),
            SlotEntry {
                access_id: access_id.to_string(),
                exchange_id: exchange_id.to_string(),
                expires_at: now + EXCHANGE_TTL,
            },
        );
        ClientPostOutcome::Accepted {
            reply_wake: reply_route.is_some(),
            wake_lease: true,
        }
    }

    async fn poll_inbox(
        &self,
        store: &dyn AccountStore,
        session: &SessionRecord,
        lease: &str,
    ) -> Option<(String, String)> {
        let pending = {
            let now = Instant::now();
            let mut inner = self.inner.lock().expect("exchange store lock poisoned");
            Self::prune_locked(&mut inner, now);
            let slot = inner.slots.get(lease)?.clone();
            let pending_key = Self::key(&slot.access_id, &slot.exchange_id);
            if !inner.exchanges.contains_key(&pending_key) {
                inner.slots.remove(lease);
                return None;
            }
            slot
        };

        if store
            .device_memory_access(session, &pending.access_id)
            .await
            .ok()
            .flatten()
            .is_some()
        {
            Some((pending.access_id, pending.exchange_id))
        } else {
            let mut inner = self.inner.lock().expect("exchange store lock poisoned");
            if inner
                .slots
                .get(lease)
                .is_some_and(|s| s.access_id == pending.access_id && s.exchange_id == pending.exchange_id)
            {
                inner.slots.remove(lease);
            }
            None
        }
    }

    async fn post_device_progress(
        &self,
        lease: &str,
        access_id: &str,
        exchange_id: &str,
        number: usize,
        packet: Vec<u8>,
    ) -> ProgressOutcome {
        let now = Instant::now();
        let key = Self::key(access_id, exchange_id);
        let mut inner = self.inner.lock().expect("exchange store lock poisoned");
        Self::prune_locked(&mut inner, now);

        let slot_matches = inner
            .slots
            .get(lease)
            .is_some_and(|s| s.access_id == access_id && s.exchange_id == exchange_id);
        if !slot_matches {
            return ProgressOutcome::Missing;
        }
        let Some(existing) = inner.exchanges.get(&key).map(|s| s.entry.clone()) else {
            return ProgressOutcome::Missing;
        };
        if !existing.streaming || existing.final_response.is_some() {
            return ProgressOutcome::Missing;
        }
        if number == existing.sequence && existing.prefix.as_deref() == Some(packet.as_slice()) {
            return ProgressOutcome::Ok(None);
        }
        if number != existing.sequence + 1 {
            return ProgressOutcome::Conflict;
        }
        let reply_route = existing.reply_route;
        let updated = ExchangeEntry {
            sequence: number,
            prefix: Some(packet),
            ..existing
        };
        Self::set_exchange_locked(&mut inner, key, updated, now);
        if let Some(slot) = inner.slots.get_mut(lease) {
            slot.expires_at = now + EXCHANGE_TTL;
        }
        ProgressOutcome::Ok(reply_route)
    }

    async fn post_device_response(
        &self,
        lease: &str,
        access_id: &str,
        exchange_id: &str,
        packet: Vec<u8>,
    ) -> DevicePostOutcome {
        let now = Instant::now();
        let key = Self::key(access_id, exchange_id);
        let mut inner = self.inner.lock().expect("exchange store lock poisoned");
        Self::prune_locked(&mut inner, now);

        let Some(existing) = inner.exchanges.get(&key).map(|s| s.entry.clone()) else {
            return DevicePostOutcome::Missing;
        };
        if let Some(final_bytes) = existing.final_response.as_deref() {
            return if final_bytes == packet.as_slice() {
                DevicePostOutcome::Ok(None)
            } else {
                DevicePostOutcome::Conflict
            };
        }
        let slot_matches = inner
            .slots
            .get(lease)
            .is_some_and(|s| s.access_id == access_id && s.exchange_id == exchange_id);
        if !slot_matches {
            return DevicePostOutcome::Missing;
        }
        let reply_route = existing.reply_route;
        let updated = ExchangeEntry {
            final_response: Some(packet),
            prefix: None,
            ..existing
        };
        Self::set_exchange_locked(&mut inner, key, updated, now);
        inner.slots.remove(lease);
        DevicePostOutcome::Ok(reply_route)
    }
}

#[derive(Default)]
struct ReviewSignalsInner {
    pending: HashMap<(String, String), (String, Instant)>,
    signals: HashMap<(String, String, String), (String, Instant)>,
}

#[derive(Default)]
pub struct MemoryReviewSignalStore {
    inner: Mutex<ReviewSignalsInner>,
}

impl MemoryReviewSignalStore {
    pub fn new() -> Self {
        Self::default()
    }

    fn prune(inner: &mut ReviewSignalsInner, now: Instant) {
        inner.pending.retain(|_, (_, exp)| *exp > now);
        inner.signals.retain(|_, (_, exp)| *exp > now);
    }
}

#[async_trait]
impl ReviewSignalBackend for MemoryReviewSignalStore {
    async fn get_or_create_challenge(&self, device_id: &str, lease: &str) -> String {
        let now = Instant::now();
        let mut inner = self.inner.lock().expect("review signal lock poisoned");
        Self::prune(&mut inner, now);
        let key = (device_id.to_string(), lease.to_string());
        if let Some((challenge, _)) = inner.pending.get(&key) {
            return challenge.clone();
        }
        let cid = Uuid::new_v4().hyphenated().to_string();
        inner.pending.insert(key, (cid.clone(), now + NOTICE_PENDING_TTL));
        cid
    }

    async fn pending_for_device(&self, device_id: &str, lease: Option<&str>) -> Option<String> {
        let lease = lease?;
        let now = Instant::now();
        let mut inner = self.inner.lock().expect("review signal lock poisoned");
        Self::prune(&mut inner, now);
        inner
            .pending
            .get(&(device_id.to_string(), lease.to_string()))
            .map(|(cid, _)| cid.clone())
    }

    async fn confirm_challenge(
        &self,
        device_id: &str,
        lease: &str,
        challenge: &str,
        signal: &str,
    ) -> bool {
        let now = Instant::now();
        let mut inner = self.inner.lock().expect("review signal lock poisoned");
        Self::prune(&mut inner, now);
        let key = (device_id.to_string(), lease.to_string());
        let matches = inner
            .pending
            .get(&key)
            .is_some_and(|(cur, _)| cur == challenge);
        if !matches {
            return false;
        }
        inner.pending.remove(&key);
        inner.signals.insert(
            (device_id.to_string(), lease.to_string(), challenge.to_string()),
            (signal.to_string(), now + NOTICE_SIGNAL_TTL),
        );
        true
    }

    async fn read_signal(&self, device_id: &str, lease: &str, challenge: &str) -> Option<String> {
        let now = Instant::now();
        let mut inner = self.inner.lock().expect("review signal lock poisoned");
        Self::prune(&mut inner, now);
        inner
            .signals
            .get(&(device_id.to_string(), lease.to_string(), challenge.to_string()))
            .map(|(sig, _)| sig.clone())
    }
}

pub struct LocalWakeBus {
    hub: RealtimeHub,
}

impl LocalWakeBus {
    pub fn new(hub: RealtimeHub) -> Self {
        Self { hub }
    }
}

#[async_trait]
impl WakeBus for LocalWakeBus {
    async fn publish(&self, route: Uuid) {
        self.hub.wake(route);
    }

    async fn ping(&self) -> Result<(), String> {
        Ok(())
    }
}
