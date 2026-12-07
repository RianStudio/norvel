# Norvel Central Relay

Both the device and client connect outbound to the relay. The relay authenticates connection credentials and splices the two endpoints sharing the same route. Endpoints still complete an inner HTTPS handshake using the device certificate, while pairing, authorization, revocation, and memory operations use the original device APIs.

## Running Locally

Run `cargo build --release --package norvel-relay` in `server/` or this directory (producing both `norvel-relay` and `norvel-relay-init`). Prepare the relay's TLS certificate and private key, one random device credential per device, and one distinct random credential per allowed client. Each credential uses 32 cryptographic random bytes encoded as unpadded Base64URL; compute the SHA-256 lowercase hex digest of those 43 ASCII characters for the server config. Credentials must be unique across devices and roles.

```json
[{"device_sha256":"<SHA-256 digest of device access credential>","client_sha256":["<SHA-256 digest of client access credential>"]}]
```

```sh
cargo run --manifest-path ../Cargo.toml --package norvel-relay --bin norvel-relay -- \
  --routes /path/to/routes.json --cert /path/to/relay-cert.pem --key /path/to/relay-key.pem
```

Appending `--check` (or `-check`) to the same command pre-validates candidate files while the live service keeps running. The check verifies route schema, digest uniqueness, certificate/key matching, and whether every certificate in the chain is currently within its validity period. It exits 0 on success and non-zero on failure.

When rotating certificates, pass the actual HTTPS origins configured on devices and clients using `--check-origin` (once per origin); this flag immediately enters preflight mode. The check extracts each origin's hostname or IP and verifies it against the server leaf certificate's SANs, reporting failed arguments in order. Network reachability and client trust chains must still be verified at connection time.

By default, the relay listens only on `127.0.0.1:8444`. Runtime flags and env vars include `--max-conns` / `NORVEL_RELAY_MAX_CONNS` (default `4096`), `--offer-ttl`, `--request-ttl`, `--log-format json|compact`, and graceful `SIGTERM`/`SIGINT` connection draining. Updating routes takes effect on restart; the server maintains no business database.

## Generating the First Route

Run the command below in `server/relay` on an admin workstation. Replace the sample device IP with the private IPv4 address in the device's public leaf certificate, and replace the relay origin with an HTTPS origin reachable by both device and client. If the relay uses a system-trusted certificate, run directly; for a private certificate, append `--relay-cert /path/to/relay-leaf.pem` (certificate flags accept a single public leaf certificate). TLS private keys for the device and relay stay on their respective endpoints.

```sh
mkdir -p -m 700 "$HOME/.config/norvel-relay"
cargo run --manifest-path ../Cargo.toml --package norvel-relay --bin norvel-relay-init -- \
  --out "$HOME/.config/norvel-relay" \
  --name 'Home Norvel' --device-ip 192.0.2.8 \
  --device-cert /path/to/device-leaf.pem \
  --relay-origin https://relay.example.org:8444
```

When the relay uses an IPv6 literal, retain square brackets in the HTTPS origin (e.g. `--relay-origin 'https://[2001:db8::10]:8444'`), substituting the actual address and ensuring the certificate's IP SAN includes it. Pass the private IPv4 matching the device certificate for `--device-ip`.

On success, the tool prints only the new output directory path. Each run generates fresh device and client credentials; distribute the files from the same run to their respective endpoints over trusted channels.

| File | Recipient & Purpose |
| --- | --- |
| `server/routes.json` | Relay admin. Digest table for the first route; NAS containers read `config/routes.json`. When adding routes later, append new entries to the existing file while preserving prior entries, then restart the relay |
| `device/relay.properties`, optional `device/relay-ca.pem` | Android device owner. Place in the debug app's `no_backup/pairing/` alongside the device's existing identity config |
| `client/remote.json` | Android client user. Import via "Import Central Server Config", then compare pairing digits with the device owner |

The output directory on the admin workstation is owner-only, with file mode `0600`. Set container-mounted file permissions per the next section.

## NAS Docker Offline Build Bundle

On a dev machine with a Rust toolchain and cached dependencies, enter `server/relay` and package for the NAS CPU architecture (`amd64` for x86_64 NAS; `arm64` for ARM64 hosts):

```sh
mkdir -p dist
./package-nas.sh amd64 > dist/norvel-relay-amd64.tar.gz
```

Extract the bundle into a dedicated directory on the NAS. It includes Rust sources, vendored `vendor/` crates, `.cargo/config.toml`, `Dockerfile`, Compose config, and `.dockerignore`. The multi-stage Docker build compiles a minimal unprivileged image completely offline on the NAS. Create `config/` in the extracted directory with only the three files below. The container runs as UID/GID 65532 and needs traverse permission on the directory and read permission on the three files (e.g., group `65532`, directory mode `0750`, file mode `0640`).

| File | Contents |
| --- | --- |
| `config/routes.json` | Device and client access credential digest table described above |
| `config/relay-cert.pem` | Relay HTTPS certificate chain; leaf SAN must cover hostnames/IPs configured on both ends |
| `config/relay-key.pem` | Private key matching the relay certificate |

Run the following in the extracted directory. By default the port binds only to the NAS loopback address for local verification:

```sh
docker compose up -d --build
docker compose ps
```

For home-network access, set `RELAY_BIND_IP=192.0.2.10` in `.env` in the same directory and re-apply via `docker compose up -d`. The host port defaults to 8444 (`RELAY_PORT`). Device `origin` and client `relay_origin` must use reachable HTTPS origins matching the relay certificate. After updating certificates or routes, pre-validate in the same directory—replacing sample origins with actual origins (pass once if identical)—so the temporary container checks candidate files as the relay user before restarting:

```sh
docker compose run --rm --no-deps relay \
  -check-origin 'https://relay.example.org:8444' \
  -check-origin 'https://[2001:db8::10]:8444' && docker compose restart relay
```

Use `docker compose down` to stop and remove the container and network while keeping config files on the NAS.

## Android Debug Device

Configure the device's own TLS certificate, private key, and LAN address as usual. Place `relay.properties` in the same app-private `no_backup/pairing/` directory, where `origin` is the relay HTTPS origin and `token` is this device's access credential. The relay certificate is validated against the system trust store by default, or put a private test CA in `relay-ca.pem`. Hostname verification must pass; device and relay TLS private keys stay separate.

```properties
origin=https://relay.example.org:8444
token=<device access credential>
```

When only remote access is needed, tap "Pair via Central Server" on the debug home screen; the configured device IP is still used to verify the device certificate and inner HTTPS requests and need not be assigned to an active interface. To accept direct LAN connections simultaneously, tap "LAN Dev Testing" and then "Enable Remote Relay". Config failures show a prompt, and explicit credential rejection or certificate validation errors halt retries until pairing is restarted after fixing config. On transient network drops, the device reconnects automatically while in the foreground. Leaving the foreground or stopping pairing closes both waiting connections and active tunnels. [Pairing Setup](../../docs/VERIFICATION.md) · [Wire Protocol](../../protocols/RELAY_V1.md)
