use crate::cache::{
    ClientPostOutcome, DevicePostOutcome, EXCHANGE_TTL, ExchangeBackend, ExchangeEntry,
    NOTICE_PENDING_TTL, NOTICE_SIGNAL_TTL, ProgressOutcome, RateLimiterBackend,
    ReviewSignalBackend, WakeBus,
};
use crate::realtime::RealtimeHub;
use crate::store::{AccountStore, SessionRecord, now_ms};
use async_trait::async_trait;
use futures_util::StreamExt;
use redis::aio::ConnectionManager;
use redis::{AsyncCommands, Script};
use std::time::Duration;
use tracing::{debug, warn};
use uuid::Uuid;

const WAKE_CHANNEL: &str = "norvel:ws:wake";

const RATE_LIMIT_LUA: &str = r#"
local count = redis.call("INCR", KEYS[1])
if count == 1 then
    redis.call("EXPIRE", KEYS[1], tonumber(ARGV[1]))
end
return count
"#;

const POST_REQUEST_LUA: &str = r#"
local ex_key = KEYS[1]
local slot_key = KEYS[2]
local access_id = ARGV[1]
local exchange_id = ARGV[2]
local packet = ARGV[3]
local streaming = ARGV[4]
local reply_route = ARGV[5]
local ttl = tonumber(ARGV[6])
local evict_slot = ARGV[7]

if redis.call("EXISTS", ex_key) == 1 then
    if redis.call("HGET", ex_key, "request") == packet then
        local existing_route = redis.call("HGET", ex_key, "reply_route") or ""
        return {"ACCEPTED", existing_route}
    end
    return {"CONFLICT"}
end

local cur_slot = redis.call("GET", slot_key)
if cur_slot then
    if evict_slot ~= "" and cur_slot == evict_slot then
        redis.call("DEL", "norvel:ex:" .. cur_slot)
        redis.call("DEL", slot_key)
    else
        local pending_ex_key = "norvel:ex:" .. cur_slot
        if redis.call("EXISTS", pending_ex_key) == 1 then
            local sep = string.find(cur_slot, ":", 1, true)
            local pending_acc = sep and string.sub(cur_slot, 1, sep - 1) or ""
            return {"MAYBE_BUSY", pending_acc, cur_slot}
        end
    end
end

redis.call("HSET", ex_key,
    "request", packet,
    "streaming", streaming,
    "sequence", "0",
    "reply_route", reply_route)
redis.call("EXPIRE", ex_key, ttl)
redis.call("SET", slot_key, access_id .. ":" .. exchange_id, "EX", ttl)
return {"ACCEPTED", reply_route}
"#;

const POST_PROGRESS_LUA: &str = r#"
local ex_key = KEYS[1]
local slot_key = KEYS[2]
local expected_slot = ARGV[1]
local seq_num = tonumber(ARGV[2])
local packet = ARGV[3]
local ttl = tonumber(ARGV[4])

if redis.call("GET", slot_key) ~= expected_slot then
    return {"MISSING"}
end
if redis.call("EXISTS", ex_key) == 0 then
    return {"MISSING"}
end
if redis.call("HGET", ex_key, "streaming") ~= "1" or redis.call("HEXISTS", ex_key, "final_response") == 1 then
    return {"MISSING"}
end

local cur = tonumber(redis.call("HGET", ex_key, "sequence") or "0")
if seq_num == cur and redis.call("HGET", ex_key, "prefix") == packet then
    return {"OK", ""}
end
if seq_num ~= cur + 1 then
    return {"CONFLICT"}
end

redis.call("HSET", ex_key, "sequence", tostring(seq_num), "prefix", packet)
redis.call("EXPIRE", ex_key, ttl)
redis.call("EXPIRE", slot_key, ttl)
local route = redis.call("HGET", ex_key, "reply_route") or ""
return {"OK", route}
"#;

const POST_RESPONSE_LUA: &str = r#"
local ex_key = KEYS[1]
local slot_key = KEYS[2]
local expected_slot = ARGV[1]
local packet = ARGV[2]
local ttl = tonumber(ARGV[3])

if redis.call("EXISTS", ex_key) == 0 then
    return {"MISSING"}
end
if redis.call("HEXISTS", ex_key, "final_response") == 1 then
    if redis.call("HGET", ex_key, "final_response") == packet then
        return {"OK", ""}
    end
    return {"CONFLICT"}
