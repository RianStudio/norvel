#!/bin/sh
set -eu
umask 077
NORVEL_ACCOUNT_SECRET=$(cat "$NORVEL_ACCOUNT_SECRET_FILE")
export NORVEL_ACCOUNT_SECRET
: "${NORVEL_ACCOUNT_SECRET:?empty account secret}"
case "${1-}" in
    serve|createaccount|import-sqlite)
        exec /usr/local/bin/norvel-account "$@"
        ;;
esac
exec "$@"
