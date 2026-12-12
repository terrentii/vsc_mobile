package ru.mobile.mys.central

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue

/** Закрепление и архив на двух устройствах одного человека. Нужен запущенный сервер: MYS_SERVER=http://localhost:8000 */
class ArchiveSyncTest {
    @Test fun sameOnBothDevices() = runBlocking {
        val url = System.getenv("MYS_SERVER")
        assumeTrue(url != null)
        val login = "t" + UUID.randomUUID().toString().take(8)
        val (s1, s2) = MemoryCentralStore() to MemoryCentralStore()
        val (one, two) = CentralService(s1, roomPollMs = 0) to CentralService(s2, roomPollMs = 0)
        try {
            one.login(url!!, login, "пароль-теста", register = true)
            val c1 = one.createRoom("Архивная")
            two.login(url, login, "пароль-теста")
            val c2 = s2.conversationForRoom(s1.roomOf(c1), null, create = false)!!
            withTimeout(5_000) { while (!two.liveConnected) delay(20) }

            suspend fun expect(pinned: Boolean, archived: Boolean) {
                withTimeout(5_000) { while (s2.listed[c2] != pinned to archived) delay(20) }
                assertEquals(pinned to archived, two.meta(c2)!!.let { it.pinned to it.archived })
            }
            one.roomOp(c1) { setPinned(it, true) }
            expect(pinned = true, archived = false)
            one.roomOp(c1) { setArchived(it, true) }
            expect(pinned = false, archived = true)
            one.roomOp(c1) { setArchived(it, false) }
            expect(pinned = false, archived = false)
        } finally {
            one.stop()
            two.stop()
        }
    }
}
