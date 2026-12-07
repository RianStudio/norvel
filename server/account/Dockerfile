FROM rust:1.88-bookworm AS builder

WORKDIR /build/server
COPY server/Cargo.toml ./
COPY server/Cargo.lock ./
COPY server/account/Cargo.toml ./account/Cargo.toml
COPY server/account/migrations ./account/migrations
COPY server/account/src ./account/src
COPY server/relay/Cargo.toml ./relay/Cargo.toml
COPY server/relay/src ./relay/src
RUN cargo build --release --locked --package norvel-account --bin norvel-account

FROM debian:bookworm-slim

ENV NORVEL_ACCOUNT_SECRET_FILE=/run/norvel/account-secret \
    NORVEL_WEB_DIR=/opt/norvel/clients/web

RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates \
    && rm -rf /var/lib/apt/lists/*

COPY --from=builder /build/server/target/release/norvel-account /usr/local/bin/norvel-account
COPY clients/web/account /opt/norvel/clients/web/account
COPY clients/web/assets/web/themes.css clients/web/assets/web/styles.css /opt/norvel/clients/web/assets/web/
COPY --chmod=755 server/account/start-container.sh /usr/local/bin/start-account

USER 65532:65532
EXPOSE 8443
ENTRYPOINT ["start-account"]
CMD ["serve"]
