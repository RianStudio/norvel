CREATE TABLE IF NOT EXISTS users (
    id BIGSERIAL PRIMARY KEY,
    username TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL,
    auth_hash TEXT NOT NULL,
    is_active BOOLEAN NOT NULL DEFAULT TRUE,
    created_at BIGINT NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_users_username_lower ON users (LOWER(username));

CREATE TABLE IF NOT EXISTS sessions (
    session_key TEXT PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    auth_hash TEXT NOT NULL,
    device_presence TEXT,
    expires_at BIGINT NOT NULL,
    touched_at BIGINT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions (user_id);
CREATE INDEX IF NOT EXISTS idx_sessions_expires ON sessions (expires_at);

CREATE TABLE IF NOT EXISTS devices (
    id TEXT PRIMARY KEY,
    owner_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    installation TEXT NOT NULL,
    name TEXT NOT NULL,
    presence TEXT,
    memory_key TEXT NOT NULL DEFAULT '',
    last_seen BIGINT,
    confirmation_id TEXT,
    requested_at BIGINT,
    confirmed_at BIGINT,
    push_provider TEXT NOT NULL DEFAULT '',
    push_token TEXT NOT NULL DEFAULT '',
    push_wake_at BIGINT,
    UNIQUE (owner_id, installation)
);

CREATE INDEX IF NOT EXISTS idx_devices_owner_presence ON devices (owner_id, presence);

CREATE TABLE IF NOT EXISTS memory_access (
    id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    lease TEXT NOT NULL,
    client_key TEXT NOT NULL DEFAULT '',
    client_session_key TEXT NOT NULL REFERENCES sessions(session_key) ON DELETE CASCADE,
    UNIQUE (device_id, lease, client_session_key)
);

CREATE INDEX IF NOT EXISTS idx_memory_access_session ON memory_access (client_session_key);

CREATE TABLE IF NOT EXISTS review_listeners (
    id BIGSERIAL PRIMARY KEY,
    device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
    digest TEXT NOT NULL UNIQUE
);

CREATE INDEX IF NOT EXISTS idx_review_listeners_device ON review_listeners (device_id);
