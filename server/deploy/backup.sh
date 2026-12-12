#!/bin/sh
# Копия базы в /var/lib/mys-backup, хранятся последние две недели
set -eu
cd /var/lib/mys-backup
name="mys-$(date +%Y-%m-%d-%H%M%S).dump"
pg_dump -Fc -f "$name.part" mys
mv "$name.part" "$name"
find . -name 'mys-*' -mtime +14 -delete
