package ru.mobile.mys.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import ru.mobile.mys.central.NewMessage

@RunWith(AndroidJUnit4::class)
class VaultCentralStoreTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "c-${System.nanoTime()}")
    private val vault = Vault.create(dir, "pw".toByteArray(), opsLimit = 1, memLimit = 8L shl 20)
    private val store = VaultCentralStore(vault)

    @After fun tearDown() { vault.close(); Vault.wipe(dir); dir.delete() }

    @Test fun roomsAndSettings() {
        val conv = store.conversationForRoom(42, "комната")!!
        assertEquals(conv, store.conversationForRoom(42, null))
        assertNull(store.conversationForRoom(43, null, create = false))
        assertEquals(42L, store.roomOf(conv))
        assertEquals("комната", vault.conversations.get(conv)!!.title)
        store.setSetting("central.cursor.42", "7")
        store.setSetting("central.code.42", "1234567890")
        store.deleteSettings("central.cursor.")
        assertNull(store.setting("central.cursor.42"))
        assertEquals("1234567890", store.setting("central.code.42"))
        store.wipeConversations()
        assertTrue(vault.conversations.list("centralized").isEmpty())
    }

    @Test fun messageLifecycle() {
        val conv = store.conversationForRoom(1, "r")!!
        val out = store.add(NewMessage(conv, "out", "тело".toByteArray(), "pending", clientMsgId = "c1", replyAuthor = "b", replySnippet = "цит"))
        assertEquals(out, store.findOutByClientId(conv, "c1")!!.id)
        assertEquals(out, store.findUnconfirmedOutByBody(conv, "тело".toByteArray())!!.id)
        store.markSent(out, 100)
        assertNull(store.findUnconfirmedOutByBody(conv, "тело".toByteArray()))
        assertEquals("sent", store.get(out)!!.status)
        assertEquals(out, store.findByWire(conv, 100)!!.id)
        assertEquals("цит", vault.messages.get(out)!!.replySnippet)

        val extra = """{"attachments":[{"file":"x_a.png","name":"a.png","mime":"image/png","size":2,"kind":"image"}],"pinned":true}"""
        val media = store.add(NewMessage(conv, "in", ByteArray(0), "received", "b", 101, timestamp = 5))
        store.update(media, "подпись".toByteArray(), extra)
        assertEquals("a.png", vault.messages.get(media)!!.more.attachments.single().name)
        assertTrue(vault.messages.get(media)!!.pinned)
        store.putFile("x_a.png", byteArrayOf(1, 2))
        assertContentEquals(byteArrayOf(1, 2), store.file("x_a.png"))
        assertEquals(listOf(100L, 101L), store.wires(conv))
        assertEquals(5L, vault.messages.get(media)!!.receivedAt)
        store.delete(media)
        assertNull(store.get(media))
        assertNull(store.file("x_a.png"))
    }

    @Test fun oldAttachmentMovesOutOfMessage() {
        val conv = store.conversationForRoom(2, "r")!!
        val old = vault.messages.add(conv, "in", byteArrayOf(7), "received", kind = "image", filename = "b.png", wireSeq = 5)
        vault.db.execSQL("UPDATE messages SET media_ref='y_b.png' WHERE id=?", arrayOf(old))
        store.update(old, "".toByteArray(), null)
        assertContentEquals(byteArrayOf(7), store.file("y_b.png"))
        assertEquals("text", vault.messages.get(old)!!.kind)
    }
}
