"""Собеседник на Python для LoginInteropTest: вход версии 2 и переписка через stdin и stdout.

login_peer.py <core/src> <prs hex> <0 инициатор | 1 отвечающий> <rs1 hex или ->
Кадр: длина (4 байта) и содержимое. После входа возвращает каждое сообщение перевёрнутым,
пустое завершает работу. Последняя строка stderr: узнал ли собеседника и новый rs1.
"""

import asyncio
import sys

sys.path.insert(0, sys.argv[1])

from mys_crypto.login import Memory  # noqa: E402
from mys_crypto.pqratchet import Ratchet  # noqa: E402
from mys_decentralized.login import login  # noqa: E402
from mys_decentralized.protocol import Role  # noqa: E402


class Stdio:
    async def send(self, data: bytes) -> None:
        sys.stdout.buffer.write(len(data).to_bytes(4, "big") + data)
        sys.stdout.buffer.flush()

    async def recv(self) -> bytes:
        size = sys.stdin.buffer.read(4)
        if len(size) < 4:
            raise EOFError("собеседник отключился")
        return sys.stdin.buffer.read(int.from_bytes(size, "big"))


async def main() -> None:
    prs, role, rs1 = bytes.fromhex(sys.argv[2]), Role(int(sys.argv[3])), sys.argv[4]
    io = Stdio()
    res = await login(io, prs, role, Memory(None if rs1 == "-" else bytes.fromhex(rs1)), set())
    ratchet = Ratchet(res.root, res.x_seed, res.m_seed, role == Role.INITIATOR)
    if role == Role.INITIATOR:
        await io.send(ratchet.encrypt(b""))
    else:
        assert ratchet.decrypt(await io.recv()) == b""
    while text := ratchet.decrypt(await io.recv()):
        await io.send(ratchet.encrypt(text[::-1]))
    print(res.peer.value, res.memory.rs1.hex(), file=sys.stderr)


asyncio.run(main())