end
if redis.call("GET", slot_key) ~= expected_slot then
    return {"MISSING"}
end

local route = redis.call("HGET", ex_key, "reply_route") or ""
redis.call("HSET", ex_key, "final_response", packet)
redis.call("HDEL", ex_key, "prefix")
redis.call("EXPIRE", ex_key, ttl)
redis.call("DEL", slot_key)
return {"OK", route}
"#;

const CONFIRM_REVIEW_LUA: &str = r#"
local pending_key = KEYS[1]
local sig_key = KEYS[2]
local challenge = ARGV[1]
local signal = ARGV[2]
local ttl = tonumber(ARGV[3])

if redis.call("GET", pending_key) ~= challenge then
    return 0
end
redis.call("DEL", pending_key)
redis.call("SET", sig_key, signal, "EX", ttl)
return 1
"#;

const DEL_IF_EQ_LUA: &str = r#"
if redis.call("GET", KEYS[1]) == ARGV[1] then
    return redis.call("DEL", KEYS[1])
end
return 0
"#;

#[derive(Clone)]
pub struct RedisBackend {
    client: redis::Client,
    conn: ConnectionManager,
}

impl RedisBackend {
    pub async fn connect(redis_url: &str) -> Result<Self, String> {
        let client = redis::Client::open(redis_url)
            .map_err(|e| format!("invalid REDIS_URL: {e}"))?;
        let conn = ConnectionManager::new(client.clone())
            .await
            .map_err(|e| format!("failed to connect Redis: {e}"))?;
        Ok(Self { client, conn })
    }

    pub fn spawn_wake_listener(&self, hub: RealtimeHub) -> tokio::task::JoinHandle<()> {
        let client = self.client.clone();
        tokio::spawn(async move {
            let mut backoff_ms = 250u64;
            loop {
                match client.get_async_pubsub().await {
                    Ok(mut pubsub) => {
                        if let Err(err) = pubsub.subscribe(WAKE_CHANNEL).await {
                            warn!("redis pubsub subscribe error: {err}");
                        } else {
                            backoff_ms = 250;
                            debug!("subscribed to redis channel {WAKE_CHANNEL}");
                            let mut stream = pubsub.on_message();
                            while let Some(msg) = stream.next().await {
                                if let Ok(payload) = msg.get_payload::<String>()
                                    && let Ok(route) = Uuid::parse_str(payload.trim())
                                {
                                    hub.wake(route);
                                }
                            }
                            warn!("redis pubsub stream ended; reconnecting");
                        }
                    }
                    Err(err) => {
                        warn!("redis pubsub connect failed: {err}");
                    }
                }
                tokio::time::sleep(Duration::from_millis(backoff_ms)).await;
                backoff_ms = (backoff_ms * 2).min(5_000);
            }
        })
    }

    fn ex_key(access_id: &str, exchange_id: &str) -> String {
        format!("norvel:ex:{access_id}:{exchange_id}")
    }

    fn slot_key(lease: &str) -> String {
        format!("norvel:slot:{lease}")
    }

    fn review_pending_key(device_id: &str, lease: &str) -> String {
        format!("norvel:rev:pending:{device_id}:{lease}")
    }

    fn review_sig_key(device_id: &str, lease: &str, challenge: &str) -> String {
        format!("norvel:rev:sig:{device_id}:{lease}:{challenge}")
    }
}

#[async_trait]
impl RateLimiterBackend for RedisBackend {
    async fn exceeds(&self, key: &str, limit: usize, window_secs: u64) -> bool {
        let window = window_secs.max(1);
        let bucket = (now_ms().max(0) as u64) / (window * 1000);
        let redis_key = format!("norvel:rl:{key}:{bucket}");
        let mut conn = self.conn.clone();
        let res: redis::RedisResult<i64> = Script::new(RATE_LIMIT_LUA)
            .key(redis_key)
            .arg(window + 5)
            .invoke_async(&mut conn)
            .await;
        match res {
            Ok(count) => (count as usize) > limit,
            Err(err) => {
                warn!("redis rate limit failed (failing open): {err}");
                false
            }
        }
    }
}

