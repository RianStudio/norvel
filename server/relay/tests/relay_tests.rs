use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use chrono::{Datelike, Duration as ChronoDuration, Utc};
use rcgen::{BasicConstraints, CertificateParams, DnType, IsCa, KeyPair, SanType, date_time_ymd};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, ServerName};
use rustls::{ClientConfig, RootCertStore, ServerConfig};
use norvel_relay::broker::Broker;
use norvel_relay::certs::{check_certificates, parse_single_public_leaf_cert};
use norvel_relay::origin::Origin;
use sha2::{Digest, Sha256};
use std::fs;
use std::io::Cursor;
use std::net::{IpAddr, Ipv4Addr};
use std::os::unix::fs::PermissionsExt;
use std::process::Command;
use std::sync::Arc;
use std::time::Duration;
use tempfile::TempDir;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use tokio_rustls::{TlsAcceptor, TlsConnector, client::TlsStream as ClientTlsStream};

fn gen_cert(
    sans: Vec<SanType>,
    is_ca: bool,
    not_before_offset_days: i64,
    not_after_offset_days: i64,
) -> (String, CertificateDer<'static>, PrivateKeyDer<'static>) {
    let key_pair = KeyPair::generate().expect("keypair");
    let mut params = CertificateParams::default();
    params.subject_alt_names = sans;
    params.distinguished_name.push(DnType::CommonName, "norvel-test");
    if is_ca {
        params.is_ca = IsCa::Ca(BasicConstraints::Unconstrained);
    } else {
        params.is_ca = IsCa::NoCa;
    }
    let now = Utc::now();
    let nb = now + ChronoDuration::days(not_before_offset_days);
    let na = now + ChronoDuration::days(not_after_offset_days);
    params.not_before = date_time_ymd(nb.year(), nb.month() as u8, nb.day() as u8);
    params.not_after = date_time_ymd(na.year(), na.month() as u8, na.day() as u8);

    let cert = params.self_signed(&key_pair).expect("self signed");
    let pem = cert.pem();
    let der = CertificateDer::from(cert.der().to_vec());
    let key_der = rustls_pemfile::private_key(&mut Cursor::new(key_pair.serialize_pem()))
        .expect("parse key")
        .expect("key");
    (pem, der, key_der)
}

#[test]
fn origin_parse_accepts_and_rejects() {
    let ok_cases = [
        ("https://relay.example", "https://relay.example", "relay.example"),
        ("https://relay.example/", "https://relay.example", "relay.example"),
        ("https://relay.example:8444", "https://relay.example:8444", "relay.example"),
        ("https://192.0.2.5:8444", "https://192.0.2.5:8444", "192.0.2.5"),
        ("https://[fd00::1]:8444", "https://[fd00::1]:8444", "fd00::1"),
    ];
    for (raw, expected_norm, expected_host) in ok_cases {
        let parsed = Origin::parse(raw).unwrap_or_else(|e| panic!("failed {raw}: {e}"));
        assert_eq!(parsed.as_str(), expected_norm);
        assert_eq!(parsed.host(), expected_host);
    }

    let bad_cases = [
        "http://relay.example",
        "https://user@relay.example",
        "https://relay.example/path",
        "https://relay.example?x=1",
        "https://relay.example#frag",
        "https://relay.example:",
        "https://relay.example:0",
        "https://relay.example:70000",
        "https://fd00::1",
        "https://[192.0.2.1]",
        "https://relay.123",
    ];
    for bad in bad_cases {
        assert!(Origin::parse(bad).is_err(), "expected {bad} to fail");
    }
}

