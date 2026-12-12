#!/usr/bin/env bash
# Команды проекта без nix, после tools/cloud-setup.sh
#   tools/cloud.sh server            сервер на http://localhost:8000
#   tools/cloud.sh test-server       тесты сервера
#   tools/cloud.sh android <задачи>  Gradle: :app:assembleDebug, :app:testDebugUnitTest, :central:test …
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA_HOME="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
export JAVA_HOME MYS_INSECURE_COOKIES=1 MEDIA_CLEANUP_THRESHOLD=1 MYS_REGISTER_LIMIT=1000
DB="postgresql+asyncpg://mys:mys@127.0.0.1:5432"
export DATABASE_URL="$DB/mys" TEST_DATABASE_URL="$DB/mys_test" PATH="$PWD/.venv/bin:$PATH"
what="${1:-}"; shift || true
case "$what" in
    server) cd server; alembic upgrade head; exec uvicorn mys_server.main:app --port "${WEB_PORT:-8000}" ;;
    test-server) cd server; exec python -m pytest -q "$@" ;;
    android) cd android; exec ./gradlew "$@" ;;
    *) sed -n '2,5p' "$0"; exit 2 ;;
esac
