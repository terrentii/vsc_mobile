#!/usr/bin/env bash
# Установка, переезд со старого сервера и обновление: sudo ./deploy.sh
# Если переезд не удался, старый сервер возвращается сам.
set -euo pipefail
umask 022
[ "$(id -u)" = 0 ] || { echo "Запустите так: sudo ./deploy.sh" >&2; exit 1; }
src="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
say() { printf '\n== %s\n' "$*"; }
die() { printf '\nОШИБКА: %s\n' "$*" >&2; exit 1; }

# Код из git сначала обновляем, потом перечитываем и этот скрипт
owner="${SUDO_USER:-root}"
if [ -z "${MYS_PULLED:-}" ] && runuser -u "$owner" -- git -C "$src" rev-parse >/dev/null 2>&1; then
    say "Обновляю код"
    runuser -u "$owner" -- git -C "$src" pull --ff-only
    MYS_PULLED=1 exec "$src/deploy.sh"
fi

# Старый сервер: его сайт в nginx и папка
new_site=/etc/nginx/sites-enabled/mys
old_site=""; old_dir=""; names="${DOMAIN:-soufos.ru}"
if [ ! -e "$new_site" ]; then
    old_site="$(grep -lE 'proxy_pass +http://(127\.0\.0\.1|localhost):8000' /etc/nginx/sites-enabled/* /etc/nginx/conf.d/*.conf 2>/dev/null | head -1 || true)"
    old_dir="$(systemctl show vsc -p WorkingDirectory --value 2>/dev/null || true)"
    if [ -n "$old_site" ]; then
        found="$(sed -nE 's/^.*server_name\s+([^;]+);.*/\1/p' "$old_site" | tr -s ' ' '\n' | sort -u | grep -v '^_$' || true)"
        [ -z "$found" ] || names="$(awk '{print length, $0}' <<<"$found" | sort -n | cut -d' ' -f2 | paste -sd' ')"
    fi
fi
domain="${names%% *}"
for n in $names; do
    [ "$n" = "$domain" ] || [ "$n" = "www.$domain" ] \
        || die "в $old_site кроме $domain есть другой сайт, $n. Вынесите его в отдельный файл и запустите снова"
done
if [ -n "$old_site" ]; then
    [ -f "$old_dir/app.db" ] || die "старый сервер найден в nginx, но его базы нет: ${old_dir:-папка неизвестна}/app.db"
    [ -f "$old_dir/.message_key" ] || die "нет $old_dir/.message_key, без него сообщения не прочитать"
elif [ ! -e "$new_site" ] && [ -f "$old_dir/app.db" ]; then
    die "старый сервер есть в $old_dir, но его сайт в nginx не найден. Переезд не начинаю"
fi

say "Пакеты"
apt-get update -qq
DEBIAN_FRONTEND=noninteractive apt-get install -y -qq python3-venv postgresql nginx rsync curl libsodium23 >/dev/null
python3 -c 'import sys; sys.exit(sys.version_info < (3, 11))' || die "нужен Python 3.11: Debian 12+ или Ubuntu 24.04+"

say "Пользователь и база"
id mys >/dev/null 2>&1 || useradd --system --home-dir /var/lib/mys --shell /usr/sbin/nologin mys
install -d -o mys -g mys -m 700 /var/lib/mys /var/lib/mys/tmp /var/lib/mys-backup
systemctl enable -q --now postgresql nginx
pg() { (cd / && runuser -u postgres -- "$@"); }
make_db() { pg createdb -O mys -E UTF8 --locale=C.UTF-8 -T template0 mys; }
[ "$(pg psql -tAc "SELECT 1 FROM pg_roles WHERE rolname='mys'")" = 1 ] || pg createuser mys
[ "$(pg psql -tAc "SELECT 1 FROM pg_database WHERE datname='mys'")" = 1 ] || make_db

say "Код и зависимости"
[ -f /etc/mys.env ] || sed "s/DOMAIN/$domain/" "$src/deploy/mys.env" > /etc/mys.env
install -d /opt/mys/app
rsync -a --delete --chown=root:root --chmod=D755,Fu=rwX,Fgo=rX \
    --exclude .dev --exclude /data --exclude __pycache__ --exclude .pytest_cache --exclude tests "$src/" /opt/mys/app/
[ -x /opt/mys/venv/bin/pip ] || python3 -m venv /opt/mys/venv
/opt/mys/venv/bin/pip install -q --disable-pip-version-check -r /opt/mys/app/requirements.txt
cp /opt/mys/app/deploy/mys.service /opt/mys/app/deploy/mys-backup.{service,timer} /etc/systemd/system/
systemctl daemon-reload
run=/opt/mys/app/deploy/run.sh

start() {
    systemctl restart mys
    for _ in $(seq 30); do curl -fs -o /dev/null http://127.0.0.1:8001/api/session && return; sleep 1; done
    journalctl -u mys -n 30 --no-pager
    echo "Новый сервер не запустился" >&2
    return 1
}

