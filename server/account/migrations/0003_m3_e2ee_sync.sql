CREATE TABLE IF NOT EXISTS sync_vault_meta (
    user_id BIGINT PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    kdf_alg TEXT NOT NULL,
    kdf_salt BYTEA NOT NULL,
    kdf_params_json TEXT NOT NULL,
    key_check BYTEA NOT NULL,
    key_check_nonce BYTEA NOT NULL,
    vault_version BIGINT NOT NULL DEFAULT 0,
    updated_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS sync_records (
    user_id BIGINT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    version BIGINT NOT NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    ciphertext BYTEA NOT NULL,
    nonce BYTEA NOT NULL,
    source_device_id TEXT NOT NULL DEFAULT '',
    updated_at BIGINT NOT NULL,
    PRIMARY KEY (user_id, entity_type, entity_id)
);

CREATE INDEX IF NOT EXISTS idx_sync_records_user_version
    ON sync_records (user_id, version ASC);
