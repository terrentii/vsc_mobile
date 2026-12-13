"""Сервер встреч для интероп-тестов: rendezvous.py <core/src> <port>. Печатает ready и работает, пока не убьют."""

import asyncio
import sys

sys.path.insert(0, sys.argv[1])

from mys_decentralized import RendezvousServer  # noqa: E402


async def main() -> None:
    await RendezvousServer().start("127.0.0.1", int(sys.argv[2]))
    print("ready", flush=True)
    await asyncio.Event().wait()


asyncio.run(main())
