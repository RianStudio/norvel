FROM rust:1.88-bookworm AS builder

WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src ./src
COPY .cargo ./.cargo
COPY vendor ./vendor
RUN cargo build --release --offline --locked --bin norvel-relay

FROM gcr.io/distroless/cc-debian12:nonroot

COPY --from=builder --chown=65532:65532 /build/target/release/norvel-relay /relay
USER 65532:65532
ENTRYPOINT ["/relay", "--routes", "/config/routes.json", "--cert", "/config/relay-cert.pem", "--key", "/config/relay-key.pem"]
CMD ["--listen", "0.0.0.0:8444"]