#[async_trait]
impl ExchangeBackend for RedisBackend {
    async fn get_exchange(&self, access_id: &str, exchange_id: &str) -> Option<ExchangeEntry> {
        let mut conn = self.conn.clone();
        let map: std::collections::HashMap<String, Vec<u8>> = conn
            .hgetall(Self::ex_key(access_id, exchange_id))
            .await
            .ok()?;
        if map.is_empty() {
            return None;
        }
        let request = map.get("request")?.clone();
        let final_response = map.get("final_response").cloned();
        let streaming = map.get("streaming").is_some_and(|v| v.as_slice() == b"1");
        let sequence = map
            .get("sequence")
            .and_then(|v| std::str::from_utf8(v).ok())
            .and_then(|s| s.parse::<usize>().ok())
            .unwrap_or(0);
        let prefix = map.get("prefix").cloned();
        let reply_route = map
            .get("reply_route")
            .and_then(|v| std::str::from_utf8(v).ok())
            .filter(|s| !s.is_empty())
            .and_then(|s| Uuid::parse_str(s).ok());
        Some(ExchangeEntry {
            request,
            final_response,
            streaming,
            sequence,
            prefix,
            reply_route,
        })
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
        let mut conn = self.conn.clone();
        let ex_key = Self::ex_key(access_id, exchange_id);
        let slot_key = Self::slot_key(lease);
        let ttl = EXCHANGE_TTL.as_secs();
        let streaming_str = if streaming { "1" } else { "0" };
        let route_str = if streaming && notify {
            Uuid::new_v4().hyphenated().to_string()
        } else {
            String::new()
        };

        let mut evict_slot = String::new();
        for attempt in 0..2 {
            let reply: redis::RedisResult<Vec<String>> = Script::new(POST_REQUEST_LUA)
                .key(&ex_key)
                .key(&slot_key)
                .arg(access_id)
                .arg(exchange_id)
                .arg(&packet)
                .arg(streaming_str)
                .arg(&route_str)
                .arg(ttl)
                .arg(&evict_slot)
                .invoke_async(&mut conn)
                .await;

            let Ok(parts) = reply else {
                return ClientPostOutcome::Conflict;
            };
            match parts.first().map(String::as_str) {
                Some("ACCEPTED") => {
                    let has_route = parts.get(1).is_some_and(|s| !s.is_empty());
                    return ClientPostOutcome::Accepted {
                        reply_wake: has_route,
                        wake_lease: true,
                    };
                }
                Some("CONFLICT") => return ClientPostOutcome::Conflict,
                Some("MAYBE_BUSY") if attempt == 0 => {
                    let pending_acc = parts.get(1).map(String::as_str).unwrap_or("");
                    let cur_slot = parts.get(2).cloned().unwrap_or_default();
                    if store.access_exists_for_owner(user_id, pending_acc).await.unwrap_or(false) {
                        return ClientPostOutcome::DeviceBusy;
                    }
                    evict_slot = cur_slot;
                }
                _ => return ClientPostOutcome::DeviceBusy,
            }
        }
        ClientPostOutcome::DeviceBusy
    }

