use crate::store::{ImportBundle, ImportDevice, ImportReviewListener, ImportUser};
use rusqlite::{Connection, OptionalExtension, params};
use std::path::Path;
use uuid::Uuid;

fn table_exists(conn: &Connection, table: &str) -> Result<bool, String> {
    let found: Option<i64> = conn
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?1 LIMIT 1",
            params![table],
            |r| r.get(0),
        )
        .optional()
        .map_err(|e| e.to_string())?;
    Ok(found.is_some())
}

fn normalize_uuid(raw: &str) -> Result<String, String> {
    Uuid::parse_str(raw.trim())
        .map(|u| u.hyphenated().to_string())
        .map_err(|e| format!("invalid UUID {raw}: {e}"))
}

pub fn load_sqlite_bundle(sqlite_path: &Path) -> Result<ImportBundle, String> {
    if !sqlite_path.is_file() {
        return Err(format!("SQLite file not found: {}", sqlite_path.display()));
    }
    let conn = Connection::open(sqlite_path)
        .map_err(|e| format!("failed to open SQLite file {}: {e}", sqlite_path.display()))?;

    let mut users = Vec::new();
    let mut devices = Vec::new();
    let mut review_listeners = Vec::new();

    if table_exists(&conn, "users")? {
        let mut stmt = conn
            .prepare("SELECT id, username, password_hash, is_active FROM users")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(ImportUser {
                    id: r.get(0)?,
                    username: r.get(1)?,
                    password_hash: r.get(2)?,
                    is_active: r.get::<_, i64>(3)? != 0,
                })
            })
            .map_err(|e| e.to_string())?;
        for row in rows {
            users.push(row.map_err(|e| e.to_string())?);
        }

        if table_exists(&conn, "devices")? {
            let mut stmt = conn
                .prepare("SELECT id, owner_id, installation, name, push_provider, push_token FROM devices")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, i64>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, String>(4)?,
                        r.get::<_, String>(5)?,
                    ))
                })
                .map_err(|e| e.to_string())?;
            for row in rows {
                let (raw_id, owner_id, raw_inst, name, push_provider, push_token) =
                    row.map_err(|e| e.to_string())?;
                if let (Ok(id), Ok(installation)) = (normalize_uuid(&raw_id), normalize_uuid(&raw_inst)) {
                    devices.push(ImportDevice {
                        id,
                        owner_id,
                        installation,
                        name,
                        push_provider,
                        push_token,
                    });
                }
            }
        }

        if table_exists(&conn, "review_listeners")? {
            let mut stmt = conn
                .prepare("SELECT id, device_id, digest FROM review_listeners")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((r.get::<_, i64>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?))
                })
                .map_err(|e| e.to_string())?;
            for row in rows {
                let (id, raw_dev, digest) = row.map_err(|e| e.to_string())?;
                if let Ok(device_id) = normalize_uuid(&raw_dev) {
                    review_listeners.push(ImportReviewListener {
                        id,
                        device_id,
                        digest,
                    });
                }
            }
        }
    } else if table_exists(&conn, "auth_user")? {
        let mut stmt = conn
            .prepare("SELECT id, username, password, is_active FROM auth_user")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(ImportUser {
                    id: r.get(0)?,
                    username: r.get(1)?,
                    password_hash: r.get(2)?,
                    is_active: r.get::<_, i64>(3)? != 0,
                })
            })
            .map_err(|e| e.to_string())?;
        for row in rows {
            users.push(row.map_err(|e| e.to_string())?);
        }

        if table_exists(&conn, "accounts_device")? {
            let mut stmt = conn
                .prepare("SELECT id, owner_id, installation, name, push_provider, push_token FROM accounts_device")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, i64>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, String>(3)?,
                        r.get::<_, String>(4)?,
                        r.get::<_, String>(5)?,
                    ))
                })
                .map_err(|e| e.to_string())?;
            for row in rows {
                let (raw_id, owner_id, raw_inst, name, push_provider, push_token) =
                    row.map_err(|e| e.to_string())?;
                if let (Ok(id), Ok(installation)) = (normalize_uuid(&raw_id), normalize_uuid(&raw_inst)) {
                    devices.push(ImportDevice {
                        id,
                        owner_id,
                        installation,
                        name,
                        push_provider,
                        push_token,
                    });
                }
            }
        }

        if table_exists(&conn, "accounts_reviewlistener")? {
            let mut stmt = conn
                .prepare("SELECT id, device_id, digest FROM accounts_reviewlistener")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((r.get::<_, i64>(0)?, r.get::<_, String>(1)?, r.get::<_, String>(2)?))
                })
                .map_err(|e| e.to_string())?;
            for row in rows {
                let (id, raw_dev, digest) = row.map_err(|e| e.to_string())?;
                if let Ok(device_id) = normalize_uuid(&raw_dev) {
                    review_listeners.push(ImportReviewListener {
                        id,
                        device_id,
                        digest,
                    });
                }
            }
        }
    } else {
        return Err("SQLite database has neither Rust `users` nor legacy Django `auth_user` table".to_string());
    }

    Ok(ImportBundle {
        users,
        devices,
        review_listeners,
    })
}
