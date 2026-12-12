# about.soufos.ru

Страница о проекте: статические файлы без сборки и без запросов к чужим сайтам. `tokens.css` создаёт `design/build.py`.

    python -m http.server -d landing 8080   # http://localhost:8080

## Выкладка

DNS-запись A для `about` должна указывать на сервер.

    sudo mkdir -p /var/www/mys-about
    sudo cp -r landing/{index.html,style.css,tokens.css,theme.js,fonts,img} /var/www/mys-about/

`/etc/nginx/sites-available/mys-about`, затем ссылка в `sites-enabled` и `sudo certbot --nginx -d about.soufos.ru`:

```nginx
server {
    listen 80;
    server_name about.soufos.ru;
    root /var/www/mys-about;
    index index.html;
    add_header Content-Security-Policy "default-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'" always;
    add_header X-Content-Type-Options nosniff always;
    add_header Referrer-Policy no-referrer always;
    add_header Cache-Control "public, max-age=3600" always;
}
```