#[test]
fn certificate_and_public_leaf_validation() {
    let dir = TempDir::new().expect("tempdir");
    let (valid_pem, valid_der, _) = gen_cert(
        vec![
            SanType::DnsName("relay.example".try_into().unwrap()),
            SanType::DnsName("*.sub.example".try_into().unwrap()),
            SanType::IpAddress(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 50))),
        ],
        false,
        -1,
        10,
    );
    check_certificates(
        std::slice::from_ref(&valid_der),
        Utc::now(),
        &[
            "https://relay.example:8444".to_string(),
            "https://api.sub.example".to_string(),
            "https://192.168.1.50".to_string(),
        ],
    )
    .expect("valid cert matches origins");

    assert!(check_certificates(
        &[valid_der],
        Utc::now(),
        &["https://wrong.example".to_string()]
    )
    .is_err());

    let (_, expired_der, _) = gen_cert(
        vec![SanType::DnsName("relay.example".try_into().unwrap())],
        false,
        -10,
        -1,
    );
    assert!(check_certificates(&[expired_der], Utc::now(), &[]).is_err());

    let (_, future_der, _) = gen_cert(
        vec![SanType::DnsName("relay.example".try_into().unwrap())],
        false,
        2,
        10,
    );
    assert!(check_certificates(&[future_der], Utc::now(), &[]).is_err());

    let cert_path = dir.path().join("leaf.pem");
    fs::write(&cert_path, &valid_pem).unwrap();
    assert!(parse_single_public_leaf_cert(&cert_path, "relay.example").is_ok());
    assert!(parse_single_public_leaf_cert(&cert_path, "other.example").is_err());

    let (ca_pem, _, _) = gen_cert(
        vec![SanType::DnsName("relay.example".try_into().unwrap())],
        true,
        -1,
        10,
    );
    let ca_path = dir.path().join("ca.pem");
    fs::write(&ca_path, &ca_pem).unwrap();
    assert!(parse_single_public_leaf_cert(&ca_path, "relay.example").is_err());

    let multi_path = dir.path().join("multi.pem");
    fs::write(&multi_path, format!("{valid_pem}\n{valid_pem}")).unwrap();
    assert!(parse_single_public_leaf_cert(&multi_path, "relay.example").is_err());

    let hdr_path = dir.path().join("hdr.pem");
    let with_hdr = valid_pem.replace(
        "-----BEGIN CERTIFICATE-----\n",
        "-----BEGIN CERTIFICATE-----\nProc-Type: 4,ENCRYPTED\n",
    );
    fs::write(&hdr_path, with_hdr).unwrap();
    assert!(parse_single_public_leaf_cert(&hdr_path, "relay.example").is_err());
}

