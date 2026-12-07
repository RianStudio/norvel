# Central Relay Access v1

Each role initiates a TLS 1.2+ connection to the configured relay, verifies the certificate and hostname, and speaks HTTP/1.1. The device opens `GET /v1/device` for each standby channel, while the client opens `GET /v1/connect`. Neither request carries a body, and both send the headers below. The relay selects the preconfigured logical device from the credential; endpoints cannot specify arbitrary forwarding targets.

```http
Authorization: Bearer <relay access credential for this role>
Connection: Upgrade
Upgrade: norvel-relay-v1
```

1. The device waits up to 30 seconds. If no client requests arrive, the relay returns 204 and the device may reconnect. Each route allows one waiting device connection at a time; duplicate occupancy returns 409.
2. When an authorized client requests connection, the relay matches the route and returns 101 with the upgrade protocol above to the device. Once the device is ready to accept the inner TLS connection, it writes a single byte `0x01` over the outer TLS stream. The client receives 101 only after the device confirms readiness. A new outbound connection can immediately wait for the next request.
3. The client performs an inner TLS handshake toward the original device over that stream, verifying its public leaf certificate, fingerprint, and certificate SAN/IP. Inner `Host` and `Origin` still target the device. Allowlisting, pairing confirmation, scopes, and memory receipts remain handled by the device. One tunnel carries one device HTTP request.
4. Mismatched role or unknown credential returns 403. No waiting device or missing device confirmation within 3 seconds returns 503. If the device disconnects before confirming or sends an invalid readiness byte, the relay immediately returns 503. Connection handoff allows a 500 ms grace gap. Matched tunnels live at most 15 seconds, and disconnecting either end closes both sides. The relay never replays requests; when a receipt is ambiguous, the client verifies the original request per the Memory Protocol.

The relay observes connection timing, route, and traffic volume. Relay access credentials are generated independently from device pairing codes and app session tokens. Outer HTTP 101 indicates only that the tunnel is established; device write success depends on the device receipt inside the inner HTTPS stream. [Pairing Protocol](PAIRING_V1.md) · [Memory Protocol](MEMORY_V1.md)

## Android Client Configuration

Each JSON file specifies one device and one client relay access credential. Replace placeholder values with actual configuration; the certificate field is a JSON string containing PEM newlines.

```json
{
  "name": "Home Norvel",
  "device_origin": "https://192.168.1.8:18443",
  "device_certificate": "<Device public leaf certificate PEM>",
  "relay_origin": "https://relay.example.org:8444",
  "client_token": "<Unpadded Base64URL encoding of 32 random bytes generated for this client>"
}
```

When using a private relay certificate, optionally provide a string field `relay_certificate` containing the relay's public leaf certificate PEM; when omitted, the client's system trust store is used. Both modes verify the relay hostname. If the relay uses an IPv6 literal address, keep the square brackets in `relay_origin` and HTTP `Host`; TLS matches the decoded IPv6 address against the IP SAN. The device's logical HTTPS origin must still conform to the pairing protocol, with its private IPv4 matching the device certificate's IP SAN. Clients only need network reachability to the relay address. Config files are capped at 48 KiB, and duplicate or unknown fields fail import. Every pairing still verifies the device certificate fingerprint and the 6-digit code shown on the device.
