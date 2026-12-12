#!/usr/bin/env bash
# Готовит чистую Ubuntu или Debian к работе над проектом: PostgreSQL, Python, JDK 17, Android SDK.
# Запускать можно повторно. На NixOS не нужен: там хватает nix develop.
set -euo pipefail
cd "$(dirname "$0")/.."
SUDO=""; [ "$(id -u)" = 0 ] || SUDO=sudo
export DEBIAN_FRONTEND=noninteractive
$SUDO apt-get update -qq
$SUDO apt-get install -y -qq postgresql python3-venv openjdk-17-jdk-headless libsodium23 ffmpeg unzip curl >/dev/null

[ -d .venv ] || python3 -m venv .venv
.venv/bin/pip install -q -r server/requirements.txt pytest pytest-asyncio

$SUDO service postgresql start
asdb() { if [ -z "$SUDO" ]; then runuser -u postgres -- "$@"; else sudo -u postgres "$@"; fi; }
asdb psql -tAc "SELECT 1 FROM pg_roles WHERE rolname='mys'" | grep -q 1 || asdb psql -qc "CREATE ROLE mys LOGIN PASSWORD 'mys'"
for db in mys mys_test; do
    asdb psql -tAc "SELECT 1 FROM pg_database WHERE datname='$db'" | grep -q 1 || asdb createdb -O mys "$db"
done

export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
    tmp="$(mktemp -d)"
    curl -fsSLo "$tmp/tools.zip" https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
    unzip -q "$tmp/tools.zip" -d "$tmp"
    mkdir -p "$ANDROID_HOME/cmdline-tools"
    mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi
yes 2>/dev/null | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null || true
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platforms;android-36" "build-tools;36.0.0" "platform-tools" >/dev/null
echo "sdk.dir=$ANDROID_HOME" > android/local.properties
echo "Готово. Дальше: tools/cloud.sh"
