#!/bin/sh
# Команда от имени сервера, с его настройками: sudo /opt/mys/app/deploy/run.sh alembic current
set -eu
set -a; . /etc/mys.env; set +a
cd /opt/mys/app
PATH="/opt/mys/venv/bin:$PATH" exec runuser -u mys -- "$@"