write_site() {  # настройки сертификата берём из старого сайта
    local tls="" listen
    [ -z "$old_site" ] || tls="$(grep -hE '^\s*(ssl_[a-z_]+|include /etc/letsencrypt)' "$old_site" \
        | sed 's/ *#.*//; s/^\s*/    /' | awk '!seen[$0]++' || true)"
    listen="$(mktemp)"
    if [ -n "$tls" ]; then
        printf '    listen 443 ssl;\n    listen [::]:443 ssl;\n%s\n' "$tls" > "$listen"
    else
        printf '    listen 80;\n    listen [::]:80;\n' > "$listen"
    fi
    sed -e "s/DOMAIN/$names/" -e "/# LISTEN/{r $listen" -e 'd}' /opt/mys/app/deploy/mys.nginx > /etc/nginx/sites-available/mys
    if [ -n "$tls" ]; then
        cat >> /etc/nginx/sites-available/mys <<EOF

server {
    listen 80;
    listen [::]:80;
    server_name $names;
    access_log off;
    return 301 https://\$host\$request_uri;
}
EOF
    fi
    rm "$listen"
    ln -sfn /etc/nginx/sites-available/mys "$new_site"
}

answers() {  # сайт отвечает через nginx, и это новый сервер
    local url=http port=80
    ! grep -q 'listen 443' /etc/nginx/sites-available/mys || { url=https; port=443; }
    curl -fsk --max-time 10 --resolve "$domain:$port:127.0.0.1" "$url://$domain/api/session" | grep -q '"avatar_rev"'
}

move() {
    local users need=0 used total limit
    was=""; parked=/etc/nginx/mys-old-site
    $run alembic upgrade head
    users="$($run psql mys -tAc 'SELECT count(*) FROM users')"
    [ "$users" = 0 ] || die "в новой базе уже есть пользователи, переносить можно только в пустую"
    [ ! -d "$old_dir/rooms" ] || need="$(du -sk "$old_dir/rooms" | cut -f1)"
    read -r total used < <(df -k --output=size,used /var/lib/mys | tail -1)
    # Выше порога сервер удаляет старые файлы, и переезд сразу стёр бы часть истории
    limit="$(. /etc/mys.env; awk -v t="${MEDIA_CLEANUP_THRESHOLD:-0.70}" 'BEGIN { p = int(t * 100); print (p > 95 ? 95 : p) }')"
    [ $(((used + need) * 100 / total)) -lt "$limit" ] \
        || die "после переноса файлов ($((need / 1024)) МБ) диск будет занят на $(((used + need) * 100 / total))%, а нужно меньше $limit%: иначе сервер начнёт удалять старые файлы из чатов. Освободите место или поднимите MEDIA_CLEANUP_THRESHOLD в /etc/mys.env и запустите снова"

    say "Переезд: старый сервер остановлен"
    for u in vsc vsc-mesh vsc-cleanup.timer; do ! systemctl is-active -q "$u" || was="$was $u"; done
    back() {
        trap - EXIT
        set +e
        printf '\n!! Переезд не удался, возвращаю старый сервер\n' >&2
        systemctl stop mys
        rm -f "$new_site"
        if [ -e "$parked" ] || [ -L "$parked" ]; then mv "$parked" "$old_site"; fi
        nginx -t -q && systemctl reload nginx
        # shellcheck disable=SC2086
        systemctl start $was
        # Новая база до переезда была пустой: в ней только копия старых данных
        pg dropdb --if-exists mys
        make_db
        rm -f /var/lib/mys/.message_key /var/lib/mys/.secret_key /var/lib/mys-old/{app.db*,.message_key,.secret_key}
        echo "Старый сервер снова работает. Причина написана выше" >&2
        exit 1
    }
    trap back EXIT
    # shellcheck disable=SC2086
    systemctl stop mys $was

    install -d -o mys -g mys -m 700 /var/lib/mys-old
    cp "$old_dir"/app.db* "$old_dir/.message_key" /var/lib/mys-old/
    [ ! -f "$old_dir/.secret_key" ] || cp "$old_dir/.secret_key" /var/lib/mys-old/
    chown -R mys: /var/lib/mys-old
    [ ! -d "$old_dir/rooms" ] || rsync -a --delete --chown=mys:mys "$old_dir/rooms/" /var/lib/mys/rooms/
    $run python tools/migrate_sqlite.py /var/lib/mys-old
    start
    write_site  # до mv: сертификат читается из старого сайта
    mv "$old_site" "$parked"
    nginx -t -q
    systemctl reload nginx
    sleep 1
    answers || { echo "Сайт не отвечает через nginx" >&2; return 1; }

    trap - EXIT
    # shellcheck disable=SC2086
    systemctl disable -q $was || true
    rm -f /var/lib/mys-old/{app.db*,.message_key,.secret_key}
    rmdir /var/lib/mys-old
}

if [ -n "$old_site" ]; then
    move
else
    say "База и запуск"
    $run /opt/mys/app/deploy/backup.sh
    $run alembic upgrade head
    start
    if [ ! -e "$new_site" ]; then
        write_site
        nginx -t -q
        systemctl reload nginx
    fi
fi
has_https() { grep -q 'listen.*443' /etc/nginx/sites-available/mys; }
if ! has_https; then
    say "Сертификат"
    DEBIAN_FRONTEND=noninteractive apt-get install -y -qq certbot python3-certbot-nginx >/dev/null
    certbot --nginx -d "${names// /,}" --non-interactive --agree-tos --register-unsafely-without-email --redirect || true
fi
systemctl enable -q mys
systemctl enable -q --now mys-backup.timer
if has_https; then
    say "Готово: https://$domain"
else
    say "Сервер работает, но без https: сертификат не получен"
    echo "Проверьте, что $domain указывает на этот сервер, и запустите sudo ./deploy.sh ещё раз"
fi
[ -z "$old_site" ] || echo "Старый сервер выключен, его данные остались в $old_dir"
