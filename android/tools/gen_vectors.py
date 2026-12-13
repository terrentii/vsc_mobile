"""Примеры для Kotlin из Python-реализации: примитивы, кадры, файлы, mesh. Вход и переписка — core/tests/vectors.

Все входы детерминированы (SHAKE-256 от меток), чтобы Kotlin-порт мог
воспроизвести вычисления байт-в-байт. Запуск из корня репозитория:

    python android/tools/gen_vectors.py core/src > android/crypto/src/test/resources/vectors.json
"""

import hashlib
import json
import sys

sys.path.insert(0, sys.argv[1])

from mys_crypto import primitives as P  # noqa: E402
from mys_decentralized import filetransfer as FT  # noqa: E402
from mys_decentralized import protocol as PR  # noqa: E402
from mys_mesh import packet as MP  # noqa: E402
from mys_mesh import tags as MT  # noqa: E402

H = bytes.hex


def det(label: str, n: int = 32) -> bytes:
    return hashlib.shake_256(label.encode()).digest(n)


v: dict = {}

v["hkdf"] = [
    {"ikm": H(ikm), "salt": H(salt), "info": H(info), "len": n,
     "out": H(P.hkdf(ikm, n, salt, info))}
    for ikm, salt, info, n in [
        (det("ikm1"), b"", b"mys-room-id", 32),
        (det("ikm2"), det("salt2"), b"mys-ratchet-rk", 64),
        (det("ikm3"), bytes(32), b"mys-ratchet-msg", 44),
    ]
]

a_priv, a_pub = P.x25519_keypair_from_seed(det("x-a"))
b_priv, b_pub = P.x25519_keypair_from_seed(det("x-b"))
v["x25519"] = {"a_priv": H(a_priv), "a_pub": H(a_pub), "b_priv": H(b_priv),
               "b_pub": H(b_pub), "shared": H(P.x25519_shared(a_priv, b_pub))}

key, nonce, aad = det("aead-key"), det("aead-nonce", 12), b"header"
pt = "Привет, МЫС".encode()
v["aead"] = {"key": H(key), "nonce": H(nonce), "aad": H(aad), "pt": H(pt),
             "ct": H(P.aead_encrypt(key, nonce, pt, aad))}

pw, salt = "пароль".encode(), det("argon-salt", 16)
v["argon2id"] = [
    {"password": H(pw), "salt": H(salt), "len": 32, "t": t, "m": m, "p": p,
     "out": H(P.argon2id(pw, salt, 32, t, m, p))}
    for t, m, p in [(1, 1024, 1), (3, 65536, 4)]
]

v["legacy_rooms"] = [
    {"phrase": p, "room_id": H(PR.legacy_room_id(p))} for p in ["тестовая фраза", "  Тест ﬁ  ", "a"]
]

frames = {
    "hello": PR.Hello(det("room"), [("127.0.0.1", 5555), ("192.168.1.2", 40000)]),
    "hello_empty": PR.Hello(det("room")),
    "pair_initiator": PR.Pair(PR.Role.INITIATOR),
    "pair_responder": PR.Pair(PR.Role.RESPONDER, [("10.0.0.1", 1)]),
    "hs1": PR.Hs1(det("hs1", 100)),
    "hs2": PR.Hs2(det("hs2", 100)),
    "hs3": PR.Hs3(det("hs3")),
    "data": PR.Data(det("sealed", 50)),
    "relay": PR.Relay(PR.encode_message(PR.Hs3(det("hs3")))),
    "punch": PR.Punch(),
    "punch_ack": PR.PunchAck(),
    "peer_left": PR.PeerLeft(),
}
v["frames"] = {k: H(PR.encode_message(m)) for k, m in frames.items()}

meta = FT.FileMeta(transfer_id=det("tid", 16), total_size=300000, chunk_size=65536,
                   chunk_count=5, sha256=det("sha"), mime_type="image/png", filename="фото.png")
v["file_meta"] = {"hex": H(FT.encode_file_meta(meta)), "transfer_id": H(meta.transfer_id),
                  "total_size": meta.total_size, "chunk_size": meta.chunk_size,
                  "chunk_count": meta.chunk_count, "sha256": H(meta.sha256),
                  "mime_type": meta.mime_type, "filename": meta.filename}
chunk = FT.FileChunk(transfer_id=det("tid", 16), index=3, data=b"abc")
v["file_chunk"] = {"hex": H(FT.encode_file_chunk(chunk)), "transfer_id": H(chunk.transfer_id),
                   "index": chunk.index, "data": H(chunk.data)}

mesh_prs = det("mesh-prs")
mesh_key = MT.tag_key(mesh_prs)
mesh_packets = [
    MP.Packet(MP.RREQ, det("rreq-id", 16), ttl=8, hops=2, tag=det("mesh-tag"), nonce=det("n1", 16)),
    MP.Packet(MP.RREP, det("rreq-id", 16), hops=1, route_id=det("route", 16), nonce=det("n2", 16)),
    MP.Packet(MP.DATA, det("route", 16), payload=b"\x00\x01mys"),
    MP.Packet(MP.RERR, det("route", 16)),
    MP.Packet(MP.PEERS, det("peers-id", 16), payload=MP.encode_peers(["wss://soufos.ru/mesh", "ws://10.0.0.5:8000/mesh"])),
]
v["mesh"] = {
    "prs": H(mesh_prs), "tag_key": H(mesh_key),
    "tags": [{"hour": h, "tag": H(MT.tag_for_hour(mesh_key, h))} for h in (0, 494_000, 2**40)],
    "packets": [{"type": p.type, "id": H(p.id), "ttl": p.ttl, "hops": p.hops, "tag": H(p.tag),
                 "nonce": H(p.nonce), "route_id": H(p.route_id), "payload": H(p.payload),
                 "hex": H(MP.encode(p))} for p in mesh_packets],
}

json.dump(v, sys.stdout, ensure_ascii=False, indent=1)
print()
