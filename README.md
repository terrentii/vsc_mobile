# МЫС

Анонимный мессенджер. Монорепозиторий:

- `server/` — сервер (FastAPI, PostgreSQL) и веб-клиент в `server/web/`
- `desktop/` — приложение для Linux и Windows (Flet)
- `android/` — приложение для Android (Kotlin)
- `core/` — шифрование, P2P и хранилище для `desktop/`
- `landing/` — страница о проекте, `about.soufos.ru`
- `design/` — единая палитра и шрифты всех клиентов (`tokens.json`); `python design/build.py` собирает из неё темы. Цвета в самих клиентах не писать

## Установка на Android

Скачайте APK со страницы [последнего выпуска](https://github.com/terrentii/vsc_mobile/releases/latest) и откройте на телефоне. Нужен Android 8 или новее. Прежнюю версию удалять не нужно, данные сохранятся.

## Запуск локально

    nix develop path:. -c ./server/dev.sh        # http://localhost:8000
    nix develop path:. -c ./server/dev.sh test   # тесты

PostgreSQL поднимается сама в `server/.dev/`, данные лежат в `server/data/`.

    ./desktop/dev.sh         # приложение с soufos.ru
    ./desktop/dev.sh local   # с локальным сервером
    ./desktop/dev.sh test    # тесты

Без nix, на Ubuntu или Debian: `tools/cloud-setup.sh`, затем `tools/cloud.sh` (покажет команды).

Тесты Android на телефоне или эмуляторе: `tools/device-tests.sh`.

## Выкладка

Установка, переезд со старого сервера, обновление и резервные копии: [server/deploy/README.md](server/deploy/README.md).