    async fn poll_inbox(
        &self,
        store: &dyn AccountStore,
        session: &SessionRecord,
        lease: &str,
    ) -> Option<(String, String)> {
        let mut conn = self.conn.clone();
        let slot_key = Self::slot_key(lease);
        let val: Option<String> = conn.get(&slot_key).await.ok()?;
        let raw_slot = val?;
        let (access_id, exchange_id) = raw_slot.split_once(':')?;
        let exists: bool = conn
            .exists(Self::ex_key(access_id, exchange_id))
            .await
            .ok()?;
        if exists
            && store
                .device_memory_access(session, access_id)
                .await
                .ok()
                .flatten()
                .is_some()
        {
            Some((access_id.to_string(), exchange_id.to_string()))
        } else {
            let _: redis::RedisResult<i64> = Script::new(DEL_IF_EQ_LUA)
                .key(&slot_key)
                .arg(&raw_slot)
                .invoke_async(&mut conn)
                .await;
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
        let mut conn = self.conn.clone();
        let res: redis::RedisResult<Vec<String>> = Script::new(POST_PROGRESS_LUA)
            .key(Self::ex_key(access_id, exchange_id))
            .key(Self::slot_key(lease))
            .arg(format!("{access_id}:{exchange_id}"))
            .arg(number)
            .arg(packet)
            .arg(EXCHANGE_TTL.as_secs())
            .invoke_async(&mut conn)
            .await;

        let Ok(parts) = res else {
            return ProgressOutcome::Missing;
        };
        match parts.first().map(String::as_str) {
            Some("OK") => {
                let route = parts
                    .get(1)
                    .filter(|s| !s.is_empty())
                    .and_then(|s| Uuid::parse_str(s).ok());
                ProgressOutcome::Ok(route)
            }
            Some("CONFLICT") => ProgressOutcome::Conflict,
            _ => ProgressOutcome::Missing,
        }
    }

    async fn post_device_response(
        &self,
        lease: &str,
        access_id: &str,
        exchange_id: &str,
        packet: Vec<u8>,
    ) -> DevicePostOutcome {
        let mut conn = self.conn.clone();
        let res: redis::RedisResult<Vec<String>> = Script::new(POST_RESPONSE_LUA)
            .key(Self::ex_key(access_id, exchange_id))
            .key(Self::slot_key(lease))
            .arg(format!("{access_id}:{exchange_id}"))
            .arg(packet)
            .arg(EXCHANGE_TTL.as_secs())
            .invoke_async(&mut conn)
            .await;

        let Ok(parts) = res else {
            return DevicePostOutcome::Missing;
        };
        match parts.first().map(String::as_str) {
            Some("OK") => {
                let route = parts
                    .get(1)
                    .filter(|s| !s.is_empty())
                    .and_then(|s| Uuid::parse_str(s).ok());
                DevicePostOutcome::Ok(route)
            }
            Some("CONFLICT") => DevicePostOutcome::Conflict,
            _ => DevicePostOutcome::Missing,
        }
    }
}

#[async_trait]
impl ReviewSignalBackend for RedisBackend {
    async fn get_or_create_challenge(&self, device_id: &str, lease: &str) -> String {
        let mut conn = self.conn.clone();
        let key = Self::review_pending_key(device_id, lease);
        let candidate = Uuid::new_v4().hyphenated().to_string();
        let _: redis::RedisResult<Option<String>> = redis::cmd("SET")
            .arg(&key)
            .arg(&candidate)
            .arg("NX")
            .arg("EX")
            .arg(NOTICE_PENDING_TTL.as_secs())
            .query_async(&mut conn)
            .await;
        conn.get::<_, Option<String>>(&key)
            .await
            .ok()
            .flatten()
            .unwrap_or(candidate)
    }

    async fn pending_for_device(&self, device_id: &str, lease: Option<&str>) -> Option<String> {
        let lease = lease?;
        let mut conn = self.conn.clone();
        conn.get(Self::review_pending_key(device_id, lease))
            .await
            .ok()?
    }

    async fn confirm_challenge(
        &self,
        device_id: &str,
        lease: &str,
        challenge: &str,
        signal: &str,
    ) -> bool {
        let mut conn = self.conn.clone();
        let ok: redis::RedisResult<i64> = Script::new(CONFIRM_REVIEW_LUA)
            .key(Self::review_pending_key(device_id, lease))
            .key(Self::review_sig_key(device_id, lease, challenge))
            .arg(challenge)
            .arg(signal)
            .arg(NOTICE_SIGNAL_TTL.as_secs())
            .invoke_async(&mut conn)
            .await;
        ok.unwrap_or(0) == 1
    }

    async fn read_signal(&self, device_id: &str, lease: &str, challenge: &str) -> Option<String> {
        let mut conn = self.conn.clone();
        conn.get(Self::review_sig_key(device_id, lease, challenge))
            .await
            .ok()?
    }
}

#[async_trait]
impl WakeBus for RedisBackend {
    async fn publish(&self, route: Uuid) {
        let mut conn = self.conn.clone();
        if let Err(err) = conn
            .publish::<_, _, i64>(WAKE_CHANNEL, route.hyphenated().to_string())
            .await
        {
            warn!("redis pubsub publish failed for {route}: {err}");
        }
    }

    async fn ping(&self) -> Result<(), String> {
        let mut conn = self.conn.clone();
        let pong: String = redis::cmd("PING")
            .query_async(&mut conn)
            .await
            .map_err(|e| e.to_string())?;
        if pong == "PONG" {
            Ok(())
        } else {
            Err(format!("unexpected redis PING reply: {pong}"))
        }
    }
}
