"""Превью ссылок: страницу открывает сервер, адрес пользователя сайту не виден.

Адрес задаёт пользователь, поэтому это потенциальный SSRF: ходим только на публичные
IP, порты 80/443, соединяемся ровно с тем адресом, который проверили (иначе DNS
успел бы подменить его между проверкой и запросом), редиректы проверяем так же.
"""
import asyncio
import base64
import io
import ipaddress
import re
import socket
from html.parser import HTMLParser
from urllib.parse import urljoin, urlsplit

import httpx
from PIL import Image, ImageOps

URL_RE = re.compile(r"https?://[^\s<>\"'`]+", re.I)
MAX_HTML, MAX_IMAGE, TIMEOUT = 512 * 1024, 4 * 1024 * 1024, 6.0
_slots = asyncio.Semaphore(4)


def first_url(text: str | None) -> str | None:
    text = re.sub(r"```[\s\S]*?```", "", text or "")  # ссылки внутри кода не трогаем
    m = URL_RE.search(text)
    return m.group().rstrip(".,;:!?)]}»") if m else None


async def public_ip(host: str, port: int) -> str:
    infos = await asyncio.get_running_loop().getaddrinfo(host, port, type=socket.SOCK_STREAM)
    ips = [i[4][0] for i in infos]
    for ip in ips:
        addr = ipaddress.ip_address(ip)
        addr = getattr(addr, "ipv4_mapped", None) or addr
        if not addr.is_global or addr.is_multicast:
            raise ValueError("непубличный адрес")
    return ips[0]


async def get(url: str, limit: int) -> tuple[str, str, bytes]:
    """(итоговый адрес, content-type, тело не длиннее limit)."""
    async with httpx.AsyncClient(timeout=TIMEOUT, trust_env=False) as client:
        for _ in range(4):
            u = urlsplit(url)
            port = u.port or (443 if u.scheme == "https" else 80)
            if u.scheme not in ("http", "https") or not u.hostname or port not in (80, 443):
                raise ValueError("неподходящий адрес")
            host = u.hostname.encode("idna").decode()
            ip = await public_ip(host, port)
            target = httpx.URL(url).copy_with(host=ip, port=port, userinfo=b"", fragment=None)
            headers = {"Host": host, "User-Agent": "Mozilla/5.0 (compatible; LinkPreview)",
                       "Accept": "text/html,image/*", "Accept-Language": "ru,en;q=0.8"}
            async with client.stream("GET", target, headers=headers, extensions={"sni_hostname": host}) as r:
                if r.is_redirect:
                    url = urljoin(url, r.headers["location"])
                    continue
                r.raise_for_status()
                body = bytearray()
                async for part in r.aiter_bytes():
                    body += part
                    if len(body) >= limit:
                        break
                return url, r.headers.get("content-type", ""), bytes(body[:limit])
    raise ValueError("слишком много перенаправлений")


class _Head(HTMLParser):
    def __init__(self):
        super().__init__()
        self.meta: dict[str, str] = {}
        self.title, self._in_title = "", False

    def handle_starttag(self, tag, attrs):
        a = dict(attrs)
        if tag == "title":
            self._in_title = not self.title
        elif tag == "meta" and a.get("content"):
            self.meta.setdefault((a.get("property") or a.get("name") or "").lower(), a["content"])

    def handle_endtag(self, tag):
        if tag == "title":
            self._in_title = False

    def handle_data(self, data):
        if self._in_title:
            self.title += data


def parse(html: str) -> dict:
    p = _Head()
    p.feed(html)

    def pick(*names, limit):
        value = next((p.meta[n] for n in names if p.meta.get(n, "").strip()), "")
        return re.sub(r"\s+", " ", value).strip()[:limit]

    return {"title": pick("og:title", "twitter:title", limit=200) or re.sub(r"\s+", " ", p.title).strip()[:200],
            "description": pick("og:description", "description", limit=300),
            "site": pick("og:site_name", limit=60),
            "image": pick("og:image", "og:image:url", "twitter:image", limit=2000)}


def shrink(data: bytes) -> str:
    img = ImageOps.exif_transpose(Image.open(io.BytesIO(data))).convert("RGB")
    img.thumbnail((480, 320))
    out = io.BytesIO()
    img.save(out, "WEBP", quality=70)
    return "data:image/webp;base64," + base64.b64encode(out.getvalue()).decode()


async def fetch(url: str) -> dict | None:
    async with _slots:
        async with asyncio.timeout(15):
            final, ctype, body = await get(url, MAX_HTML)
            if "html" not in ctype:
                return None
            charset = re.search(r"charset=[\"']?([\w-]+)", ctype + " " + body[:2048].decode("latin-1"), re.I)
            try:
                html = body.decode(charset.group(1) if charset else "utf-8", "replace")
            except LookupError:
                html = body.decode("utf-8", "replace")
            data = parse(html)
            if not data["title"]:
                return None
            image, data["image"] = data["image"], None
            if image:
                try:
                    _, kind, raw = await get(urljoin(final, image), MAX_IMAGE)
                    if kind.startswith("image/"):
                        data["image"] = await asyncio.to_thread(shrink, raw)
                except Exception:
                    pass  # без картинки тоже хорошо
            data["site"] = data["site"] or urlsplit(final).hostname
            return {"url": url, **data}
