use crate::origin::Origin;
use chrono::{DateTime, Utc};
use rustls::pki_types::{CertificateDer, PrivateKeyDer};
use std::fs::File;
use std::io::{BufReader, Read};
use std::net::IpAddr;
use std::path::Path;
use x509_parser::extensions::GeneralName;
use x509_parser::prelude::*;

pub fn load_identity(
    cert_path: &Path,
    key_path: &Path,
) -> Result<(Vec<CertificateDer<'static>>, PrivateKeyDer<'static>), String> {
    let cert_file = File::open(cert_path)
        .map_err(|_| "cannot load relay TLS certificate and matching private key".to_string())?;
    let mut cert_reader = BufReader::new(cert_file);
    let certs: Vec<_> = rustls_pemfile::certs(&mut cert_reader)
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| "cannot load relay TLS certificate and matching private key".to_string())?;
    if certs.is_empty() {
        return Err("cannot load relay TLS certificate and matching private key".to_string());
    }

    let key_file = File::open(key_path)
        .map_err(|_| "cannot load relay TLS certificate and matching private key".to_string())?;
    let mut key_reader = BufReader::new(key_file);
    let key = rustls_pemfile::private_key(&mut key_reader)
        .map_err(|_| "cannot load relay TLS certificate and matching private key".to_string())?
        .ok_or_else(|| "cannot load relay TLS certificate and matching private key".to_string())?;

    // Validate cert & key match via rustls builder before serving
    let _ = rustls::ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs.clone(), key.clone_key())
        .map_err(|_| "cannot load relay TLS certificate and matching private key".to_string())?;

    Ok((certs, key))
}

pub fn check_certificates(
    chain: &[CertificateDer<'_>],
    now: DateTime<Utc>,
    origins: &[String],
) -> Result<(), String> {
    if chain.is_empty() {
        return Err("missing server certificate".to_string());
    }
    let now_ts = now.timestamp();
    let mut leaf: Option<X509Certificate<'_>> = None;
    for (i, der) in chain.iter().enumerate() {
        let (_, cert) = X509Certificate::from_der(der.as_ref())
            .map_err(|_| format!("invalid certificate at chain index {i}"))?;
        let nb = cert.validity().not_before.timestamp();
        let na = cert.validity().not_after.timestamp();
        if now_ts < nb {
            return Err(format!("certificate at chain index {i} is not yet valid"));
        }
        if now_ts > na {
            return Err(format!("certificate at chain index {i} has expired"));
        }
        if i == 0 {
            leaf = Some(cert);
        }
    }
    let leaf = leaf.ok_or_else(|| "missing server certificate".to_string())?;
    for (i, raw) in origins.iter().enumerate() {
        let origin = Origin::parse(raw).map_err(|e| format!("origin {}: {e}", i + 1))?;
        if !cert_matches_host(&leaf, origin.host()) {
            return Err(format!(
                "origin {}: server certificate does not match host",
                i + 1
            ));
        }
    }
    Ok(())
}

pub fn parse_single_public_leaf_cert(path: &Path, expected_host: &str) -> Result<String, String> {
    let f = File::open(path).map_err(|e| e.to_string())?;
    let mut data = Vec::new();
    f.take(16385)
        .read_to_end(&mut data)
        .map_err(|e| e.to_string())?;
    if data.len() > 16384 {
        return Err("expected one public PEM certificate (up to 16 KiB)".to_string());
    }
    let text = std::str::from_utf8(&data)
        .map_err(|_| "expected one public PEM certificate (up to 16 KiB)".to_string())?;
    let trimmed = text.trim();
    if !trimmed.starts_with("-----BEGIN CERTIFICATE-----")
        || trimmed.matches("-----BEGIN ").count() != 1
        || !trimmed.ends_with("-----END CERTIFICATE-----")
        || trimmed.lines().any(|line| line.contains(':'))
    {
        return Err("expected one public PEM certificate (up to 16 KiB)".to_string());
    }
    let (rem, pem_obj) = x509_parser::pem::parse_x509_pem(trimmed.as_bytes())
        .map_err(|_| "expected one public PEM certificate (up to 16 KiB)".to_string())?;
    if !rem.iter().all(|b| b.is_ascii_whitespace()) || pem_obj.label != "CERTIFICATE" {
        return Err("expected one public PEM certificate (up to 16 KiB)".to_string());
    }
    let (_, cert) = X509Certificate::from_der(&pem_obj.contents)
        .map_err(|_| "expected a currently valid leaf certificate".to_string())?;
    let now_ts = Utc::now().timestamp();
    if cert.is_ca()
        || now_ts < cert.validity().not_before.timestamp()
        || now_ts > cert.validity().not_after.timestamp()
    {
        return Err("expected a currently valid leaf certificate".to_string());
    }
    if !cert_matches_host(&cert, expected_host) {
        return Err("certificate does not match the configured host".to_string());
    }
    Ok(format!("{trimmed}\n"))
}

pub fn cert_matches_host(cert: &X509Certificate<'_>, host: &str) -> bool {
    let Ok(Some(san_ext)) = cert.subject_alternative_name() else {
        return false;
    };
    let parsed_ip = host.parse::<IpAddr>().ok();
    for name in &san_ext.value.general_names {
        match (name, parsed_ip) {
            (GeneralName::IPAddress(bytes), Some(target_ip)) => match (bytes.len(), target_ip) {
                (4, IpAddr::V4(v4)) if bytes == &v4.octets() => return true,
                (16, IpAddr::V6(v6)) if bytes == &v6.octets() => return true,
                _ => {}
            },
            (GeneralName::DNSName(dns), None) if dns_matches(dns, host) => {
                return true;
            }
            _ => {}
        }
    }
    false
}

fn dns_matches(pattern: &str, host: &str) -> bool {
    let pat = pattern.trim_end_matches('.').to_ascii_lowercase();
    let h = host.trim_end_matches('.').to_ascii_lowercase();
    if let Some(rest_pat) = pat.strip_prefix("*.") {
        if let Some((_, rest_host)) = h.split_once('.') {
            return !rest_pat.contains('*') && rest_pat == rest_host;
        }
        false
    } else {
        pat == h
    }
}
