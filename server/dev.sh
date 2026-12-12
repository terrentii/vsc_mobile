#!/usr/bin/env bash
# Локальный запуск: своя PostgreSQL в .dev/ (порт 5544) и сервер на http://localhost:8000
#   nix develop .. -c ./dev.sh          сервер
#   nix develop .. -c ./dev.sh test     тесты (отдельная база mys_test)
#   nix develop .. -c ./dev.sh <cmd>    любая команда с этим же окружением
set -euo pipefail
cd "$(dirname "$0")"
PG="$PWD/.dev/pg"; PORT=5544
if [ ! -d "$PG" ]; then
    mkdir -p .dev
    initdb -D "$PG" -U mys --auth=trust --encoding=UTF8 --locale=C >/dev/null
fi
pg_ctl -D "$PG" status >/dev/null || \
    pg_ctl -D "$PG" -l .dev/pg.log -w -o "-p $PORT -h 127.0.0.1 -k /tmp" start >/dev/null
for db in mys mys_test; do
    psql -h 127.0.0.1 -p $PORT -U mys -d postgres -tAc "SELECT 1 FROM pg_database WHERE datname='$db'" | grep -q 1 \
        || createdb -h 127.0.0.1 -p $PORT -U mys "$db"
done
export MYS_INSECURE_COOKIES=1 MEDIA_CLEANUP_THRESHOLD=1
export TEST_DATABASE_URL="postgresql+asyncpg://mys@127.0.0.1:$PORT/mys_test"
export DATABASE_URL="postgresql+asyncpg://mys@127.0.0.1:$PORT/mys"
case "${1:-}" in
    test) shift; exec python -m pytest -q "$@" ;;
    "")   alembic upgrade head
          export MYS_REGISTER_LIMIT=1000 # тесты приложений заводят много аккаунтов
          exec uvicorn mys_server.main:app --port "${WEB_PORT:-8000}" --ws-ping-interval 25 --ws-ping-timeout 25 ;;
    *)    exec "$@" ;;
esac
