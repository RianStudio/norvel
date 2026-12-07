use crate::auth::{PasswordCheck, hash_password, random_token, verify_password};
use crate::store::{
    AccountStore, CONFIRMATION_TTL_MS, CreateUserError, DeviceRecord, ImportBundle, ImportStats,
    InitSyncVaultError, MemoryAccessRecord, PRESENCE_TTL_MS, QuotaStatus, ReviewListenerRecord,
    SESSION_TOUCH_INTERVAL_MS, SessionRecord, SyncAppliedItem, SyncConflictItem, SyncPullOutcome,
    SyncPushItem, SyncPushOutcome, SyncRecord, SyncVaultMeta, UserRecord, now_ms, utc_day_start_ms,
    utc_month_start_ms,
};
use async_trait::async_trait;
use sqlx::postgres::PgPoolOptions;
use sqlx::{PgPool, Postgres, Row, Transaction};
use std::time::Duration;
use uuid::Uuid;

const MIGRATION_0001: &str = include_str!("../../migrations/0001_initial.sql");
const MIGRATION_0002: &str = include_str!("../../migrations/0002_m2_commercial.sql");
const MIGRATION_0003: &str = include_str!("../../migrations/0003_m3_e2ee_sync.sql");

pub struct PostgresStore {
    pool: PgPool,
}

impl PostgresStore {
    pub async fn connect(database_url: &str, min_conns: u32, max_conns: u32) -> Result<Self, String> {
        let pool = PgPoolOptions::new()
            .min_connections(min_conns)
            .max_connections(max_conns.max(min_conns).max(1))
            .acquire_timeout(Duration::from_secs(5))
            .connect(database_url)
            .await
            .map_err(|e| format!("failed to connect PostgreSQL: {e}"))?;

        let mut tx = pool
            .begin()
            .await
            .map_err(|e| format!("failed to begin migration transaction: {e}"))?;
        sqlx::query("SELECT pg_advisory_xact_lock(7361601)")
            .execute(&mut *tx)
            .await
            .map_err(|e| format!("failed to acquire migration lock: {e}"))?;
        sqlx::query(
            "CREATE TABLE IF NOT EXISTS schema_migrations (
                version TEXT PRIMARY KEY,
                applied_at BIGINT NOT NULL
            )",
        )
        .execute(&mut *tx)
        .await
        .map_err(|e| format!("failed to create schema_migrations: {e}"))?;

        for (version, sql) in [
            ("0001_initial", MIGRATION_0001),
            ("0002_m2_commercial", MIGRATION_0002),
            ("0003_m3_e2ee_sync", MIGRATION_0003),
        ] {
            let applied: Option<String> = sqlx::query_scalar(
                "SELECT version FROM schema_migrations WHERE version = $1",
            )
            .bind(version)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|e| format!("failed to query schema_migrations: {e}"))?;

            if applied.is_none() {
                sqlx::raw_sql(sql)
                    .execute(&mut *tx)
                    .await
                    .map_err(|e| format!("failed to apply migration {version}: {e}"))?;
                sqlx::query("INSERT INTO schema_migrations (version, applied_at) VALUES ($1, $2)")
                    .bind(version)
                    .bind(now_ms())
                    .execute(&mut *tx)
                    .await
                    .map_err(|e| format!("failed to record migration {version}: {e}"))?;
            }
        }
        tx.commit()
            .await
            .map_err(|e| format!("failed to commit migration transaction: {e}"))?;

        Ok(Self { pool })
    }

    pub fn pool(&self) -> &PgPool {
        &self.pool
    }
}

fn map_device_row(r: &sqlx::postgres::PgRow) -> Result<DeviceRecord, sqlx::Error> {
    Ok(DeviceRecord {
        id: r.try_get("id")?,
        owner_id: r.try_get("owner_id")?,
        installation: r.try_get("installation")?,
        name: r.try_get("name")?,
        presence: r.try_get("presence")?,
        memory_key: r.try_get("memory_key")?,
        last_seen_ms: r.try_get("last_seen")?,
        confirmation_id: r.try_get("confirmation_id")?,
        requested_at_ms: r.try_get("requested_at")?,
        confirmed_at_ms: r.try_get("confirmed_at")?,
        push_provider: r.try_get("push_provider")?,
        push_token: r.try_get("push_token")?,
        push_wake_at_ms: r.try_get("push_wake_at")?,
    })
}

fn map_memory_access_row(r: &sqlx::postgres::PgRow) -> Result<MemoryAccessRecord, sqlx::Error> {
    Ok(MemoryAccessRecord {
        id: r.try_get("id")?,
        device_id: r.try_get("device_id")?,
        lease: r.try_get("lease")?,
        client_key: r.try_get("client_key")?,
        client_session_key: r.try_get("client_session_key")?,
        device_memory_key: r.try_get("device_memory_key")?,
    })
}

async fn clear_device_runtime(
    tx: &mut Transaction<'_, Postgres>,
    user_id: i64,
    lease: &str,
) -> Result<(), String> {
    sqlx::query(
        "UPDATE devices
         SET presence = NULL, memory_key = '', confirmation_id = NULL, requested_at = NULL, confirmed_at = NULL,
             push_provider = '', push_token = '', push_wake_at = NULL
         WHERE owner_id = $1 AND presence = $2",
    )
    .bind(user_id)
    .bind(lease)
    .execute(&mut **tx)
    .await
    .map_err(|e| e.to_string())?;
    Ok(())
}

