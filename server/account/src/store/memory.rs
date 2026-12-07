use crate::auth::{PasswordCheck, hash_password, random_token, verify_password};
use crate::store::{
    AccountStore, CONFIRMATION_TTL_MS, CreateUserError, DeviceRecord, ImportBundle, ImportStats,
    InitSyncVaultError, MemoryAccessRecord, PRESENCE_TTL_MS, QuotaStatus, ReviewListenerRecord,
    SESSION_TOUCH_INTERVAL_MS, SessionRecord, SyncAppliedItem, SyncConflictItem, SyncPullOutcome,
    SyncPushItem, SyncPushOutcome, SyncRecord, SyncVaultMeta, UserRecord, now_ms, utc_day_start_ms,
    utc_month_start_ms,
};
use async_trait::async_trait;
use std::collections::HashMap;
use std::sync::Mutex;
use uuid::Uuid;

struct QuotaOverride {
    tier: String,
    daily_request_limit: i32,
    monthly_token_limit: i64,
}

struct UsageEvent {
    user_id: i64,
    input_tokens: i32,
    output_tokens: i32,
    created_at: i64,
}

#[derive(Default)]
struct Inner {
    next_user_id: i64,
    next_listener_id: i64,
    users: HashMap<i64, UserRecord>,
    sessions: HashMap<String, SessionRecord>,
    devices: HashMap<String, DeviceRecord>,
    memory_access: HashMap<String, MemoryAccessRecord>,
    review_listeners: HashMap<i64, (String, String)>, // id -> (device_id, digest)
    user_quotas: HashMap<i64, QuotaOverride>,
    ai_usage_events: Vec<UsageEvent>,
    sync_vaults: HashMap<i64, SyncVaultMeta>,
    sync_records: HashMap<(i64, String, String), SyncRecord>,
}

pub struct MemoryStore {
    inner: Mutex<Inner>,
}

impl Default for MemoryStore {
    fn default() -> Self {
        Self::new()
    }
}

impl MemoryStore {
    pub fn new() -> Self {
        Self {
            inner: Mutex::new(Inner {
                next_user_id: 1,
                next_listener_id: 1,
                ..Inner::default()
            }),
        }
    }

    pub fn test_age_device_presence(&self, device_id: &str, last_seen_ms: i64, clear_wake_at: bool) {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if let Some(dev) = inner.devices.get_mut(device_id) {
            dev.last_seen_ms = Some(last_seen_ms);
            if clear_wake_at {
                dev.push_wake_at_ms = None;
            }
        }
    }
}

fn find_memory_access_locked(
    inner: &Inner,
    access_id: &str,
    user_id: i64,
    now: i64,
) -> Option<MemoryAccessRecord> {
    let ma = inner.memory_access.get(access_id)?;
    let dev = inner.devices.get(&ma.device_id)?;
    let sess = inner.sessions.get(&ma.client_session_key)?;
    let user = inner.users.get(&sess.user_id)?;
    if dev.owner_id != user_id
        || dev.presence.as_deref() != Some(ma.lease.as_str())
        || dev.last_seen_ms.is_none_or(|s| s <= now - PRESENCE_TTL_MS)
        || sess.expires_at_ms <= now
        || sess.auth_hash != user.auth_hash
        || !user.is_active
    {
        return None;
    }
    let mut out = ma.clone();
    out.device_memory_key = dev.memory_key.clone();
    Some(out)
}

#[async_trait]
impl AccountStore for MemoryStore {
    async fn ping(&self) -> Result<(), String> {
        Ok(())
    }

    async fn purge_expired_sessions(&self) -> Result<u64, String> {
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let before = inner.sessions.len();
        inner.sessions.retain(|_, s| s.expires_at_ms > now);
        Ok((before - inner.sessions.len()) as u64)
    }

