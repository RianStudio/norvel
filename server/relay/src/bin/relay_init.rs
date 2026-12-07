use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use rand::RngCore;
use norvel_relay::certs::parse_single_public_leaf_cert;
use norvel_relay::origin::Origin;
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::env;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::net::IpAddr;
use std::os::unix::fs::{OpenOptionsExt, PermissionsExt};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

#[derive(Default)]
struct Options {
    out: Option<PathBuf>,
    name: String,
    device_ip: String,
    device_cert: Option<PathBuf>,
    relay_origin: String,
    relay_cert: Option<PathBuf>,
}

fn usage() {
    eprintln!(
        "usage: norvel-relay-init --out DIR --name NAME --device-ip IP --device-cert PATH --relay-origin ORIGIN [--relay-cert PATH]"
    );
}

fn parse_args() -> Result<Options, i32> {
    let mut o = Options::default();
    let raw: Vec<String> = env::args().skip(1).collect();
    let mut i = 0;
    while i < raw.len() {
        let flag = &raw[i];
        let (name, inline_val) = if let Some(rest) = flag.strip_prefix("--") {
            match rest.split_once('=') {
                Some((n, v)) => (n, Some(v.to_string())),
                None => (rest, None),
            }
        } else if let Some(rest) = flag.strip_prefix('-') {
            match rest.split_once('=') {
                Some((n, v)) => (n, Some(v.to_string())),
                None => (rest, None),
            }
        } else {
            usage();
            return Err(2);
        };
        let mut take_val = || -> Result<String, i32> {
            if let Some(v) = inline_val.clone() {
                return Ok(v);
            }
            i += 1;
            if i >= raw.len() {
                usage();
                return Err(2);
            }
            Ok(raw[i].clone())
        };
        match name {
            "out" => o.out = Some(PathBuf::from(take_val()?)),
            "name" => o.name = take_val()?,
            "device-ip" => o.device_ip = take_val()?,
            "device-cert" => o.device_cert = Some(PathBuf::from(take_val()?)),
            "relay-origin" => o.relay_origin = take_val()?,
            "relay-cert" => o.relay_cert = Some(PathBuf::from(take_val()?)),
            "help" | "h" => {
                usage();
                return Err(0);
            }
            _ => {
                usage();
                return Err(2);
            }
        }
        i += 1;
    }
    Ok(o)
}

fn is_valid_display_name(name: &str) -> bool {
    if name.trim().is_empty() {
        return false;
    }
    if name.encode_utf16().count() > 64 {
        return false;
    }
    !name.chars().any(|c| c.is_control() || is_format_char(c))
}

fn is_format_char(c: char) -> bool {
    matches!(
        c as u32,
        0x200B..=0x200F | 0x202A..=0x202E | 0x2060..=0x206F | 0xFEFF
    )
}

fn is_private_ipv4(ip: &IpAddr) -> bool {
    let IpAddr::V4(v4) = ip else {
        return false;
    };
    v4.is_private()
}

fn gen_token() -> String {
    let mut secret = [0u8; 32];
    rand::thread_rng().fill_bytes(&mut secret);
    URL_SAFE_NO_PAD.encode(secret)
}

fn write_private_file(path: &Path, bytes: &[u8]) -> Result<(), String> {
    let mut f = OpenOptions::new()
        .write(true)
        .create_new(true)
        .mode(0o600)
        .open(path)
        .map_err(|e| e.to_string())?;
    f.write_all(bytes).map_err(|e| e.to_string())
}

fn provision(o: Options) -> Result<PathBuf, String> {
    let Some(parent) = o.out.filter(|p| !p.as_os_str().is_empty()) else {
        return Err("provide an output parent and a valid device display name (up to 64 UTF-16 units)".to_string());
    };
    if !is_valid_display_name(&o.name) {
        return Err("provide an output parent and a valid device display name (up to 64 UTF-16 units)".to_string());
    }
    let ip: IpAddr = o
        .device_ip
        .parse()
        .map_err(|_| "device-ip must be a private IPv4 address".to_string())?;
    if !is_private_ipv4(&ip) {
        return Err("device-ip must be a private IPv4 address".to_string());
    }
    let origin = Origin::parse(&o.relay_origin)?;
    let device_cert_path = o
        .device_cert
        .ok_or_else(|| "device certificate path is required".to_string())?;
    let device_leaf = parse_single_public_leaf_cert(&device_cert_path, &ip.to_string())
        .map_err(|e| format!("device certificate: {e}"))?;

    let device_token = gen_token();
    let client_token = gen_token();

    let mut profile = BTreeMap::new();
    profile.insert("name", o.name);
    profile.insert("device_origin", format!("https://{ip}:18443"));
    profile.insert("device_certificate", device_leaf);
    profile.insert("relay_origin", origin.as_str().to_string());
    profile.insert("client_token", client_token.clone());

    let mut files: Vec<(&str, Vec<u8>)> = Vec::new();
    files.push((
        "device/relay.properties",
        format!("origin={}\ntoken={}\n", origin.as_str(), device_token).into_bytes(),
    ));

    if let Some(relay_cert_path) = o.relay_cert {
        let leaf = parse_single_public_leaf_cert(&relay_cert_path, origin.host())
            .map_err(|e| format!("relay certificate: {e}"))?;
        files.push(("device/relay-ca.pem", leaf.as_bytes().to_vec()));
        profile.insert("relay_certificate", leaf);
    }

    let remote_json = serde_json::to_vec_pretty(&profile).map_err(|e| e.to_string())?;
    files.push(("client/remote.json", remote_json));

    let dev_digest = hex::encode(Sha256::digest(device_token.as_bytes()));
    let cli_digest = hex::encode(Sha256::digest(client_token.as_bytes()));
    let routes_json =
        format!("[{{\"device_sha256\":\"{dev_digest}\",\"client_sha256\":[\"{cli_digest}\"]}}]\n");
    files.push(("server/routes.json", routes_json.into_bytes()));

    let mut suffix = [0u8; 6];
    rand::thread_rng().fill_bytes(&mut suffix);
    let dir = parent.join(format!("norvel-relay-{}", hex::encode(suffix)));
    fs::create_dir(&dir).map_err(|e| e.to_string())?;
    if let Err(err) = (|| -> Result<(), String> {
        fs::set_permissions(&dir, fs::Permissions::from_mode(0o700))
            .map_err(|e| e.to_string())?;
        for role in ["server", "device", "client"] {
            let sub = dir.join(role);
            fs::create_dir(&sub).map_err(|e| e.to_string())?;
            fs::set_permissions(&sub, fs::Permissions::from_mode(0o700))
                .map_err(|e| e.to_string())?;
        }
        for (rel, data) in files {
            write_private_file(&dir.join(rel), &data)?;
        }
        Ok(())
    })() {
        let _ = fs::remove_dir_all(&dir);
        return Err(err);
    }
    Ok(dir)
}

fn main() -> ExitCode {
    let opts = match parse_args() {
        Ok(o) => o,
        Err(code) => return ExitCode::from(code as u8),
    };
    match provision(opts) {
        Ok(dir) => {
            println!("{}", dir.display());
            ExitCode::SUCCESS
        }
        Err(err) => {
            eprintln!("{err}");
            ExitCode::FAILURE
        }
    }
}
