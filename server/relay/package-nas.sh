#!/bin/sh
# Write an offline Rust Docker build context and Compose file to standard output.
set -eu
case "${1-}" in
    amd64|arm64) arch=$1 ;;
    *) echo "Usage: $0 amd64|arm64 > relay-nas.tar.gz" >&2; exit 2 ;;
esac
if [ "$#" -ne 1 ] || [ -t 1 ]; then
    echo "Specify one architecture and redirect stdout to the output archive." >&2
    exit 2
fi

cd "$(dirname "$0")"
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
trap 'exit 1' HUP INT TERM

cp Cargo.toml "$stage/Cargo.toml"
cp ../Cargo.lock "$stage/Cargo.lock"
cp -R src "$stage/src"
mkdir -p "$stage/.cargo"
cargo vendor --manifest-path Cargo.toml --offline --locked "$stage/vendor" > "$stage/.cargo/config.toml"
cp nas/Dockerfile nas/.dockerignore "$stage/"
sed "s|@ARCH@|$arch|" nas/compose.yaml.in > "$stage/compose.yaml"
COPYFILE_DISABLE=1 tar -czf - -C "$stage" Dockerfile .dockerignore compose.yaml Cargo.toml Cargo.lock src .cargo vendor