#[test]
fn broker_route_config_validation() {
    let valid_d = hex::encode(Sha256::digest(b"dev1"));
    let valid_c = hex::encode(Sha256::digest(b"cli1"));
    let ok_json = format!(r#"[{{"device_sha256":"{valid_d}","client_sha256":["{valid_c}"]}}]"#);
    assert!(Broker::from_reader(ok_json.as_bytes()).is_ok());

    let bad_cases = [
        "[]".to_string(),
        format!(r#"[{{"device_sha256":"{valid_d}","client_sha256":[]}}]"#),
        format!(r#"[{{"device_sha256":"{valid_d}","client_sha256":["{valid_c}"],"extra":1}}]"#),
        r#"[{"device_sha256":"not-hex","client_sha256":["abcd"]}]"#.to_string(),
        format!(r#"[{{"device_sha256":"{valid_d}","client_sha256":["{valid_d}"]}}]"#),
    ];
    for case in bad_cases {
        assert!(Broker::from_reader(case.as_bytes()).is_err(), "expected failure for {case}");
    }
}

async fn connect_tls(addr: std::net::SocketAddr, cert_der: &CertificateDer<'static>) -> ClientTlsStream<TcpStream> {
    let mut roots = RootCertStore::empty();
    roots.add(cert_der.clone()).expect("add root");
    let cfg = ClientConfig::builder()
        .with_root_certificates(roots)
        .with_no_client_auth();
    let connector = TlsConnector::from(Arc::new(cfg));
    let tcp = TcpStream::connect(addr).await.expect("tcp connect");
    connector
        .connect(ServerName::try_from("127.0.0.1").unwrap(), tcp)
        .await
        .expect("tls connect")
}

async fn read_http_head(reader: &mut BufReader<ClientTlsStream<TcpStream>>) -> String {
    let mut head = String::new();
    loop {
        let mut line = String::new();
        let n = reader.read_line(&mut line).await.expect("read line");
        if n == 0 {
            break;
        }
        head.push_str(&line);
        if line == "\r\n" || line == "\n" {
            break;
        }
    }
    head
}

#[allow(deprecated)]
#[tokio::test]
async fn tls_broker_e2e_and_negative_paths() {
    let _ = rustls::crypto::ring::default_provider().install_default();

    let (_, cert_der, key_der) = gen_cert(
        vec![SanType::IpAddress(IpAddr::V4(Ipv4Addr::LOCALHOST))],
        false,
        -1,
        10,
    );

    let dev1 = URL_SAFE_NO_PAD.encode([1u8; 32]);
    let cli1 = URL_SAFE_NO_PAD.encode([2u8; 32]);
    let dev2 = URL_SAFE_NO_PAD.encode([3u8; 32]);
    let cli2 = URL_SAFE_NO_PAD.encode([4u8; 32]);

    let routes_json = format!(
        r#"[
            {{"device_sha256":"{}","client_sha256":["{}"]}},
            {{"device_sha256":"{}","client_sha256":["{}"]}}
        ]"#,
        hex::encode(Sha256::digest(dev1.as_bytes())),
        hex::encode(Sha256::digest(cli1.as_bytes())),
        hex::encode(Sha256::digest(dev2.as_bytes())),
        hex::encode(Sha256::digest(cli2.as_bytes())),
    );
    let broker = Broker::from_reader(routes_json.as_bytes()).expect("broker");

    let mut tls_cfg = ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(vec![cert_der.clone()], key_der)
        .expect("server cert");
    tls_cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    let acceptor = TlsAcceptor::from(Arc::new(tls_cfg));

    let listener = TcpListener::bind("127.0.0.1:0").await.expect("bind");
    let addr = listener.local_addr().expect("addr");
    let srv_broker = broker.clone();
    let srv_task = tokio::spawn(async move {
        loop {
            let Ok((tcp, _)) = listener.accept().await else {
                break;
            };
            let acceptor = acceptor.clone();
            let b = srv_broker.clone();
            tokio::spawn(async move {
                if let Ok(tls) = acceptor.accept(tcp).await {
                    b.handle_tls_connection(tls).await;
                }
            });
        }
    });

    // 1. Role mismatch -> 403
    {
        let mut s = BufReader::new(connect_tls(addr, &cert_der).await);
        s.get_mut()
            .write_all(
                format!(
                    "GET /v1/device HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {cli1}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
                )
                .as_bytes(),
            )
            .await
            .unwrap();
        let head = read_http_head(&mut s).await;
        assert!(head.starts_with("HTTP/1.1 403"), "got {head}");
    }

    // 2. Missing upgrade -> 400
    {
        let mut s = BufReader::new(connect_tls(addr, &cert_der).await);
        s.get_mut()
            .write_all(
                format!(
                    "GET /v1/connect HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {cli1}\r\n\r\n"
                )
                .as_bytes(),
            )
            .await
            .unwrap();
        let head = read_http_head(&mut s).await;
        assert!(head.starts_with("HTTP/1.1 400"), "got {head}");
    }

    // 3. Client with no device waiting -> 503 after ~500ms
    {
        let mut s = BufReader::new(connect_tls(addr, &cert_der).await);
        s.get_mut()
            .write_all(
                format!(
                    "GET /v1/connect HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {cli1}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
                )
                .as_bytes(),
            )
            .await
            .unwrap();
        let head = read_http_head(&mut s).await;
        assert!(head.starts_with("HTTP/1.1 503"), "got {head}");
    }

    // 4. Device1 waits; duplicate Device1 gets 409; Client2 (other route) gets 503; Client1 bridges bidirectionally!
    let mut dev_stream = BufReader::new(connect_tls(addr, &cert_der).await);
    dev_stream
        .get_mut()
        .write_all(
            format!(
                "GET /v1/device HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {dev1}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
            )
            .as_bytes(),
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(40)).await;

    // Duplicate device1 -> 409
    {
        let mut dup = BufReader::new(connect_tls(addr, &cert_der).await);
        dup.get_mut()
            .write_all(
                format!(
                    "GET /v1/device HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {dev1}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
                )
                .as_bytes(),
            )
            .await
            .unwrap();
        let head = read_http_head(&mut dup).await;
        assert!(head.starts_with("HTTP/1.1 409"), "got {head}");
    }

    // Cross-route isolation: cli2 must NOT pair with dev1
    {
        let mut other = BufReader::new(connect_tls(addr, &cert_der).await);
        other
            .get_mut()
            .write_all(
                format!(
                    "GET /v1/connect HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {cli2}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
                )
                .as_bytes(),
            )
            .await
            .unwrap();
        let head = read_http_head(&mut other).await;
        assert!(head.starts_with("HTTP/1.1 503"), "got {head}");
    }

    // Matching client1 connects -> device sends 0x01 ack -> bidirectional payload
    let mut cli_stream = BufReader::new(connect_tls(addr, &cert_der).await);
    cli_stream
        .get_mut()
        .write_all(
            format!(
                "GET /v1/connect HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {cli1}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
            )
            .as_bytes(),
        )
        .await
        .unwrap();

    let dev_head = read_http_head(&mut dev_stream).await;
    assert!(dev_head.starts_with("HTTP/1.1 101"), "got {dev_head}");
    dev_stream.get_mut().write_all(&[1u8]).await.unwrap();
    dev_stream.get_mut().flush().await.unwrap();

    let cli_head = read_http_head(&mut cli_stream).await;
    assert!(cli_head.starts_with("HTTP/1.1 101"), "got {cli_head}");

    cli_stream.get_mut().write_all(b"hello-device").await.unwrap();
    cli_stream.get_mut().flush().await.unwrap();
    let mut buf = [0u8; 12];
    dev_stream.read_exact(&mut buf).await.unwrap();
    assert_eq!(&buf, b"hello-device");

    dev_stream.get_mut().write_all(b"hello-client").await.unwrap();
    dev_stream.get_mut().flush().await.unwrap();
    let mut rbuf = [0u8; 12];
    cli_stream.read_exact(&mut rbuf).await.unwrap();
    assert_eq!(&rbuf, b"hello-client");

    drop(cli_stream);
    drop(dev_stream);

    // 5. Device disconnects before 0x01 ack -> client receives 503
    let mut flaky_dev = BufReader::new(connect_tls(addr, &cert_der).await);
    flaky_dev
        .get_mut()
        .write_all(
            format!(
                "GET /v1/device HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {dev2}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
            )
            .as_bytes(),
        )
        .await
        .unwrap();
    tokio::time::sleep(Duration::from_millis(40)).await;

    let mut waiting_cli = BufReader::new(connect_tls(addr, &cert_der).await);
    waiting_cli
        .get_mut()
        .write_all(
            format!(
                "GET /v1/connect HTTP/1.1\r\nHost: 127.0.0.1\r\nAuthorization: Bearer {cli2}\r\nConnection: Upgrade\r\nUpgrade: norvel-relay-v1\r\n\r\n"
            )
            .as_bytes(),
        )
        .await
        .unwrap();
    let flaky_head = read_http_head(&mut flaky_dev).await;
    assert!(flaky_head.starts_with("HTTP/1.1 101"));
    drop(flaky_dev);

    let waiting_head = read_http_head(&mut waiting_cli).await;
    assert!(waiting_head.starts_with("HTTP/1.1 503"), "got {waiting_head}");

    srv_task.abort();
}

#[test]
fn relay_init_cli_e2e() {
    let dir = TempDir::new().expect("tempdir");
    let (dev_pem, _, _) = gen_cert(
        vec![SanType::IpAddress(IpAddr::V4(Ipv4Addr::new(192, 168, 1, 42)))],
        false,
        -1,
        10,
    );
    let (rel_pem, _, _) = gen_cert(
        vec![SanType::DnsName("relay.example".try_into().unwrap())],
        false,
        -1,
        10,
    );
    let dev_cert = dir.path().join("dev.pem");
    let rel_cert = dir.path().join("rel.pem");
    fs::write(&dev_cert, dev_pem).unwrap();
    fs::write(&rel_cert, rel_pem).unwrap();

    let bin = env!("CARGO_BIN_EXE_norvel-relay-init");
    let out = Command::new(bin)
        .args([
            "--out",
            dir.path().to_str().unwrap(),
            "--name",
            "Bedroom Pixel",
            "--device-ip",
            "192.168.1.42",
            "--device-cert",
            dev_cert.to_str().unwrap(),
            "--relay-origin",
            "https://relay.example:8444",
            "--relay-cert",
            rel_cert.to_str().unwrap(),
        ])
        .output()
        .expect("run norvel-relay-init");
    assert!(out.status.success(), "stderr: {}", String::from_utf8_lossy(&out.stderr));
    let bundle_dir = std::path::PathBuf::from(String::from_utf8(out.stdout).unwrap().trim());
    assert_eq!(fs::metadata(&bundle_dir).unwrap().permissions().mode() & 0o777, 0o700);
    for sub in ["server", "device", "client"] {
        assert_eq!(
            fs::metadata(bundle_dir.join(sub)).unwrap().permissions().mode() & 0o777,
            0o700
        );
    }

    let props = fs::read_to_string(bundle_dir.join("device/relay.properties")).unwrap();
    let dev_token = props
        .lines()
        .find_map(|l| l.strip_prefix("token="))
        .expect("device token");
    let remote: serde_json::Value =
        serde_json::from_slice(&fs::read(bundle_dir.join("client/remote.json")).unwrap()).unwrap();
    let cli_token = remote["client_token"].as_str().unwrap();
    assert_eq!(remote["name"], "Bedroom Pixel");
    assert_eq!(remote["device_origin"], "https://192.168.1.42:18443");
    assert_eq!(remote["relay_origin"], "https://relay.example:8444");
    assert!(remote["relay_certificate"].as_str().is_some());
    assert!(bundle_dir.join("device/relay-ca.pem").is_file());

    let routes: serde_json::Value =
        serde_json::from_slice(&fs::read(bundle_dir.join("server/routes.json")).unwrap()).unwrap();
    assert_eq!(
        routes[0]["device_sha256"].as_str().unwrap(),
        hex::encode(Sha256::digest(dev_token.as_bytes()))
    );
    assert_eq!(
        routes[0]["client_sha256"][0].as_str().unwrap(),
        hex::encode(Sha256::digest(cli_token.as_bytes()))
    );
    assert_eq!(
        fs::metadata(bundle_dir.join("server/routes.json"))
            .unwrap()
            .permissions()
            .mode()
            & 0o777,
        0o600
    );

    // Reject public IP
    let bad = Command::new(bin)
        .args([
            "--out",
            dir.path().to_str().unwrap(),
            "--name",
            "Bad",
            "--device-ip",
            "8.8.8.8",
            "--device-cert",
            dev_cert.to_str().unwrap(),
            "--relay-origin",
            "https://relay.example",
        ])
        .output()
        .unwrap();
    assert!(!bad.status.success());
}
