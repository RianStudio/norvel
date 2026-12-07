use argon2::password_hash::{PasswordHash, PasswordHasher, PasswordVerifier, SaltString, rand_core::OsRng};
use argon2::Argon2;
use base64::Engine as _;
use base64::engine::general_purpose::{STANDARD, URL_SAFE_NO_PAD};
use hmac::Hmac;
use pbkdf2::pbkdf2_hmac;
use rand::RngCore;
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;

const MIN_PASSWORD_LEN: usize = 12;
const MAX_PASSWORD_LEN: usize = 1024;
const MAX_USERNAME_LEN: usize = 32;
const MIN_USERNAME_LEN: usize = 3;

const COMMON_WEAK_PASSWORDS: &[&str] = &[
    "password1234",
    "123456789012",
    "1234567890123",
    "qwertyuiop12",
    "qwerty123456",
    "admin1234567",
    "letmein12345",
    "welcome12345",
    "changeme1234",
    "norvel1234",
    "000000000000",
    "111111111111",
    "aaaaaaaaaaaa",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PasswordCheck {
    Valid,
    ValidNeedsUpgrade,
    Invalid,
}

pub fn is_valid_username(username: &str) -> bool {
    let len = username.len();
    if !(MIN_USERNAME_LEN..=MAX_USERNAME_LEN).contains(&len) {
        return false;
    }
    username
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b'-'))
}

pub fn validate_password(password: &str, username: &str) -> Result<(), &'static str> {
    let char_len = password.chars().count();
    if char_len < MIN_PASSWORD_LEN {
        return Err("This password is too short. It must contain at least 12 characters.");
    }
    if char_len > MAX_PASSWORD_LEN {
        return Err("This password is too long.");
    }
    if password.chars().all(|c| c.is_ascii_digit()) {
        return Err("This password is entirely numeric.");
    }
    let lower_pw = password.to_ascii_lowercase();
    if COMMON_WEAK_PASSWORDS.contains(&lower_pw.as_str()) {
        return Err("This password is too common.");
    }
    let lower_user = username.trim().to_ascii_lowercase();
    if lower_user.len() >= 3
        && (lower_pw == lower_user || lower_pw.contains(&lower_user) && lower_user.len() * 2 >= lower_pw.len())
    {
        return Err("The password is too similar to the username.");
    }
    Ok(())
}

pub fn hash_password(password: &str) -> Result<String, String> {
    let salt = SaltString::generate(&mut OsRng);
    Argon2::default()
        .hash_password(password.as_bytes(), &salt)
        .map(|h| h.to_string())
        .map_err(|e| format!("failed to hash password: {e}"))
}

pub fn verify_password(password: &str, stored_hash: &str) -> PasswordCheck {
    if stored_hash.starts_with("$argon2") {
        let Ok(parsed) = PasswordHash::new(stored_hash) else {
            return PasswordCheck::Invalid;
        };
        if Argon2::default().verify_password(password.as_bytes(), &parsed).is_ok() {
            PasswordCheck::Valid
        } else {
            PasswordCheck::Invalid
        }
    } else if let Some(rest) = stored_hash.strip_prefix("pbkdf2_sha256$") {
        verify_django_pbkdf2_sha256(password, rest)
    } else {
        PasswordCheck::Invalid
    }
}

fn verify_django_pbkdf2_sha256(password: &str, rest: &str) -> PasswordCheck {
    let mut parts = rest.split('$');
    let (Some(iter_str), Some(salt), Some(digest_b64), None) =
        (parts.next(), parts.next(), parts.next(), parts.next())
    else {
        return PasswordCheck::Invalid;
    };
    let Ok(iterations) = iter_str.parse::<u32>() else {
        return PasswordCheck::Invalid;
    };
    if iterations == 0 || iterations > 10_000_000 {
        return PasswordCheck::Invalid;
    }
    let Ok(expected) = STANDARD.decode(digest_b64) else {
        return PasswordCheck::Invalid;
    };
    if expected.len() != 32 {
        return PasswordCheck::Invalid;
    }
    let mut derived = [0u8; 32];
    pbkdf2_hmac::<Sha256>(password.as_bytes(), salt.as_bytes(), iterations, &mut derived);
    if derived.ct_eq(expected.as_slice()).into() {
        PasswordCheck::ValidNeedsUpgrade
    } else {
        PasswordCheck::Invalid
    }
}

pub fn random_token() -> String {
    let mut bytes = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    URL_SAFE_NO_PAD.encode(bytes)
}

pub fn sha256_hex(input: &[u8]) -> String {
    hex::encode(Sha256::digest(input))
}

pub fn constant_time_str_eq(a: &str, b: &str) -> bool {
    a.len() == b.len() && bool::from(a.as_bytes().ct_eq(b.as_bytes()))
}

#[allow(dead_code)]
fn _ensure_hmac_linked() -> usize {
    core::mem::size_of::<Hmac<Sha256>>()
}
