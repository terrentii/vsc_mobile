package ru.mobile.mys.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import ru.mobile.mys.crypto.Memory

@RunWith(AndroidJUnit4::class)
class VaultTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var dir: File
    private val pw = "пароль".toByteArray()

    @Before fun setUp() { dir = File(ctx.cacheDir, "vault-${System.nanoTime()}") }
    @After fun tearDown() { Vault.wipe(dir); dir.delete() }

    // Быстрый KDF для тестов (8 МиБ, 1 проход); боевые параметры — по умолчанию.
    private fun create() = Vault.create(dir, pw, opsLimit = 1, memLimit = 8L shl 20)
    private fun open(password: ByteArray = pw, now: Long = 0) = Vault.open(dir, password, now)

    @Test fun createReopenPersists() {
        create().use { v ->
            v.conversations.add("decentralized", roomId = byteArrayOf(1, 2), title = "канал")
            v.settings.set("theme", "dark")
        }
        open().use { v ->
            val c = v.conversations.list("decentralized").single()
            assertContentEquals(byteArrayOf(1, 2), c.roomId)
            assertEquals("канал", c.title)
            assertEquals(c.id, v.conversations.getByRoomId(byteArrayOf(1, 2), "decentralized")!!.id)
            assertEquals("dark", v.settings.get("theme"))
        }
        assertFailsWith<VaultExists> { create() }
    }

    @Test fun searchIgnoresCaseAndLooksAtFileNames() = create().use { v ->
        val one = v.conversations.add("centralized", title = "раз")
        val two = v.conversations.add("centralized", title = "два")
        val p2p = v.conversations.add("decentralized", title = "три")
        val first = v.messages.add(one, "in", "Привет, Мыс".toByteArray(), "received")
        val second = v.messages.add(two, "out", "".toByteArray(), "sent", extra = """{"attachments":[{"file":"a","name":"МЫСЛИ.pdf","kind":"file"}]}""")
        val file = v.messages.add(p2p, "in", "мыс".toByteArray(), "received", kind = "file", filename = "фото.jpg")
        assertEquals(listOf(second, first), v.messages.search("мыс", "centralized").map { it.id })
        assertEquals(listOf(first), v.messages.search("мыс", "centralized", one).map { it.id })
        assertEquals(emptyList(), v.messages.search("мыс", "decentralized")) // содержимое файла — не текст
        assertEquals(listOf(file), v.messages.search("ФОТО", "decentralized").map { it.id })
    }

    @Test fun fileIsEncrypted() {
        create().close()
        val head = File(dir, "vault.db").readBytes().copyOf(15).decodeToString()
        assertFalse(head.startsWith("SQLite format"))
    }

    @Test fun wrongPasswordLocksOut() {
        create().close()
        assertFailsWith<WrongPassword> { open("нет".toByteArray(), now = 0) }
        assertFailsWith<VaultLocked> { open(now = 1_000) }
        open(now = 10_000).close()
        assertEquals(0, Sidecar.read(File(dir, "vault.meta")).failed)
    }

    @Test fun duressWipesAtThreshold() {
        create().close()
        val meta = File(dir, "vault.meta")
        Sidecar.read(meta).apply { wipeEnabled = true; wipeThreshold = 2 }.write(meta)
        assertFailsWith<WrongPassword> { open("нет".toByteArray(), now = 0) }
        assertFailsWith<WrongPassword> { open("нет".toByteArray(), now = 10_000_000) }
        assertFalse(Vault.exists(dir))
    }

    @Test fun changePassword() {
        create().use { v ->
            assertFailsWith<WrongPassword> { v.checkPassword("нет".toByteArray()) }
            v.checkPassword(pw)
            v.setPassword("новый".toByteArray())
        }
        assertFailsWith<WrongPassword> { open(now = 0) }
        open("новый".toByteArray(), now = 10_000_000).close()
    }

    @Test fun version5KeepsChannelsAndDropsOldKeys() {
        create().use { v ->
            // вернуть схему к версии 4, какой её оставило приложение 1.0.3
            v.db.execSQL("DROP TABLE p2p_memory")
            v.db.execSQL("ALTER TABLE conversations DROP COLUMN p2p_version")
            v.db.execSQL("CREATE TABLE ratchet_state (conversation_id INTEGER PRIMARY KEY REFERENCES conversations(id), state_blob BLOB NOT NULL, updated_at INTEGER NOT NULL)")
            v.db.version = 4
            v.db.execSQL("INSERT INTO conversations(id, mode, room_id, p2p_prs, created_at) VALUES(7, 'decentralized', x'01', x'02', 0)")
            v.db.execSQL("INSERT INTO ratchet_state VALUES(7, x'00', 0)")
            v.messages.add(7, "in", "давнее".toByteArray(), "received")
        }
        open().use { v ->
            assertEquals(1, v.conversations.get(7)!!.p2pVersion)
            assertEquals("давнее", v.messages.list(7).single().body!!.decodeToString())
            assertNull(v.peerMemory.load(7).rs1)
            assertFailsWith<Exception> { v.db.execSQL("INSERT INTO ratchet_state VALUES(8, x'00', 0)") }
        }
    }

    @Test fun messagesAndChannelAndDelete() {
        create().use { v ->
            val c = v.conversations.add("decentralized", roomId = byteArrayOf(9))
            v.conversations.setChannel(c, byteArrayOf(9), byteArrayOf(7, 7))
            assertContentEquals(byteArrayOf(7, 7), v.conversations.get(c)!!.p2pPrs)
            val out = v.messages.add(c, "out", "a".toByteArray(), "pending")
            v.messages.add(c, "in", "файл".toByteArray(), "received", kind = "file", filename = "x.txt", mimeType = "text/plain")
            v.messages.setStatus(out, "sent")
            assertEquals(listOf("sent", "received"), v.messages.list(c).map { it.status })
            assertEquals("x.txt", v.messages.list(c)[1].filename)
            v.peerMemory.save(c, Memory(byteArrayOf(1)))
            v.conversations.delete(c)
            assertNull(v.conversations.get(c))
            assertTrue(v.messages.list(c).isEmpty())
            assertNull(v.peerMemory.load(c).rs1)
        }
    }

    @Test fun pinnedAndLastMessage() {
        create().use { v ->
            val a = v.conversations.add("centralized", title = "A")
            val b = v.conversations.add("centralized", title = "B")
            v.messages.add(a, "out", "раз".toByteArray(), "sent")
            v.messages.add(a, "in", "два".toByteArray(), "received")
            v.conversations.setPinned(b, true)
            assertEquals(listOf(false, true), v.conversations.list("centralized").map { it.pinned })
            v.conversations.setListed(b, pinned = false, archived = true)
            assertEquals(false to true, v.conversations.get(b)!!.let { it.pinned to it.archived })
            val last = v.messages.lastByConversation("centralized")
            assertEquals("два", last[a]?.body?.decodeToString())
            assertFalse(b in last)
            assertTrue(v.messages.lastByConversation("decentralized").isEmpty())
        }
    }

    @Test fun claimOwnOnlyCentral() {
        create().use { v ->
            val room = v.conversations.add("centralized", title = "R")
            val chan = v.conversations.add("decentralized", title = "P")
            v.messages.add(room, "in", "моё".toByteArray(), "received", sender = "me")
            v.messages.add(room, "in", "чужое".toByteArray(), "received", sender = "other")
            v.messages.add(chan, "in", "p2p".toByteArray(), "received", sender = "me")
            v.messages.claimOwn("centralized", "me")
            assertEquals(listOf("out", "in"), v.messages.list(room).map { it.direction })
            assertEquals("in", v.messages.list(chan).single().direction)
            assertTrue(v.messages.list(room).first().sentAt != null)
        }
    }

    @Test fun settingsDeletePrefix() {
        create().use { v ->
            v.settings.set("central.cursor.1", "5")
            v.settings.set("central.cursor.2", "6")
            v.settings.set("central.token", "t")
            v.settings.deletePrefix("central.cursor.")
            assertNull(v.settings.get("central.cursor.1"))
            assertEquals("t", v.settings.get("central.token"))
        }
    }

    @Test fun withoutPinOpensByDeviceKeyUntilPinIsSet() {
        val device = BiometricKey(dir, requireAuth = false)
        Vault.createWithoutPin(dir)!!.use { it.settings.set("k", "v") }
        assertFalse(Vault.hasPin(dir))
        Vault.openWithKey(dir, device.open(device.decryptCipher()!!)).use { v ->
            assertEquals("v", v.settings.get("k"))
            v.setPassword(pw)
        }
        assertTrue(Vault.hasPin(dir))
        assertFailsWith<WrongPassword> { Vault.openWithKey(dir, device.open(device.decryptCipher()!!)) }
        open().close()
        device.disable()
    }

    @Test fun biometricWrapUnlocks() {
        val bio = BiometricKey(dir, requireAuth = false)
        create().use { v -> bio.seal(bio.encryptCipher(), v.key) }
        assertTrue(bio.isEnabled())
        val key = bio.open(bio.decryptCipher()!!)
        Vault.openWithKey(dir, key).use { assertTrue(it.conversations.list().isEmpty()) }
        bio.disable()
        assertFalse(bio.isEnabled())
        assertNull(bio.decryptCipher())
    }
}