    async fn create_user(&self, username: &str, password_hash: &str) -> Result<UserRecord, CreateUserError> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if inner
            .users
            .values()
            .any(|u| u.username.eq_ignore_ascii_case(username))
        {
            return Err(CreateUserError::UsernameTaken);
        }
        let id = inner.next_user_id;
        inner.next_user_id += 1;
        let user = UserRecord {
            id,
            username: username.to_string(),
            password_hash: password_hash.to_string(),
            auth_hash: random_token(),
            is_active: true,
        };
        inner.users.insert(id, user.clone());
        Ok(user)
    }

    async fn user_exists_ci(&self, username: &str) -> Result<bool, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(inner
            .users
            .values()
            .any(|u| u.username.eq_ignore_ascii_case(username)))
    }

    async fn authenticate_user(&self, username: &str, password: &str) -> Result<Option<UserRecord>, String> {
        let found = {
            let inner = self.inner.lock().expect("memory store lock poisoned");
            inner.users.values().find(|u| u.username == username).cloned()
        };
        let Some(mut user) = found else {
            let _ = verify_password(
                password,
                "$argon2id$v=19$m=19456,t=2,p=1$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
            );
            return Ok(None);
        };
        if !user.is_active {
            return Ok(None);
        }
        match verify_password(password, &user.password_hash) {
            PasswordCheck::Valid => Ok(Some(user)),
            PasswordCheck::ValidNeedsUpgrade => {
                if let Ok(new_hash) = hash_password(password) {
                    let mut inner = self.inner.lock().expect("memory store lock poisoned");
                    if let Some(slot) = inner.users.get_mut(&user.id) {
                        slot.password_hash = new_hash.clone();
                    }
                    user.password_hash = new_hash;
                }
                Ok(Some(user))
            }
            PasswordCheck::Invalid => Ok(None),
        }
    }

    async fn get_user_password_hash(&self, user_id: i64) -> Result<Option<String>, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(inner.users.get(&user_id).map(|u| u.password_hash.clone()))
    }

    async fn update_password(&self, user_id: i64, current_session_key: &str, new_hash: &str) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let new_auth = random_token();
        if let Some(u) = inner.users.get_mut(&user_id) {
            u.password_hash = new_hash.to_string();
            u.auth_hash = new_auth.clone();
        }
        if let Some(s) = inner.sessions.get_mut(current_session_key)
            && s.user_id == user_id
        {
            s.auth_hash = new_auth;
        }
        inner
            .sessions
            .retain(|k, s| s.user_id != user_id || k == current_session_key);
        Ok(())
    }

    async fn create_session(&self, user: &UserRecord, ttl_secs: i64) -> Result<SessionRecord, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let now = now_ms();
        let sess = SessionRecord {
            session_key: random_token(),
            user_id: user.id,
            username: user.username.clone(),
            auth_hash: user.auth_hash.clone(),
            device_presence: None,
            expires_at_ms: now + ttl_secs.saturating_mul(1000),
            touched_at_ms: now,
        };
        inner.sessions.insert(sess.session_key.clone(), sess.clone());
        Ok(sess)
    }

    async fn get_session(&self, session_key: &str, ttl_secs: i64) -> Result<Option<SessionRecord>, String> {
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(sess) = inner.sessions.get(session_key).cloned() else {
            return Ok(None);
        };
        let Some(user) = inner.users.get(&sess.user_id).cloned() else {
            inner.sessions.remove(session_key);
            return Ok(None);
        };
        if !user.is_active || sess.expires_at_ms <= now || user.auth_hash != sess.auth_hash {
            inner.sessions.remove(session_key);
            return Ok(None);
        }
        let mut out = SessionRecord {
            session_key: sess.session_key,
            user_id: sess.user_id,
            username: user.username,
            auth_hash: user.auth_hash,
            device_presence: sess.device_presence,
            expires_at_ms: sess.expires_at_ms,
            touched_at_ms: sess.touched_at_ms,
        };
        if now - out.touched_at_ms >= SESSION_TOUCH_INTERVAL_MS {
            out.expires_at_ms = now + ttl_secs.saturating_mul(1000);
            out.touched_at_ms = now;
            if let Some(slot) = inner.sessions.get_mut(session_key) {
                slot.expires_at_ms = out.expires_at_ms;
                slot.touched_at_ms = out.touched_at_ms;
            }
        }
        Ok(Some(out))
    }

    async fn end_session(&self, session_key: Option<&str>) -> Result<(), String> {
        let Some(key) = session_key else {
            return Ok(());
        };
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if let Some(sess) = inner.sessions.remove(key)
            && let Some(lease) = sess.device_presence
        {
            for dev in inner.devices.values_mut() {
                if dev.owner_id == sess.user_id && dev.presence.as_deref() == Some(lease.as_str()) {
                    dev.presence = None;
                    dev.memory_key.clear();
                    dev.confirmation_id = None;
                    dev.requested_at_ms = None;
                    dev.confirmed_at_ms = None;
                    dev.push_provider.clear();
                    dev.push_token.clear();
                    dev.push_wake_at_ms = None;
                }
            }
        }
        inner.memory_access.retain(|_, ma| ma.client_session_key != key);
        Ok(())
    }

    async fn current_device(&self, session: &SessionRecord) -> Result<Option<DeviceRecord>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(None);
        };
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(inner
            .devices
            .values()
            .find(|d| d.owner_id == session.user_id && d.presence.as_deref() == Some(lease))
            .cloned())
    }

    async fn register_device(
        &self,
        session: &SessionRecord,
        installation: Uuid,
        name: &str,
    ) -> Result<Result<(DeviceRecord, Option<String>), &'static str>, String> {
        let inst_str = installation.hyphenated().to_string();
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");

        if let Some(lease) = session.device_presence.as_deref() {
            if let Some(dev) = inner.devices.values_mut().find(|d| {
                d.owner_id == session.user_id
                    && d.presence.as_deref() == Some(lease)
                    && d.installation == inst_str
            }) {
                dev.last_seen_ms = Some(now);
                return Ok(Ok((dev.clone(), None)));
            }
            let has_other = inner
                .devices
                .values()
                .any(|d| d.owner_id == session.user_id && d.presence.as_deref() == Some(lease));
            return Ok(Err(if has_other {
                "DEVICE_SESSION_CONFLICT"
            } else {
                "DEVICE_SESSION_REQUIRED"
            }));
        }

        let new_lease = Uuid::new_v4().hyphenated().to_string();
        let existing_id = inner
            .devices
            .values()
            .find(|d| d.owner_id == session.user_id && d.installation == inst_str)
            .map(|d| d.id.clone());

        let dev = if let Some(id) = existing_id {
            let slot = inner.devices.get_mut(&id).expect("device missing");
            slot.presence = Some(new_lease.clone());
            slot.last_seen_ms = Some(now);
            slot.memory_key.clear();
            slot.confirmation_id = None;
            slot.requested_at_ms = None;
            slot.confirmed_at_ms = None;
            slot.clone()
        } else {
            let id = Uuid::new_v4().hyphenated().to_string();
            let rec = DeviceRecord {
                id: id.clone(),
                owner_id: session.user_id,
                installation: inst_str,
                name: name.to_string(),
                presence: Some(new_lease.clone()),
                memory_key: String::new(),
                last_seen_ms: Some(now),
                confirmation_id: None,
                requested_at_ms: None,
                confirmed_at_ms: None,
                push_provider: String::new(),
                push_token: String::new(),
                push_wake_at_ms: None,
            };
            inner.devices.insert(id, rec.clone());
            rec
        };

        if let Some(sess) = inner.sessions.get_mut(&session.session_key) {
            sess.device_presence = Some(new_lease.clone());
        }
        Ok(Ok((dev, Some(new_lease))))
    }

    async fn heartbeat_presence(&self, session: &SessionRecord) -> Result<Option<(DeviceRecord, Option<String>)>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(None);
        };
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner
            .devices
            .values_mut()
            .find(|d| d.owner_id == session.user_id && d.presence.as_deref() == Some(lease))
        else {
            return Ok(None);
        };
        dev.last_seen_ms = Some(now);
        let challenge = match (dev.requested_at_ms, &dev.confirmed_at_ms, &dev.confirmation_id) {
            (Some(req_at), None, Some(cid)) if req_at > now - CONFIRMATION_TTL_MS => Some(cid.clone()),
            _ => None,
        };
        Ok(Some((dev.clone(), challenge)))
    }

    async fn confirm_presence(&self, session: &SessionRecord, challenge: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner
            .devices
            .values_mut()
            .find(|d| d.owner_id == session.user_id && d.presence.as_deref() == Some(lease))
        else {
            return Ok(false);
        };
        if dev.confirmation_id.as_deref() == Some(challenge)
            && dev.requested_at_ms.is_some_and(|r| r > now - CONFIRMATION_TTL_MS)
            && dev.confirmed_at_ms.is_none()
        {
            dev.confirmed_at_ms = Some(now);
            dev.last_seen_ms = Some(now);
        }
        Ok(true)
    }

    async fn rename_device(&self, session: &SessionRecord, name: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner
            .devices
            .values_mut()
            .find(|d| d.owner_id == session.user_id && d.presence.as_deref() == Some(lease))
        else {
            return Ok(false);
        };
        dev.name = name.to_string();
        Ok(true)
    }

    async fn list_user_devices(&self, user_id: i64) -> Result<Vec<DeviceRecord>, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        let mut out: Vec<_> = inner
            .devices
            .values()
            .filter(|d| d.owner_id == user_id)
            .cloned()
            .collect();
        out.sort_by(|a, b| a.name.cmp(&b.name).then_with(|| a.id.cmp(&b.id)));
        Ok(out)
    }

    async fn get_user_device(&self, user_id: i64, device_id: &str) -> Result<Option<DeviceRecord>, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(inner
            .devices
            .get(device_id)
            .filter(|d| d.owner_id == user_id)
            .cloned())
    }

    async fn request_device_confirmation(&self, user_id: i64, device_id: &str) -> Result<Option<DeviceRecord>, String> {
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner.devices.get_mut(device_id).filter(|d| d.owner_id == user_id) else {
            return Ok(None);
        };
        if dev.presence.is_some()
            && dev.last_seen_ms.is_some_and(|s| s > now - PRESENCE_TTL_MS)
            && dev.requested_at_ms.is_none_or(|r| r <= now - CONFIRMATION_TTL_MS)
        {
            dev.confirmation_id = Some(Uuid::new_v4().hyphenated().to_string());
            dev.requested_at_ms = Some(now);
            dev.confirmed_at_ms = None;
        }
        Ok(Some(dev.clone()))
    }

    async fn set_push_token(&self, session: &SessionRecord, provider: &str, token: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner
            .devices
            .values_mut()
            .find(|d| d.owner_id == session.user_id && d.presence.as_deref() == Some(lease))
        else {
            return Ok(false);
        };
        if provider.is_empty() && token.is_empty() {
            dev.push_provider.clear();
            dev.push_token.clear();
            dev.push_wake_at_ms = None;
        } else {
            dev.push_provider = provider.to_string();
            dev.push_token = token.to_string();
        }
        Ok(true)
    }

    async fn update_push_wake_at(&self, device_id: &str, at_ms: i64) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if let Some(dev) = inner.devices.get_mut(device_id) {
            dev.push_wake_at_ms = Some(at_ms);
        }
        Ok(())
    }

    async fn clear_push_token_by_id(&self, device_id: &str) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if let Some(dev) = inner.devices.get_mut(device_id) {
            dev.push_provider.clear();
            dev.push_token.clear();
            dev.push_wake_at_ms = None;
        }
        Ok(())
    }

    async fn open_memory_access(
        &self,
        session: &SessionRecord,
        device_id: &str,
    ) -> Result<Result<MemoryAccessRecord, &'static str>, String> {
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner.devices.get(device_id).filter(|d| d.owner_id == session.user_id).cloned() else {
            return Ok(Err("DEVICE_NOT_FOUND"));
        };
        let Some(lease) = dev.presence.as_deref() else {
            return Ok(Err("DEVICE_UNAVAILABLE"));
        };
        if dev.last_seen_ms.is_none_or(|s| s <= now - PRESENCE_TTL_MS) {
            return Ok(Err("DEVICE_UNAVAILABLE"));
        }

        let existing_id = inner
            .memory_access
            .values()
            .find(|ma| {
                ma.device_id == dev.id && ma.lease == lease && ma.client_session_key == session.session_key
            })
            .map(|ma| ma.id.clone());

        let access_id = if let Some(id) = existing_id {
            id
        } else {
            let id = Uuid::new_v4().hyphenated().to_string();
            inner.memory_access.insert(
                id.clone(),
                MemoryAccessRecord {
                    id: id.clone(),
                    device_id: dev.id.clone(),
                    lease: lease.to_string(),
                    client_key: String::new(),
                    client_session_key: session.session_key.clone(),
                    device_memory_key: dev.memory_key.clone(),
                },
            );
            id
        };

        Ok(find_memory_access_locked(&inner, &access_id, session.user_id, now)
            .ok_or("MEMORY_ACCESS_UNAVAILABLE"))
    }

    async fn client_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<Option<MemoryAccessRecord>, String> {
        let now = now_ms();
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(find_memory_access_locked(&inner, access_id, session.user_id, now)
            .filter(|r| r.client_session_key == session.session_key))
    }

    async fn access_exists_for_owner(&self, user_id: i64, access_id: &str) -> Result<bool, String> {
        let now = now_ms();
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(find_memory_access_locked(&inner, access_id, user_id, now).is_some())
    }

    async fn device_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<Option<MemoryAccessRecord>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(None);
        };
        let now = now_ms();
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(find_memory_access_locked(&inner, access_id, session.user_id, now)
            .filter(|r| r.lease == lease))
    }

    async fn bind_device_memory_key(&self, session: &SessionRecord, key: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner.devices.values_mut().find(|d| {
            d.owner_id == session.user_id
                && d.presence.as_deref() == Some(lease)
                && (d.memory_key.is_empty() || d.memory_key == key)
        }) else {
            return Ok(false);
        };
        dev.memory_key = key.to_string();
        Ok(true)
    }

    async fn rotate_foreground_device_key(
        &self,
        session: &SessionRecord,
        previous: &str,
        key: &str,
    ) -> Result<Result<(), &'static str>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(Err("FOREGROUND_KEY_CHANGED"));
        };
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if previous != key
            && let Some(dev_id) = inner
                .devices
                .values_mut()
                .find(|d| {
                    d.owner_id == session.user_id
                        && d.presence.as_deref() == Some(lease)
                        && d.memory_key == previous
                })
                .map(|d| {
                    d.memory_key = key.to_string();
                    d.id.clone()
                })
        {
            inner
                .memory_access
                .retain(|_, ma| !(ma.lease == lease && ma.device_id == dev_id));
            return Ok(Ok(()));
        }
        let already = inner.devices.values().any(|d| {
            d.owner_id == session.user_id
                && d.presence.as_deref() == Some(lease)
                && d.memory_key == key
        });
        Ok(if already { Ok(()) } else { Err("FOREGROUND_KEY_CHANGED") })
    }

    async fn bind_client_memory_key(
        &self,
        session: &SessionRecord,
        access_id: &str,
        key: &str,
    ) -> Result<Result<MemoryAccessRecord, &'static str>, String> {
        let now = now_ms();
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(existing) = find_memory_access_locked(&inner, access_id, session.user_id, now)
            .filter(|r| r.client_session_key == session.session_key)
        else {
            return Ok(Err("MEMORY_ACCESS_UNAVAILABLE"));
        };
        if existing.device_memory_key.is_empty()
            || (!existing.client_key.is_empty() && existing.client_key != key)
        {
            return Ok(Err("MEMORY_KEYS_UNAVAILABLE"));
        }
        if let Some(ma) = inner.memory_access.get_mut(access_id)
            && (ma.client_key.is_empty() || ma.client_key == key)
        {
            ma.client_key = key.to_string();
        }
        Ok(find_memory_access_locked(&inner, access_id, session.user_id, now)
            .filter(|r| r.client_session_key == session.session_key)
            .ok_or("MEMORY_ACCESS_UNAVAILABLE"))
    }

    async fn retire_client_key(&self, session: &SessionRecord, previous: &str) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        inner
            .memory_access
            .retain(|_, ma| !(ma.client_session_key == session.session_key && ma.client_key == previous));
        Ok(())
    }

    async fn release_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<bool, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let can_remove = inner.memory_access.get(access_id).is_some_and(|ma| {
            ma.client_session_key == session.session_key
                && inner
                    .devices
                    .get(&ma.device_id)
                    .is_some_and(|d| d.owner_id == session.user_id)
        });
        if can_remove {
            inner.memory_access.remove(access_id);
        }
        Ok(can_remove)
    }

    async fn subscribe_review_listener(&self, device_id: &str, digest: &str) -> Result<Result<(), &'static str>, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if let Some((_, owner_dev)) = inner
            .review_listeners
            .iter()
            .find(|(_, (_, d))| d == digest)
            .map(|(id, (dev, _))| (*id, dev.clone()))
        {
            return Ok(if owner_dev == device_id { Ok(()) } else { Err("CONFLICT") });
        }
        let id = inner.next_listener_id;
        inner.next_listener_id += 1;
        inner
            .review_listeners
            .insert(id, (device_id.to_string(), digest.to_string()));
        Ok(Ok(()))
    }

    async fn revoke_review_listeners(&self, device_id: &str) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        inner.review_listeners.retain(|_, (dev, _)| dev != device_id);
        Ok(())
    }

    async fn find_review_listener(&self, digest: &str) -> Result<Option<ReviewListenerRecord>, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        let found = inner
            .review_listeners
            .iter()
            .find(|(_, (_, d))| d == digest)
            .and_then(|(id, (dev_id, d))| {
                let dev = inner.devices.get(dev_id)?;
                let user = inner.users.get(&dev.owner_id)?;
                if !user.is_active {
                    return None;
                }
                Some(ReviewListenerRecord {
                    id: *id,
                    device_id: dev_id.clone(),
                    digest: d.clone(),
                    device: dev.clone(),
                })
            });
        Ok(found)
    }

    async fn delete_review_listener(&self, id: i64) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        inner.review_listeners.remove(&id);
        Ok(())
    }

    async fn active_realtime_lease(&self, session: &SessionRecord) -> Result<Option<Uuid>, String> {
        let now = now_ms();
        let Some(dev) = self.current_device(session).await? else {
            return Ok(None);
        };
        if dev.memory_key.is_empty() || dev.last_seen_ms.is_none_or(|s| s <= now - PRESENCE_TTL_MS) {
            return Ok(None);
        }
        Ok(dev.presence.as_deref().and_then(|p| Uuid::parse_str(p).ok()))
    }

    async fn import_bundle(&self, bundle: ImportBundle) -> Result<ImportStats, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let mut stats = ImportStats::default();
        for u in bundle.users {
            if !inner.users.contains_key(&u.id)
                && !inner.users.values().any(|x| x.username.eq_ignore_ascii_case(&u.username))
            {
                inner.next_user_id = inner.next_user_id.max(u.id + 1);
                inner.users.insert(
                    u.id,
                    UserRecord {
                        id: u.id,
                        username: u.username,
                        password_hash: u.password_hash,
                        auth_hash: random_token(),
                        is_active: u.is_active,
                    },
                );
                stats.users_inserted += 1;
            }
        }
        for d in bundle.devices {
            if !inner.devices.contains_key(&d.id) {
                inner.devices.insert(
                    d.id.clone(),
                    DeviceRecord {
                        id: d.id,
                        owner_id: d.owner_id,
                        installation: d.installation,
                        name: d.name,
                        presence: None,
                        memory_key: String::new(),
                        last_seen_ms: None,
                        confirmation_id: None,
                        requested_at_ms: None,
                        confirmed_at_ms: None,
                        push_provider: d.push_provider,
                        push_token: d.push_token,
                        push_wake_at_ms: None,
                    },
                );
                stats.devices_inserted += 1;
            }
        }
        for l in bundle.review_listeners {
            if !inner.review_listeners.contains_key(&l.id)
                && !inner.review_listeners.values().any(|(_, dig)| dig == &l.digest)
            {
                inner.next_listener_id = inner.next_listener_id.max(l.id + 1);
                inner.review_listeners.insert(l.id, (l.device_id, l.digest));
                stats.listeners_inserted += 1;
            }
        }
        Ok(stats)
    }

    async fn delete_device(&self, user_id: i64, device_id: &str) -> Result<bool, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(dev) = inner.devices.get(device_id).filter(|d| d.owner_id == user_id).cloned() else {
            return Ok(false);
        };
        inner.devices.remove(device_id);
        inner.memory_access.retain(|_, ma| ma.device_id != device_id);
        inner.review_listeners.retain(|_, (d_id, _)| d_id != device_id);
        if let Some(lease) = dev.presence {
            for sess in inner.sessions.values_mut() {
                if sess.user_id == user_id && sess.device_presence.as_deref() == Some(lease.as_str()) {
                    sess.device_presence = None;
                }
            }
        }
        Ok(true)
    }

    async fn delete_user(&self, user_id: i64) -> Result<bool, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if inner.users.remove(&user_id).is_none() {
            return Ok(false);
        }
        inner.sessions.retain(|_, s| s.user_id != user_id);
        let removed_devices: Vec<String> = inner
            .devices
            .iter()
            .filter(|(_, d)| d.owner_id == user_id)
            .map(|(id, _)| id.clone())
            .collect();
        for id in &removed_devices {
            inner.devices.remove(id);
        }
        inner
            .memory_access
            .retain(|_, ma| !removed_devices.contains(&ma.device_id));
        inner
            .review_listeners
            .retain(|_, (d_id, _)| !removed_devices.contains(d_id));
        inner.user_quotas.remove(&user_id);
        inner.ai_usage_events.retain(|e| e.user_id != user_id);
        inner.sync_vaults.remove(&user_id);
        inner.sync_records.retain(|(uid, _, _), _| *uid != user_id);
        Ok(true)
    }

    async fn get_quota_status(
        &self,
        user_id: i64,
        default_daily_requests: i32,
        default_monthly_tokens: i64,
    ) -> Result<QuotaStatus, String> {
        let now = now_ms();
        let day_start = utc_day_start_ms(now);
        let month_start = utc_month_start_ms(now);
        let inner = self.inner.lock().expect("memory store lock poisoned");
        let (tier, daily_limit, monthly_limit) = match inner.user_quotas.get(&user_id) {
            Some(q) => (q.tier.clone(), q.daily_request_limit, q.monthly_token_limit),
            None => ("free".to_string(), default_daily_requests, default_monthly_tokens),
        };
        let mut daily_used = 0i64;
        let mut monthly_tokens = 0i64;
        for ev in inner.ai_usage_events.iter().filter(|e| e.user_id == user_id) {
            if ev.created_at >= day_start {
                daily_used += 1;
            }
            if ev.created_at >= month_start {
                monthly_tokens += i64::from(ev.input_tokens) + i64::from(ev.output_tokens);
            }
        }
        Ok(QuotaStatus {
            tier,
            daily_request_limit: daily_limit,
            daily_requests_used: daily_used,
            monthly_token_limit: monthly_limit,
            monthly_tokens_used: monthly_tokens,
        })
    }

    async fn check_quota(
        &self,
        user_id: i64,
        default_daily_requests: i32,
        default_monthly_tokens: i64,
    ) -> Result<Result<QuotaStatus, QuotaStatus>, String> {
        let status = self
            .get_quota_status(user_id, default_daily_requests, default_monthly_tokens)
            .await?;
        if status.daily_requests_used >= i64::from(status.daily_request_limit)
            || status.monthly_tokens_used >= status.monthly_token_limit
        {
            Ok(Err(status))
        } else {
            Ok(Ok(status))
        }
    }

    async fn record_ai_usage(
        &self,
        user_id: i64,
        _provider: &str,
        _model_id: &str,
        input_tokens: i32,
        output_tokens: i32,
        _cached_input_tokens: i32,
    ) -> Result<(), String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if inner.users.contains_key(&user_id) {
            inner.ai_usage_events.push(UsageEvent {
                user_id,
                input_tokens: input_tokens.max(0),
                output_tokens: output_tokens.max(0),
                created_at: now_ms(),
            });
        }
        Ok(())
    }

    async fn get_sync_vault(&self, user_id: i64) -> Result<Option<SyncVaultMeta>, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        Ok(inner.sync_vaults.get(&user_id).cloned())
    }

    async fn init_sync_vault(
        &self,
        user_id: i64,
        kdf_alg: &str,
        kdf_salt: &[u8],
        kdf_params_json: &str,
        key_check: &[u8],
        key_check_nonce: &[u8],
    ) -> Result<SyncVaultMeta, InitSyncVaultError> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        if !inner.users.contains_key(&user_id) {
            return Err(InitSyncVaultError::Other("user not found".to_string()));
        }
        if inner.sync_vaults.contains_key(&user_id) {
            return Err(InitSyncVaultError::AlreadyInitialized);
        }
        let meta = SyncVaultMeta {
            user_id,
            kdf_alg: kdf_alg.to_string(),
            kdf_salt: kdf_salt.to_vec(),
            kdf_params_json: kdf_params_json.to_string(),
            key_check: key_check.to_vec(),
            key_check_nonce: key_check_nonce.to_vec(),
            vault_version: 0,
            updated_at_ms: now_ms(),
        };
        inner.sync_vaults.insert(user_id, meta.clone());
        Ok(meta)
    }

    async fn pull_sync_records(
        &self,
        user_id: i64,
        since_version: i64,
        limit: i64,
    ) -> Result<Option<SyncPullOutcome>, String> {
        let inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(meta) = inner.sync_vaults.get(&user_id) else {
            return Ok(None);
        };
        let mut rows: Vec<SyncRecord> = inner
            .sync_records
            .iter()
            .filter(|((uid, _, _), rec)| *uid == user_id && rec.version > since_version)
            .map(|(_, rec)| rec.clone())
            .collect();
        rows.sort_by_key(|r| r.version);
        let lim = limit.max(1) as usize;
        let has_more = rows.len() > lim;
        rows.truncate(lim);
        Ok(Some(SyncPullOutcome {
            latest_version: meta.vault_version,
            records: rows,
            has_more,
        }))
    }

    async fn push_sync_records(
        &self,
        user_id: i64,
        source_device_id: &str,
        items: Vec<SyncPushItem>,
    ) -> Result<Result<SyncPushOutcome, &'static str>, String> {
        let mut inner = self.inner.lock().expect("memory store lock poisoned");
        let Some(current_meta) = inner.sync_vaults.get(&user_id).cloned() else {
            return Ok(Err("VAULT_NOT_INITIALIZED"));
        };
        let now = now_ms();
        let mut version = current_meta.vault_version;
        let mut applied = Vec::new();
        let mut conflicts = Vec::new();
        let mut pending_upserts = Vec::new();

        for item in items {
            let key = (user_id, item.entity_type.clone(), item.entity_id.clone());
            if let Some(existing) = inner.sync_records.get(&key) {
                if existing.version != item.base_version {
                    conflicts.push(SyncConflictItem {
                        entity_type: item.entity_type,
                        entity_id: item.entity_id,
                        server_version: existing.version,
                        server_record: existing.clone(),
                    });
                    continue;
                }
            } else if item.base_version != 0 {
                return Ok(Err("INVALID_BASE_VERSION"));
            }

            version += 1;
            let rec = SyncRecord {
                entity_type: item.entity_type.clone(),
                entity_id: item.entity_id.clone(),
                version,
                deleted: item.deleted,
                ciphertext: item.ciphertext,
                nonce: item.nonce,
                source_device_id: source_device_id.to_string(),
                updated_at_ms: now,
            };
            applied.push(SyncAppliedItem {
                entity_type: item.entity_type,
                entity_id: item.entity_id,
                version,
            });
            pending_upserts.push((key, rec));
        }

        for (key, rec) in pending_upserts {
            inner.sync_records.insert(key, rec);
        }
        if let Some(meta) = inner.sync_vaults.get_mut(&user_id) {
            meta.vault_version = version;
            meta.updated_at_ms = now;
        }

        Ok(Ok(SyncPushOutcome {
            latest_version: version,
            applied,
            conflicts,
        }))
    }
}