async fn fetch_memory_access<'e, E: sqlx::PgExecutor<'e>>(
    exec: E,
    access_id: &str,
    user_id: i64,
    now: i64,
) -> Result<Option<MemoryAccessRecord>, String> {
    let row = sqlx::query(
        "SELECT ma.id, ma.device_id, ma.lease, ma.client_key, ma.client_session_key,
                d.memory_key AS device_memory_key
         FROM memory_access ma
         JOIN devices d ON d.id = ma.device_id
         JOIN sessions s ON s.session_key = ma.client_session_key
         JOIN users u ON u.id = s.user_id
         WHERE ma.id = $1
           AND d.owner_id = $2
           AND d.presence = ma.lease
           AND d.last_seen > $3
           AND s.expires_at > $4
           AND s.auth_hash = u.auth_hash
           AND u.is_active = TRUE
         LIMIT 1",
    )
    .bind(access_id)
    .bind(user_id)
    .bind(now - PRESENCE_TTL_MS)
    .bind(now)
    .fetch_optional(exec)
    .await
    .map_err(|e| e.to_string())?;
    row.as_ref().map(map_memory_access_row).transpose().map_err(|e| e.to_string())
}

#[async_trait]
impl AccountStore for PostgresStore {
    async fn ping(&self) -> Result<(), String> {
        sqlx::query_scalar::<_, i32>("SELECT 1")
            .fetch_one(&self.pool)
            .await
            .map(|_| ())
            .map_err(|e| e.to_string())
    }

    async fn purge_expired_sessions(&self) -> Result<u64, String> {
        let now = now_ms();
        let res = sqlx::query("DELETE FROM sessions WHERE expires_at <= $1")
            .bind(now)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(res.rows_affected())
    }

    async fn create_user(&self, username: &str, password_hash: &str) -> Result<UserRecord, CreateUserError> {
        let auth_hash = random_token();
        let now = now_ms();
        let row = sqlx::query(
            "INSERT INTO users (username, password_hash, auth_hash, is_active, created_at)
             VALUES ($1, $2, $3, TRUE, $4)
             RETURNING id",
        )
        .bind(username)
        .bind(password_hash)
        .bind(&auth_hash)
        .bind(now)
        .fetch_one(&self.pool)
        .await;

        match row {
            Ok(r) => {
                let id: i64 = r.get("id");
                Ok(UserRecord {
                    id,
                    username: username.to_string(),
                    password_hash: password_hash.to_string(),
                    auth_hash,
                    is_active: true,
                })
            }
            Err(sqlx::Error::Database(db_err)) if db_err.is_unique_violation() => {
                Err(CreateUserError::UsernameTaken)
            }
            Err(e) => Err(CreateUserError::Other(e.to_string())),
        }
    }

    async fn user_exists_ci(&self, username: &str) -> Result<bool, String> {
        let found: Option<i64> =
            sqlx::query_scalar("SELECT id FROM users WHERE LOWER(username) = LOWER($1) LIMIT 1")
                .bind(username)
                .fetch_optional(&self.pool)
                .await
                .map_err(|e| e.to_string())?;
        Ok(found.is_some())
    }

    async fn authenticate_user(&self, username: &str, password: &str) -> Result<Option<UserRecord>, String> {
        let row = sqlx::query(
            "SELECT id, username, password_hash, auth_hash, is_active
             FROM users WHERE username = $1 LIMIT 1",
        )
        .bind(username)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        let user = row.map(|r| UserRecord {
            id: r.get("id"),
            username: r.get("username"),
            password_hash: r.get("password_hash"),
            auth_hash: r.get("auth_hash"),
            is_active: r.get("is_active"),
        });

        let pw_owned = password.to_string();
        let Some(mut user) = user else {
            let _ = tokio::task::spawn_blocking(move || {
                verify_password(
                    &pw_owned,
                    "$argon2id$v=19$m=19456,t=2,p=1$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA",
                )
            })
            .await;
            return Ok(None);
        };
        if !user.is_active {
            return Ok(None);
        }

        let stored = user.password_hash.clone();
        let check = tokio::task::spawn_blocking(move || verify_password(&pw_owned, &stored))
            .await
            .map_err(|e| e.to_string())?;

        match check {
            PasswordCheck::Valid => Ok(Some(user)),
            PasswordCheck::ValidNeedsUpgrade => {
                let pw_upgrade = password.to_string();
                if let Ok(Ok(new_hash)) =
                    tokio::task::spawn_blocking(move || hash_password(&pw_upgrade)).await
                {
                    let _ = sqlx::query("UPDATE users SET password_hash = $1 WHERE id = $2")
                        .bind(&new_hash)
                        .bind(user.id)
                        .execute(&self.pool)
                        .await;
                    user.password_hash = new_hash;
                }
                Ok(Some(user))
            }
            PasswordCheck::Invalid => Ok(None),
        }
    }

    async fn get_user_password_hash(&self, user_id: i64) -> Result<Option<String>, String> {
        sqlx::query_scalar("SELECT password_hash FROM users WHERE id = $1")
            .bind(user_id)
            .fetch_optional(&self.pool)
            .await
            .map_err(|e| e.to_string())
    }

