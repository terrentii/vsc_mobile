package ru.mobile.mys.p2p

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class ProtocolTest {
    private val room = "room"
    private fun det(name: String) = Vectors.root.getJSONObject("frames").getString(name)

    @Test fun legacyRoomsMatchDesktop() {
        val list = Vectors.root.getJSONArray("legacy_rooms")
        for (i in 0 until list.length()) {
            val v = list.getJSONObject(i)
            assertEquals(v.getString("room_id"), legacyRoomId(v.getString("phrase")).hex(), v.getString("phrase"))
        }
    }

    @Test fun framesMatchDesktopAndRoundTrip() {
        val roomId = (decodeMessage(det("hello").unhex()) as Msg.Hello).roomId
        val cases = mapOf(
            "hello" to Msg.Hello(roomId, listOf("127.0.0.1" to 5555, "192.168.1.2" to 40000)),
            "hello_empty" to Msg.Hello(roomId),
            "pair_initiator" to Msg.Pair(Role.INITIATOR),
            "pair_responder" to Msg.Pair(Role.RESPONDER, listOf("10.0.0.1" to 1)),
            "hs1" to Msg.Hs1((decodeMessage(det("hs1").unhex()) as Msg.Hs1).body),
            "hs2" to Msg.Hs2((decodeMessage(det("hs2").unhex()) as Msg.Hs2).body),
            "hs3" to Msg.Hs3((decodeMessage(det("hs3").unhex()) as Msg.Hs3).body),
            "data" to Msg.Data((decodeMessage(det("data").unhex()) as Msg.Data).sealed),
            "relay" to Msg.Relay(det("hs3").unhex()),
            "punch" to Msg.Punch,
            "punch_ack" to Msg.PunchAck,
            "peer_left" to Msg.PeerLeft,
        )
        for ((name, msg) in cases) {
            assertEquals(det(name), encodeMessage(msg).hex(), name)
            assertEquals(det(name), encodeMessage(decodeMessage(det(name).unhex())).hex(), name)
        }
        assertEquals(32, roomId.size, room)
    }

    @Test fun pairParsesRoleAndCandidates() {
        val p = assertIs<Msg.Pair>(decodeMessage(det("pair_responder").unhex()))
        assertEquals(Role.RESPONDER, p.role)
        assertEquals(listOf("10.0.0.1" to 1), p.peerCandidates)
    }

    @Test fun malformedFramesRejected() {
        assertFailsWith<TransportException> { decodeMessage(byteArrayOf(8, 0, 0)) }
        assertFailsWith<TransportException> { decodeMessage(byteArrayOf(8, 0, 0, 0, 0, 9, 1)) }
        assertFailsWith<TransportException> { decodeMessage(byteArrayOf(42, 0, 0, 0, 0, 0)) }
        assertFailsWith<TransportException> { decodeMessage(encodeFrame(MsgType.HELLO, byteArrayOf(0, 5, 1))) }
        assertFailsWith<TransportException> { decodeMessage(encodeFrame(MsgType.PAIR, ByteArray(0))) }
    }

    @Test fun decodeFrameReportsConsumedForStream() {
        val a = encodeMessage(Msg.Hs3(byteArrayOf(1, 2)))
        val f = decodeFrame(a + encodeMessage(Msg.Punch))
        assertEquals(a.size, f.consumed)
        assertEquals(MsgType.HS3, f.type)
    }
}
