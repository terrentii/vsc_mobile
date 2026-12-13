package ru.mobile.mys.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import ru.mobile.mys.crypto.Memory

@RunWith(AndroidJUnit4::class)
class VaultP2PStoreTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "p2p-${System.nanoTime()}")
    private val vault = Vault.create(dir, "pw".toByteArray(), opsLimit = 1, memLimit = 8L shl 20)
    private val store = VaultP2PStore(vault)

    @After fun tearDown() { vault.close(); Vault.wipe(dir); dir.delete() }

    @Test fun channelAndMemory() {
        val id = store.add(byteArrayOf(1, 2))
        assertEquals(id, store.find(byteArrayOf(1, 2)))
        assertNull(store.find(byteArrayOf(3)))
        store.channel(id)!!.let { assertEquals(1, it.version); assertNull(it.prs) }
        store.setChannel(id, byteArrayOf(3), byteArrayOf(9))
        val c = store.channel(store.find(byteArrayOf(3))!!)!!
        assertEquals(2, c.version)
        assertContentEquals(byteArrayOf(9), c.prs)
        assertEquals("decentralized", vault.conversations.get(id)!!.mode)

        assertNull(store.loadMemory(id).rs1)
        store.saveMemory(id, Memory(byteArrayOf(1)))
        store.saveMemory(id, Memory(byteArrayOf(2), byteArrayOf(1)))
        assertContentEquals(byteArrayOf(2), store.loadMemory(id).rs1)
        assertContentEquals(byteArrayOf(1), store.loadMemory(id).rs2)
    }

    @Test fun sessionStoreWritesVault() {
        val id = store.add(byteArrayOf(3))
        val s = store.session(id)
        val out = s.addOutgoing("a".toByteArray(), "pending")
        s.setStatus(out, "sent")
        val inId = s.receive("файл".toByteArray(), "file", "x.txt", "text/plain")
        assertEquals(listOf("sent", "received"), vault.messages.list(id).map { it.status })
        assertEquals("x.txt", vault.messages.get(inId)!!.filename)
    }
}
