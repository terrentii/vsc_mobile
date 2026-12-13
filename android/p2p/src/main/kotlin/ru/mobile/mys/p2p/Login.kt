package ru.mobile.mys.p2p

import ru.mobile.mys.crypto.Initiator
import ru.mobile.mys.crypto.LoginException
import ru.mobile.mys.crypto.LoginResult
import ru.mobile.mys.crypto.Memory
import ru.mobile.mys.crypto.Responder
import ru.mobile.mys.crypto.Ristretto

/* Вход версии 2 поверх готового соединения (docs/protocol-v2.md, раздел 5). Порт mys_decentralized/login.py. */

private suspend inline fun <reified T : Msg> Transport.expect(): T =
    decodeMessage(recv()) as? T ?: throw PakeException("ожидался ${T::class.simpleName}")

/** [own] — общий на всё приложение набор точек незаконченных входов, из нескольких потоков. */
suspend fun login(
    transport: Transport, prs: ByteArray, role: Role, memory: Memory, own: MutableCollection<ByteArray>, r: Ristretto,
): LoginResult = try {
    if (role == Role.INITIATOR) {
        val me = Initiator(r, prs, memory)
        own += me.point
        try {
            transport.send(encodeMessage(Msg.Hs1(me.hs1)))
            val (hs3, result) = me.finish(transport.expect<Msg.Hs2>().body)
            transport.send(encodeMessage(Msg.Hs3(hs3)))
            result
        } finally {
            own -= me.point
        }
    } else {
        val peer = Responder(r, prs, transport.expect<Msg.Hs1>().body, memory, own)
        transport.send(encodeMessage(Msg.Hs2(peer.hs2)))
        peer.finish(transport.expect<Msg.Hs3>().body)
    }
} catch (e: LoginException) {
    throw PakeException(e.message.orEmpty(), e)
}
