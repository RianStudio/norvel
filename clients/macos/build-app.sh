#!/bin/sh
set -eu

package=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
bundle=${1:?usage: build-app.sh path/to/Norvel.app}
case "$bundle" in
    *.app) ;;
    *) echo "Bundle path must end in .app" >&2; exit 1 ;;
esac
case "$bundle" in
    /*) ;;
    *) bundle="$PWD/$bundle" ;;
esac

swift build --package-path "$package" --configuration release
binary=$(swift build --package-path "$package" --configuration release --show-bin-path)
mkdir "$bundle"
mkdir -p "$bundle/Contents/MacOS"
install -m 755 "$binary/NorvelMac" "$bundle/Contents/MacOS/NorvelMac"
install -m 644 "$package/support/Info.plist" "$bundle/Contents/Info.plist"
if [ -n "${NORVEL_ACCOUNT_ORIGIN:-}" ]; then
    plutil -insert NorvelAccountOrigin -string "$NORVEL_ACCOUNT_ORIGIN" "$bundle/Contents/Info.plist"
fi
codesign --force --sign - "$bundle"
