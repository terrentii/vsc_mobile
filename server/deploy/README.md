# Выкладка МЫС

Для Debian 12+ или Ubuntu 24.04+.

Скопируйте код на сервер. На своём компьютере, из папки `mys` (на сервере нужен rsync: `sudo apt install rsync`):

    rsync -a --delete --exclude .dev --exclude data --exclude __pycache__ server/ пользователь@soufos.ru:mys/

На сервере:

    cd ~/mys
    sudo ./deploy.sh

Обновления ставятся так же. Если код лежит на сервере как git-репозиторий, rsync не нужен: скрипт сам сделает `git pull`.

## Что делает скрипт

При первом запуске он находит старый сервер `vsc` и переезжает с него:

1. Ставит пакеты, создаёт пользователя `mys` и базу. Старый сервер в это время работает.
2. Останавливает старый сервер, переносит базу, файлы и ключи, сверяет каждое сообщение.
3. Переключает nginx с тем же доменом и сертификатом и проверяет, что сайт отвечает.

Если на шаге 2 или 3 что-то не получилось, скрипт возвращает старый сервер и пишет причину. Исправьте её и запустите снова. Папку старого сервера скрипт не меняет. `coturn` тоже не трогает: он нужен приложениям для прямого соединения.

Если старого сервера нет, скрипт ставит новый на `soufos.ru` и получает сертификат. Для другого домена: `sudo DOMAIN=example.ru ./deploy.sh`.

При обновлении скрипт сначала делает копию базы. Настройки в `/etc/mys.env` и сайт nginx он не перезаписывает. Если новая версия не запустилась, прежнюю он сам не возвращает: верните прежний код и запустите скрипт ещё раз.

Пароля у базы нет: PostgreSQL пускает только системного пользователя `mys` и только с самого сервера.

## После переезда

Проверьте: старый логин подходит, история на месте, сообщение и фото отправляются, старые приложения подключаются.

Вернуться на старый сервер можно и позже, но написанное на новом туда не попадёт:

    sudo rm /etc/nginx/sites-enabled/mys
    sudo mv /etc/nginx/mys-old-site /etc/nginx/sites-enabled/vsc
    sudo systemctl disable --now mys
    sudo systemctl enable --now vsc vsc-mesh vsc-cleanup.timer
    sudo nginx -t && sudo systemctl reload nginx

## Уведомления через Google

Без этого Android-приложение держит связь с сервером само: батареи уходит больше, а часть телефонов его усыпляет. С этим его будит Google. В сигнале нет ни текста, ни отправителя.

1. Откройте https://console.firebase.google.com и создайте проект. Google Analytics не включайте.
2. Добавьте в проект приложение Android с именем пакета `ru.mobile.mys` и скачайте `google-services.json`. Остальные шаги мастера пропустите.
3. Откройте «Настройки проекта» → «Сервисные аккаунты» → «Создать закрытый ключ». Скачанный файл переименуйте в `firebase-key.json`. Никому его не показывайте: с ним можно слать уведомления от имени приложения.
4. Скопируйте оба файла на сервер и выполните там:

        sudo install -o mys -g mys -m 600 firebase-key.json google-services.json /var/lib/mys/
        rm firebase-key.json google-services.json
        sudo systemctl restart mys

Приложения подключатся к Google сами, когда их откроют. Проверить: в настройках приложения под выбором «Google» написано «Google будит приложение». Чтобы отключить, удалите оба файла из `/var/lib/mys` и перезапустите сервер.

## Резервные копии

База копируется каждый день в 4:00 в `/var/lib/mys-backup`, копии хранятся две недели. Они лежат на том же диске, поэтому от поломки сервера не спасут.

Раз в какое-то время забирайте к себе базу и файлы из чатов:

    ssh -t пользователь@soufos.ru 'sudo tar czf mys-backup.tgz -C /var/lib mys-backup mys/rooms mys/avatars mys/gifs --ignore-failed-read && sudo chown $USER mys-backup.tgz'
    scp пользователь@soufos.ru:mys-backup.tgz .

**Ключи сохраните один раз и храните отдельно от копий:** `/var/lib/mys/.message_key` и `/var/lib/mys/.secret_key`. Без первого сообщения из копии не прочитать, восстановить его нельзя.

Восстановить базу (всё, что написано после копии, пропадёт):

    sudo systemctl stop mys
    sudo ls /var/lib/mys-backup
    sudo /opt/mys/app/deploy/run.sh pg_restore --clean --if-exists --no-owner -d mys /var/lib/mys-backup/ИМЯ.dump
    sudo systemctl start mys

## Если что-то не так

    systemctl status mys                 # работает ли
    sudo journalctl -u mys -n 50         # ошибки
    sudo nginx -t                        # конфигурация nginx
    systemctl list-timers mys-backup     # когда следующая копия

Когда диск занят больше чем на 70%, сервер удаляет старые файлы из чатов. Порог задаётся в `/etc/mys.env`, переменная `MEDIA_CLEANUP_THRESHOLD`.