    async fn update_password(&self, user_id: i64, current_session_key: &str, new_hash: &str) -> Result<(), String> {
        let new_auth_hash = random_token();
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        sqlx::query("UPDATE users SET password_hash = $1, auth_hash = $2 WHERE id = $3")
            .bind(new_hash)
            .bind(&new_auth_hash)
            .bind(user_id)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        sqlx::query("UPDATE sessions SET auth_hash = $1 WHERE session_key = $2 AND user_id = $3")
            .bind(&new_auth_hash)
            .bind(current_session_key)
            .bind(user_id)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        sqlx::query("DELETE FROM sessions WHERE user_id = $1 AND session_key <> $2")
            .bind(user_id)
            .bind(current_session_key)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn create_session(&self, user: &UserRecord, ttl_secs: i64) -> Result<SessionRecord, String> {
        let key = random_token();
        let now = now_ms();
        let expires_at_ms = now + ttl_secs.saturating_mul(1000);
        sqlx::query(
            "INSERT INTO sessions (session_key, user_id, auth_hash, device_presence, expires_at, touched_at)
             VALUES ($1, $2, $3, NULL, $4, $5)",
        )
        .bind(&key)
        .bind(user.id)
        .bind(&user.auth_hash)
        .bind(expires_at_ms)
        .bind(now)
        .execute(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        Ok(SessionRecord {
            session_key: key,
            user_id: user.id,
            username: user.username.clone(),
            auth_hash: user.auth_hash.clone(),
            device_presence: None,
            expires_at_ms,
            touched_at_ms: now,
        })
    }

    async fn get_session(&self, session_key: &str, ttl_secs: i64) -> Result<Option<SessionRecord>, String> {
        let now = now_ms();
        let row = sqlx::query(
            "SELECT s.session_key, s.user_id, u.username, u.auth_hash AS user_auth, s.auth_hash AS sess_auth,
                    u.is_active, s.device_presence, s.expires_at, s.touched_at
             FROM sessions s
             JOIN users u ON u.id = s.user_id
             WHERE s.session_key = $1
             LIMIT 1",
        )
        .bind(session_key)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        let Some(r) = row else {
            return Ok(None);
        };
        let key: String = r.get("session_key");
        let user_id: i64 = r.get("user_id");
        let username: String = r.get("username");
        let user_auth: String = r.get("user_auth");
        let sess_auth: String = r.get("sess_auth");
        let is_active: bool = r.get("is_active");
        let device_presence: Option<String> = r.get("device_presence");
        let mut expires_at: i64 = r.get("expires_at");
        let mut touched_at: i64 = r.get("touched_at");

        if !is_active || expires_at <= now || user_auth != sess_auth {
            let _ = sqlx::query("DELETE FROM sessions WHERE session_key = $1")
                .bind(&key)
                .execute(&self.pool)
                .await;
            return Ok(None);
        }

        if now - touched_at >= SESSION_TOUCH_INTERVAL_MS {
            let new_exp = now + ttl_secs.saturating_mul(1000);
            let _ = sqlx::query(
                "UPDATE sessions SET expires_at = $1, touched_at = $2 WHERE session_key = $3",
            )
            .bind(new_exp)
            .bind(now)
            .bind(&key)
            .execute(&self.pool)
            .await;
            expires_at = new_exp;
            touched_at = now;
        }

        Ok(Some(SessionRecord {
            session_key: key,
            user_id,
            username,
            auth_hash: user_auth,
            device_presence,
            expires_at_ms: expires_at,
            touched_at_ms: touched_at,
        }))
    }

    async fn end_session(&self, session_key: Option<&str>) -> Result<(), String> {
        let Some(key) = session_key else {
            return Ok(());
        };
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let binding = sqlx::query("SELECT user_id, device_presence FROM sessions WHERE session_key = $1")
            .bind(key)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        if let Some(r) = binding {
            let user_id: i64 = r.get("user_id");
            let presence: Option<String> = r.get("device_presence");
            if let Some(lease) = presence {
                clear_device_runtime(&mut tx, user_id, &lease).await?;
            }
        }
        sqlx::query("DELETE FROM sessions WHERE session_key = $1")
            .bind(key)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn current_device(&self, session: &SessionRecord) -> Result<Option<DeviceRecord>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(None);
        };
        let row = sqlx::query(
            "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
             FROM devices WHERE owner_id = $1 AND presence = $2 LIMIT 1",
        )
        .bind(session.user_id)
        .bind(lease)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;
        row.as_ref().map(map_device_row).transpose().map_err(|e| e.to_string())
    }

    async fn register_device(
        &self,
        session: &SessionRecord,
        installation: Uuid,
        name: &str,
    ) -> Result<Result<(DeviceRecord, Option<String>), &'static str>, String> {
        let inst_str = installation.hyphenated().to_string();
        let now = now_ms();
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;

        if let Some(lease) = session.device_presence.as_deref() {
            let matching = sqlx::query(
                "UPDATE devices SET last_seen = $1 WHERE owner_id = $2 AND presence = $3 AND installation = $4",
            )
            .bind(now)
            .bind(session.user_id)
            .bind(lease)
            .bind(&inst_str)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;

            if matching.rows_affected() > 0 {
                let row = sqlx::query(
                    "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
                     FROM devices WHERE owner_id = $1 AND installation = $2",
                )
                .bind(session.user_id)
                .bind(&inst_str)
                .fetch_optional(&mut *tx)
                .await
                .map_err(|e| e.to_string())?;
                let dev = row
                    .as_ref()
                    .map(map_device_row)
                    .transpose()
                    .map_err(|e| e.to_string())?
                    .ok_or_else(|| "device disappeared".to_string())?;
                tx.commit().await.map_err(|e| e.to_string())?;
                return Ok(Ok((dev, None)));
            }

            let has_other: Option<String> = sqlx::query_scalar(
                "SELECT id FROM devices WHERE owner_id = $1 AND presence = $2 LIMIT 1",
            )
            .bind(session.user_id)
            .bind(lease)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            return Ok(Err(if has_other.is_some() {
                "DEVICE_SESSION_CONFLICT"
            } else {
                "DEVICE_SESSION_REQUIRED"
            }));
        }

        let new_lease = Uuid::new_v4().hyphenated().to_string();
        let existing_id: Option<String> = sqlx::query_scalar(
            "SELECT id FROM devices WHERE owner_id = $1 AND installation = $2 LIMIT 1",
        )
        .bind(session.user_id)
        .bind(&inst_str)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        let dev_id = if let Some(id) = existing_id {
            sqlx::query(
                "UPDATE devices
                 SET presence = $1, last_seen = $2, memory_key = '', confirmation_id = NULL, requested_at = NULL, confirmed_at = NULL
                 WHERE id = $3",
            )
            .bind(&new_lease)
            .bind(now)
            .bind(&id)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            id
        } else {
            let id = Uuid::new_v4().hyphenated().to_string();
            sqlx::query(
                "INSERT INTO devices (id, owner_id, installation, name, presence, memory_key, last_seen)
                 VALUES ($1, $2, $3, $4, $5, '', $6)",
            )
            .bind(&id)
            .bind(session.user_id)
            .bind(&inst_str)
            .bind(name)
            .bind(&new_lease)
            .bind(now)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            id
        };

        sqlx::query("UPDATE sessions SET device_presence = $1 WHERE session_key = $2")
            .bind(&new_lease)
            .bind(&session.session_key)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;

        let row = sqlx::query(
            "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
             FROM devices WHERE id = $1",
        )
        .bind(&dev_id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        let dev = row
            .as_ref()
            .map(map_device_row)
            .transpose()
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "device missing".to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(Ok((dev, Some(new_lease))))
    }

    async fn heartbeat_presence(&self, session: &SessionRecord) -> Result<Option<(DeviceRecord, Option<String>)>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(None);
        };
        let now = now_ms();
        let row = sqlx::query(
            "UPDATE devices SET last_seen = $1
             WHERE owner_id = $2 AND presence = $3
             RETURNING id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at",
        )
        .bind(now)
        .bind(session.user_id)
        .bind(lease)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        let Some(r) = row else {
            return Ok(None);
        };
        let dev = map_device_row(&r).map_err(|e| e.to_string())?;
        let challenge = match (dev.requested_at_ms, &dev.confirmed_at_ms, &dev.confirmation_id) {
            (Some(req_at), None, Some(cid)) if req_at > now - CONFIRMATION_TTL_MS => Some(cid.clone()),
            _ => None,
        };
        Ok(Some((dev, challenge)))
    }

    async fn confirm_presence(&self, session: &SessionRecord, challenge: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let now = now_ms();
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let exists: Option<String> = sqlx::query_scalar(
            "SELECT id FROM devices WHERE owner_id = $1 AND presence = $2 LIMIT 1",
        )
        .bind(session.user_id)
        .bind(lease)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        if exists.is_none() {
            return Ok(false);
        }
        sqlx::query(
            "UPDATE devices SET confirmed_at = $1, last_seen = $1
             WHERE owner_id = $2 AND presence = $3 AND confirmation_id = $4 AND requested_at > $5 AND confirmed_at IS NULL",
        )
        .bind(now)
        .bind(session.user_id)
        .bind(lease)
        .bind(challenge)
        .bind(now - CONFIRMATION_TTL_MS)
        .execute(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(true)
    }

    async fn rename_device(&self, session: &SessionRecord, name: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let res = sqlx::query("UPDATE devices SET name = $1 WHERE owner_id = $2 AND presence = $3")
            .bind(name)
            .bind(session.user_id)
            .bind(lease)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(res.rows_affected() > 0)
    }

    async fn list_user_devices(&self, user_id: i64) -> Result<Vec<DeviceRecord>, String> {
        let rows = sqlx::query(
            "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
             FROM devices WHERE owner_id = $1 ORDER BY name ASC, id ASC",
        )
        .bind(user_id)
        .fetch_all(&self.pool)
        .await
        .map_err(|e| e.to_string())?;
        rows.iter().map(map_device_row).collect::<Result<Vec<_>, _>>().map_err(|e| e.to_string())
    }

    async fn get_user_device(&self, user_id: i64, device_id: &str) -> Result<Option<DeviceRecord>, String> {
        let row = sqlx::query(
            "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
             FROM devices WHERE owner_id = $1 AND id = $2 LIMIT 1",
        )
        .bind(user_id)
        .bind(device_id)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;
        row.as_ref().map(map_device_row).transpose().map_err(|e| e.to_string())
    }

    async fn request_device_confirmation(&self, user_id: i64, device_id: &str) -> Result<Option<DeviceRecord>, String> {
        let now = now_ms();
        let cid = Uuid::new_v4().hyphenated().to_string();
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        sqlx::query(
            "UPDATE devices
             SET confirmation_id = $1, requested_at = $2, confirmed_at = NULL
             WHERE id = $3 AND owner_id = $4 AND presence IS NOT NULL AND last_seen > $5
               AND (requested_at IS NULL OR requested_at <= $6)",
        )
        .bind(&cid)
        .bind(now)
        .bind(device_id)
        .bind(user_id)
        .bind(now - PRESENCE_TTL_MS)
        .bind(now - CONFIRMATION_TTL_MS)
        .execute(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        let row = sqlx::query(
            "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
             FROM devices WHERE owner_id = $1 AND id = $2 LIMIT 1",
        )
        .bind(user_id)
        .bind(device_id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        row.as_ref().map(map_device_row).transpose().map_err(|e| e.to_string())
    }

    async fn set_push_token(&self, session: &SessionRecord, provider: &str, token: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let res = if provider.is_empty() && token.is_empty() {
            sqlx::query(
                "UPDATE devices SET push_provider = '', push_token = '', push_wake_at = NULL WHERE owner_id = $1 AND presence = $2",
            )
            .bind(session.user_id)
            .bind(lease)
            .execute(&self.pool)
            .await
        } else {
            sqlx::query(
                "UPDATE devices SET push_provider = $1, push_token = $2 WHERE owner_id = $3 AND presence = $4",
            )
            .bind(provider)
            .bind(token)
            .bind(session.user_id)
            .bind(lease)
            .execute(&self.pool)
            .await
        }
        .map_err(|e| e.to_string())?;
        Ok(res.rows_affected() > 0)
    }

    async fn update_push_wake_at(&self, device_id: &str, at_ms: i64) -> Result<(), String> {
        sqlx::query("UPDATE devices SET push_wake_at = $1 WHERE id = $2")
            .bind(at_ms)
            .bind(device_id)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn clear_push_token_by_id(&self, device_id: &str) -> Result<(), String> {
        sqlx::query("UPDATE devices SET push_provider = '', push_token = '', push_wake_at = NULL WHERE id = $1")
            .bind(device_id)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn open_memory_access(
        &self,
        session: &SessionRecord,
        device_id: &str,
    ) -> Result<Result<MemoryAccessRecord, &'static str>, String> {
        let now = now_ms();
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let row = sqlx::query(
            "SELECT id, owner_id, installation, name, presence, memory_key, last_seen, confirmation_id, requested_at, confirmed_at, push_provider, push_token, push_wake_at
             FROM devices WHERE owner_id = $1 AND id = $2 LIMIT 1",
        )
        .bind(session.user_id)
        .bind(device_id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        let Some(dev) = row.as_ref().map(map_device_row).transpose().map_err(|e| e.to_string())? else {
            return Ok(Err("DEVICE_NOT_FOUND"));
        };
        let Some(lease) = dev.presence.as_deref() else {
            return Ok(Err("DEVICE_UNAVAILABLE"));
        };
        if dev.last_seen_ms.is_none_or(|seen| seen <= now - PRESENCE_TTL_MS) {
            return Ok(Err("DEVICE_UNAVAILABLE"));
        }

        let new_id = Uuid::new_v4().hyphenated().to_string();
        let access_id: String = sqlx::query_scalar(
            "INSERT INTO memory_access (id, device_id, lease, client_key, client_session_key)
             VALUES ($1, $2, $3, '', $4)
             ON CONFLICT (device_id, lease, client_session_key)
             DO UPDATE SET device_id = EXCLUDED.device_id
             RETURNING id",
        )
        .bind(&new_id)
        .bind(&dev.id)
        .bind(lease)
        .bind(&session.session_key)
        .fetch_one(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        let rec = fetch_memory_access(&mut *tx, &access_id, session.user_id, now)
            .await?
            .ok_or_else(|| "missing created access".to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(Ok(rec))
    }

    async fn client_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<Option<MemoryAccessRecord>, String> {
        let now = now_ms();
        let rec = fetch_memory_access(&self.pool, access_id, session.user_id, now).await?;
        Ok(rec.filter(|r| r.client_session_key == session.session_key))
    }

    async fn access_exists_for_owner(&self, user_id: i64, access_id: &str) -> Result<bool, String> {
        let now = now_ms();
        Ok(fetch_memory_access(&self.pool, access_id, user_id, now).await?.is_some())
    }

    async fn device_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<Option<MemoryAccessRecord>, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(None);
        };
        let now = now_ms();
        let rec = fetch_memory_access(&self.pool, access_id, session.user_id, now).await?;
        Ok(rec.filter(|r| r.lease == lease))
    }

    async fn bind_device_memory_key(&self, session: &SessionRecord, key: &str) -> Result<bool, String> {
        let Some(lease) = session.device_presence.as_deref() else {
            return Ok(false);
        };
        let res = sqlx::query(
            "UPDATE devices SET memory_key = $1
             WHERE owner_id = $2 AND presence = $3 AND (memory_key = '' OR memory_key = $1)",
        )
        .bind(key)
        .bind(session.user_id)
        .bind(lease)
        .execute(&self.pool)
        .await
        .map_err(|e| e.to_string())?;
        Ok(res.rows_affected() > 0)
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
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        if previous != key {
            let res = sqlx::query(
                "UPDATE devices SET memory_key = $1 WHERE owner_id = $2 AND presence = $3 AND memory_key = $4",
            )
            .bind(key)
            .bind(session.user_id)
            .bind(lease)
            .bind(previous)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            if res.rows_affected() > 0 {
                sqlx::query(
                    "DELETE FROM memory_access WHERE lease = $1 AND device_id IN (SELECT id FROM devices WHERE owner_id = $2 AND presence = $1)",
                )
                .bind(lease)
                .bind(session.user_id)
                .execute(&mut *tx)
                .await
                .map_err(|e| e.to_string())?;
                tx.commit().await.map_err(|e| e.to_string())?;
                return Ok(Ok(()));
            }
        }
        let already: Option<String> = sqlx::query_scalar(
            "SELECT id FROM devices WHERE owner_id = $1 AND presence = $2 AND memory_key = $3 LIMIT 1",
        )
        .bind(session.user_id)
        .bind(lease)
        .bind(key)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        if already.is_none() {
            return Ok(Err("FOREGROUND_KEY_CHANGED"));
        }
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(Ok(()))
    }

    async fn bind_client_memory_key(
        &self,
        session: &SessionRecord,
        access_id: &str,
        key: &str,
    ) -> Result<Result<MemoryAccessRecord, &'static str>, String> {
        let now = now_ms();
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let Some(existing) = fetch_memory_access(&mut *tx, access_id, session.user_id, now)
            .await?
            .filter(|r| r.client_session_key == session.session_key)
        else {
            return Ok(Err("MEMORY_ACCESS_UNAVAILABLE"));
        };
        if existing.device_memory_key.is_empty()
            || (!existing.client_key.is_empty() && existing.client_key != key)
        {
            return Ok(Err("MEMORY_KEYS_UNAVAILABLE"));
        }
        sqlx::query(
            "UPDATE memory_access SET client_key = $1 WHERE id = $2 AND (client_key = '' OR client_key = $1)",
        )
        .bind(key)
        .bind(access_id)
        .execute(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        let updated = fetch_memory_access(&mut *tx, access_id, session.user_id, now)
            .await?
            .filter(|r| r.client_session_key == session.session_key);
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(match updated {
            Some(rec) => Ok(rec),
            None => Err("MEMORY_ACCESS_UNAVAILABLE"),
        })
    }

    async fn retire_client_key(&self, session: &SessionRecord, previous: &str) -> Result<(), String> {
        sqlx::query("DELETE FROM memory_access WHERE client_session_key = $1 AND client_key = $2")
            .bind(&session.session_key)
            .bind(previous)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn release_memory_access(&self, session: &SessionRecord, access_id: &str) -> Result<bool, String> {
        let res = sqlx::query(
            "DELETE FROM memory_access
             WHERE id = $1 AND client_session_key = $2
               AND device_id IN (SELECT id FROM devices WHERE owner_id = $3)",
        )
        .bind(access_id)
        .bind(&session.session_key)
        .bind(session.user_id)
        .execute(&self.pool)
        .await
        .map_err(|e| e.to_string())?;
        Ok(res.rows_affected() > 0)
    }

    async fn subscribe_review_listener(&self, device_id: &str, digest: &str) -> Result<Result<(), &'static str>, String> {
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let existing: Option<String> = sqlx::query_scalar(
            "SELECT device_id FROM review_listeners WHERE digest = $1 LIMIT 1",
        )
        .bind(digest)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        if let Some(owner_dev) = existing {
            return Ok(if owner_dev == device_id { Ok(()) } else { Err("CONFLICT") });
        }
        sqlx::query("INSERT INTO review_listeners (device_id, digest) VALUES ($1, $2)")
            .bind(device_id)
            .bind(digest)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(Ok(()))
    }

    async fn revoke_review_listeners(&self, device_id: &str) -> Result<(), String> {
        sqlx::query("DELETE FROM review_listeners WHERE device_id = $1")
            .bind(device_id)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn find_review_listener(&self, digest: &str) -> Result<Option<ReviewListenerRecord>, String> {
        let row = sqlx::query(
            "SELECT rl.id AS rl_id, rl.device_id AS rl_device_id, rl.digest AS rl_digest,
                    d.id, d.owner_id, d.installation, d.name, d.presence, d.memory_key, d.last_seen,
                    d.confirmation_id, d.requested_at, d.confirmed_at, d.push_provider, d.push_token, d.push_wake_at
             FROM review_listeners rl
             JOIN devices d ON d.id = rl.device_id
             JOIN users u ON u.id = d.owner_id
             WHERE rl.digest = $1 AND u.is_active = TRUE
             LIMIT 1",
        )
        .bind(digest)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        row.map(|r| {
            let device = map_device_row(&r)?;
            Ok::<_, sqlx::Error>(ReviewListenerRecord {
                id: r.get("rl_id"),
                device_id: r.get("rl_device_id"),
                digest: r.get("rl_digest"),
                device,
            })
        })
        .transpose()
        .map_err(|e| e.to_string())
    }

    async fn delete_review_listener(&self, id: i64) -> Result<(), String> {
        sqlx::query("DELETE FROM review_listeners WHERE id = $1")
            .bind(id)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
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
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let mut stats = ImportStats::default();
        let now = now_ms();

        for u in bundle.users {
            let auth_hash = random_token();
            let res = sqlx::query(
                "INSERT INTO users (id, username, password_hash, auth_hash, is_active, created_at)
                 VALUES ($1, $2, $3, $4, $5, $6)
                 ON CONFLICT DO NOTHING",
            )
            .bind(u.id)
            .bind(&u.username)
            .bind(&u.password_hash)
            .bind(&auth_hash)
            .bind(u.is_active)
            .bind(now)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            stats.users_inserted += res.rows_affected();
        }

        for d in bundle.devices {
            let res = sqlx::query(
                "INSERT INTO devices (id, owner_id, installation, name, push_provider, push_token)
                 VALUES ($1, $2, $3, $4, $5, $6)
                 ON CONFLICT DO NOTHING",
            )
            .bind(&d.id)
            .bind(d.owner_id)
            .bind(&d.installation)
            .bind(&d.name)
            .bind(&d.push_provider)
            .bind(&d.push_token)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            stats.devices_inserted += res.rows_affected();
        }

        for l in bundle.review_listeners {
            let res = sqlx::query(
                "INSERT INTO review_listeners (id, device_id, digest)
                 VALUES ($1, $2, $3)
                 ON CONFLICT DO NOTHING",
            )
            .bind(l.id)
            .bind(&l.device_id)
            .bind(&l.digest)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
            stats.listeners_inserted += res.rows_affected();
        }

        sqlx::query(
            "SELECT setval(pg_get_serial_sequence('users', 'id'), COALESCE((SELECT MAX(id) FROM users), 1), true)",
        )
        .execute(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;
        sqlx::query(
            "SELECT setval(pg_get_serial_sequence('review_listeners', 'id'), COALESCE((SELECT MAX(id) FROM review_listeners), 1), true)",
        )
        .execute(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(stats)
    }

    async fn delete_device(&self, user_id: i64, device_id: &str) -> Result<bool, String> {
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let deleted_lease: Option<Option<String>> = sqlx::query_scalar(
            "DELETE FROM devices WHERE id = $1 AND owner_id = $2 RETURNING presence",
        )
        .bind(device_id)
        .bind(user_id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        let Some(lease_opt) = deleted_lease else {
            return Ok(false);
        };
        if let Some(lease) = lease_opt {
            sqlx::query(
                "UPDATE sessions SET device_presence = NULL WHERE user_id = $1 AND device_presence = $2",
            )
            .bind(user_id)
            .bind(&lease)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;
        }
        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(true)
    }

    async fn delete_user(&self, user_id: i64) -> Result<bool, String> {
        let res = sqlx::query("DELETE FROM users WHERE id = $1")
            .bind(user_id)
            .execute(&self.pool)
            .await
            .map_err(|e| e.to_string())?;
        Ok(res.rows_affected() > 0)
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

        let row = sqlx::query(
            "SELECT
                COALESCE(q.tier, 'free') AS tier,
                COALESCE(q.daily_request_limit, $2) AS daily_limit,
                COALESCE(q.monthly_token_limit, $3) AS monthly_limit,
                (SELECT COUNT(*)::BIGINT FROM ai_usage_events WHERE user_id = $1 AND created_at >= $4) AS daily_used,
                (SELECT COALESCE(SUM(input_tokens::BIGINT + output_tokens::BIGINT), 0)::BIGINT
                 FROM ai_usage_events WHERE user_id = $1 AND created_at >= $5) AS monthly_tokens
             FROM (SELECT 1) AS dummy
             LEFT JOIN user_quotas q ON q.user_id = $1",
        )
        .bind(user_id)
        .bind(default_daily_requests)
        .bind(default_monthly_tokens)
        .bind(day_start)
        .bind(month_start)
        .fetch_one(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        Ok(QuotaStatus {
            tier: row.get("tier"),
            daily_request_limit: row.get("daily_limit"),
            daily_requests_used: row.get("daily_used"),
            monthly_token_limit: row.get("monthly_limit"),
            monthly_tokens_used: row.get("monthly_tokens"),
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
        provider: &str,
        model_id: &str,
        input_tokens: i32,
        output_tokens: i32,
        cached_input_tokens: i32,
    ) -> Result<(), String> {
        sqlx::query(
            "INSERT INTO ai_usage_events (user_id, provider, model_id, input_tokens, output_tokens, cached_input_tokens, created_at)
             VALUES ($1, $2, $3, $4, $5, $6, $7)",
        )
        .bind(user_id)
        .bind(provider)
        .bind(model_id)
        .bind(input_tokens.max(0))
        .bind(output_tokens.max(0))
        .bind(cached_input_tokens.max(0))
        .bind(now_ms())
        .execute(&self.pool)
        .await
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    async fn get_sync_vault(&self, user_id: i64) -> Result<Option<SyncVaultMeta>, String> {
        let row = sqlx::query(
            "SELECT user_id, kdf_alg, kdf_salt, kdf_params_json, key_check, key_check_nonce, vault_version, updated_at
             FROM sync_vault_meta WHERE user_id = $1",
        )
        .bind(user_id)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| e.to_string())?;

        Ok(row.map(|r| SyncVaultMeta {
            user_id: r.get("user_id"),
            kdf_alg: r.get("kdf_alg"),
            kdf_salt: r.get("kdf_salt"),
            kdf_params_json: r.get("kdf_params_json"),
            key_check: r.get("key_check"),
            key_check_nonce: r.get("key_check_nonce"),
            vault_version: r.get("vault_version"),
            updated_at_ms: r.get("updated_at"),
        }))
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
        let now = now_ms();
        let row = sqlx::query(
            "INSERT INTO sync_vault_meta (user_id, kdf_alg, kdf_salt, kdf_params_json, key_check, key_check_nonce, vault_version, updated_at)
             VALUES ($1, $2, $3, $4, $5, $6, 0, $7)
             ON CONFLICT (user_id) DO NOTHING
             RETURNING user_id, kdf_alg, kdf_salt, kdf_params_json, key_check, key_check_nonce, vault_version, updated_at",
        )
        .bind(user_id)
        .bind(kdf_alg)
        .bind(kdf_salt)
        .bind(kdf_params_json)
        .bind(key_check)
        .bind(key_check_nonce)
        .bind(now)
        .fetch_optional(&self.pool)
        .await
        .map_err(|e| InitSyncVaultError::Other(e.to_string()))?;

        match row {
            Some(r) => Ok(SyncVaultMeta {
                user_id: r.get("user_id"),
                kdf_alg: r.get("kdf_alg"),
                kdf_salt: r.get("kdf_salt"),
                kdf_params_json: r.get("kdf_params_json"),
                key_check: r.get("key_check"),
                key_check_nonce: r.get("key_check_nonce"),
                vault_version: r.get("vault_version"),
                updated_at_ms: r.get("updated_at"),
            }),
            None => Err(InitSyncVaultError::AlreadyInitialized),
        }
    }

    async fn pull_sync_records(
        &self,
        user_id: i64,
        since_version: i64,
        limit: i64,
    ) -> Result<Option<SyncPullOutcome>, String> {
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let vault_version: Option<i64> = sqlx::query_scalar(
            "SELECT vault_version FROM sync_vault_meta WHERE user_id = $1",
        )
        .bind(user_id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        let Some(latest_version) = vault_version else {
            return Ok(None);
        };

        let clamped_limit = limit.clamp(1, 200);
        let rows = sqlx::query(
            "SELECT entity_type, entity_id, version, deleted, ciphertext, nonce, source_device_id, updated_at
             FROM sync_records
             WHERE user_id = $1 AND version > $2
             ORDER BY version ASC
             LIMIT $3",
        )
        .bind(user_id)
        .bind(since_version)
        .bind(clamped_limit + 1)
        .fetch_all(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        tx.commit().await.map_err(|e| e.to_string())?;

        let lim = clamped_limit as usize;
        let has_more = rows.len() > lim;
        let records = rows
            .into_iter()
            .take(lim)
            .map(|r| SyncRecord {
                entity_type: r.get("entity_type"),
                entity_id: r.get("entity_id"),
                version: r.get("version"),
                deleted: r.get("deleted"),
                ciphertext: r.get("ciphertext"),
                nonce: r.get("nonce"),
                source_device_id: r.get("source_device_id"),
                updated_at_ms: r.get("updated_at"),
            })
            .collect();

        Ok(Some(SyncPullOutcome {
            latest_version,
            records,
            has_more,
        }))
    }

    async fn push_sync_records(
        &self,
        user_id: i64,
        source_device_id: &str,
        items: Vec<SyncPushItem>,
    ) -> Result<Result<SyncPushOutcome, &'static str>, String> {
        let mut tx = self.pool.begin().await.map_err(|e| e.to_string())?;
        let vault_version: Option<i64> = sqlx::query_scalar(
            "SELECT vault_version FROM sync_vault_meta WHERE user_id = $1 FOR UPDATE",
        )
        .bind(user_id)
        .fetch_optional(&mut *tx)
        .await
        .map_err(|e| e.to_string())?;

        let Some(mut version) = vault_version else {
            return Ok(Err("VAULT_NOT_INITIALIZED"));
        };

        let now = now_ms();
        let mut applied = Vec::new();
        let mut conflicts = Vec::new();

        for item in items {
            let existing = sqlx::query(
                "SELECT entity_type, entity_id, version, deleted, ciphertext, nonce, source_device_id, updated_at
                 FROM sync_records
                 WHERE user_id = $1 AND entity_type = $2 AND entity_id = $3
                 FOR UPDATE",
            )
            .bind(user_id)
            .bind(&item.entity_type)
            .bind(&item.entity_id)
            .fetch_optional(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;

            if let Some(row) = existing {
                let server_version: i64 = row.get("version");
                if server_version != item.base_version {
                    conflicts.push(SyncConflictItem {
                        entity_type: item.entity_type,
                        entity_id: item.entity_id,
                        server_version,
                        server_record: SyncRecord {
                            entity_type: row.get("entity_type"),
                            entity_id: row.get("entity_id"),
                            version: server_version,
                            deleted: row.get("deleted"),
                            ciphertext: row.get("ciphertext"),
                            nonce: row.get("nonce"),
                            source_device_id: row.get("source_device_id"),
                            updated_at_ms: row.get("updated_at"),
                        },
                    });
                    continue;
                }
            } else if item.base_version != 0 {
                tx.rollback().await.map_err(|e| e.to_string())?;
                return Ok(Err("INVALID_BASE_VERSION"));
            }

            version += 1;
            sqlx::query(
                "INSERT INTO sync_records (user_id, entity_type, entity_id, version, deleted, ciphertext, nonce, source_device_id, updated_at)
                 VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)
                 ON CONFLICT (user_id, entity_type, entity_id)
                 DO UPDATE SET version = EXCLUDED.version, deleted = EXCLUDED.deleted,
                               ciphertext = EXCLUDED.ciphertext, nonce = EXCLUDED.nonce,
                               source_device_id = EXCLUDED.source_device_id, updated_at = EXCLUDED.updated_at",
            )
            .bind(user_id)
            .bind(&item.entity_type)
            .bind(&item.entity_id)
            .bind(version)
            .bind(item.deleted)
            .bind(&item.ciphertext)
            .bind(&item.nonce)
            .bind(source_device_id)
            .bind(now)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;

            applied.push(SyncAppliedItem {
                entity_type: item.entity_type,
                entity_id: item.entity_id,
                version,
            });
        }

        sqlx::query("UPDATE sync_vault_meta SET vault_version = $2, updated_at = $3 WHERE user_id = $1")
            .bind(user_id)
            .bind(version)
            .bind(now)
            .execute(&mut *tx)
            .await
            .map_err(|e| e.to_string())?;

        tx.commit().await.map_err(|e| e.to_string())?;
        Ok(Ok(SyncPushOutcome {
            latest_version: version,
            applied,
            conflicts,
        }))
    }
}
