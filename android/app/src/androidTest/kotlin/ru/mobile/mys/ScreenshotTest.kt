package ru.mobile.mys

import android.Manifest
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.swipeLeft
import androidx.activity.compose.setContent
import ru.mobile.mys.ui.CropPhoto
import ru.mobile.mys.ui.MysTheme
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.onAllNodesWithContentDescription
import ru.mobile.mys.central.Outgoing
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import ru.mobile.mys.storage.Vault

/**
 * Кадры экранов для визуальной проверки (adb screencap чёрный из-за FLAG_SECURE —
 * снимаем отрисовкой Compose). Только по аргументу `screenshots=1`;
 * файлы — в /sdcard/Android/media/ru.mobile.mys/.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val chain: RuleChain = RuleChain.outerRule(GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS))
        .around(object : ExternalResource() {
            override fun before() {
                runBlocking { AppGraph.lock()?.join() }
                Vault.wipe(AppGraph.vaultDir)
            }
        }).around(compose)

    private fun shot(name: String) {
        compose.waitForIdle()
        val dir = File(compose.activity.externalMediaDirs.first(), "").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { compose.onAllNodes(isRoot())[0].captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun waitText(t: String) = try {
        compose.waitUntil(30_000) { compose.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) { shot("timeout"); throw e } // кадр того, что было на экране

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        Thread.sleep(600)
    }

    /** Нужен server/dev.sh на компьютере: -e screenshots 1 -e centralUrl http://10.0.2.2:8000 (аккаунт demo/demo). */
    @Test fun screens() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("screenshots") == "1")
        for (dark in listOf(true, false)) {
            compose.runOnUiThread { AppGraph.changeTheme(if (dark) "dark" else "light") }
            val n = if (dark) "d" else "l"
            waitText("ОТКРЫТЬ P2P")
            shot("$n-login")
            runBlocking { AppGraph.central!!.login(args.getString("centralUrl")!!, "demo", "demo") }
            AppGraph.changed()
            waitText("Избранное")
            Thread.sleep(1_500)
            shot("$n-list")
            compose.onNodeWithText("alex").performTouchInput { longClick() }
            waitText("О чате")
            shot("$n-list-menu")
            back()
            compose.onNodeWithText("alex").performClick()
            Thread.sleep(2_000)
            shot("$n-dialog")
            back()
            compose.onNodeWithText("Проект МЫС").performClick()
            Thread.sleep(2_000)
            shot("$n-room")
            compose.onNodeWithContentDescription("Ещё").performClick()
            waitText("О чате")
            compose.onNodeWithText("О чате").performClick()
            Thread.sleep(1_500)
            shot("$n-about")
            back(); back()
            compose.onNodeWithContentDescription("Настройки").performClick()
            Thread.sleep(1_500)
            shot("$n-settings")
            back()
            Thread.sleep(500)
            val v = AppGraph.vault!!
            if (dark) {
                val conv = v.conversations.add(DECENTRALIZED, roomId = byteArrayOf(1), title = "Алиса")
                v.conversations.add(DECENTRALIZED, roomId = byteArrayOf(2), title = "Работа")
                v.messages.add(conv, "in", "Привет! Проверим канал".toByteArray(), "received")
                v.messages.add(conv, "out", "Вижу тебя. Это длинное сообщение, чтобы посмотреть, как время встаёт после последней строки".toByteArray(), "sent")
                v.messages.add(conv, "out", "А это ещё в пути".toByteArray(), "pending")
                v.messages.add(conv, "in", "Смотри:\n```\nfun main() {\n    println(\"МЫС\")\n}\n```".toByteArray(), "received")
                v.messages.add(conv, "in", ByteArray(90_000), "received", kind = "file", filename = "чертёж-узла.pdf")
            }
            AppGraph.changed()
            compose.onNodeWithText("P2P").performClick()
            waitText("Алиса")
            Thread.sleep(800)
            shot("$n-p2p")
            tap("Новый канал")
            compose.onNodeWithText("ПРИДУМАТЬ ФРАЗУ").performClick()
            Thread.sleep(500)
            shot("$n-p2p-phrase")
            back()
            compose.onNodeWithText("Алиса").performClick()
            waitText("Смотри")
            compose.onNodeWithTag("message").performTextReplacement("Сообщение в две\nстроки") // во втором проходе поле уже заполнено черновиком
            Thread.sleep(800)
            shot("$n-p2p-chat")
            val conv = v.conversations.list(DECENTRALIZED).first { it.title == "Алиса" }.id
            AppGraph.strangers[conv] = true
            waitText("Не узнали собеседника")
            Thread.sleep(500)
            shot("$n-p2p-stranger")
            AppGraph.strangers.remove(conv)
            compose.onNodeWithText("чертёж-узла.pdf").performTouchInput { longClick() }
            waitText("Сохранить")
            Thread.sleep(400)
            shot("$n-message-menu")
            back(); back(); back()
            runBlocking { AppGraph.central!!.logout() }
            AppGraph.changed()
        }
    }

    private fun tap(label: String) = compose.onNodeWithContentDescription(label).performClick()

    /** Сообщения всех видов в новой комнате. Сервер и аккаунт — как в [screens]. */
    @Test fun messages() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("screenshots") == "1")
        waitText("ОТКРЫТЬ P2P")
        val central = AppGraph.central!!
        runBlocking { central.login(args.getString("centralUrl")!!, "demo", "demo") }
        compose.runOnUiThread { AppGraph.changeTheme(if (args.getString("light") == "1") "light" else "dark") }
        AppGraph.changed()
        waitText("Избранное")

        fun picture(n: Int, w: Int, h: Int): Outgoing {
            val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(b).apply {
                drawColor(listOf(0xFF2E5E4E, 0xFF8A5A2B, 0xFF3B4F8A, 0xFF7A2E4A)[n % 4].toInt())
                drawCircle(w / 2f, h / 2f, minOf(w, h) / 3f, android.graphics.Paint().apply { color = 0xFFF3E9D2.toInt() })
            }
            val bytes = java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
            return Outgoing("фото$n.jpg", "image/jpeg", bytes.size.toLong(), thumb = bytes, w = w, h = h) { bytes.inputStream() }
        }
        runBlocking { central.metas.value.filterValues { it.title == "Проверка" }.keys.forEach { old -> central.roomOp(old) { deleteRoom(it) } } }
        val conv = runBlocking { central.createRoom("Проверка") }
        runBlocking {
            central.send(conv, "Альбом с подписью", files = listOf(picture(0, 1200, 800), picture(1, 800, 1200), picture(2, 1000, 1000)))
            central.send(conv, "Вот https://example.org/page и `git log`")
            central.send(conv, "", files = listOf(Outgoing("Отчёт.pdf", "application/pdf", 300_000) { ByteArray(300_000).inputStream() }))
        }
        AppGraph.changed()
        waitText("Проверка")
        compose.onNodeWithText("Проверка").performClick()
        waitText("Отчёт.pdf")

        tap("Прикрепить")
        waitText("Мои GIF")
        Thread.sleep(400)
        shot("m-attach")
        compose.onNodeWithText("Опрос").performClick()
        compose.onNodeWithTag("question").performTextInput("Когда встречаемся?")
        compose.onNodeWithTag("option1").performTextInput("В субботу")
        compose.onNodeWithTag("option2").performTextInput("В воскресенье")
        Thread.sleep(500)
        shot("m-poll-new")
        compose.onNodeWithText("ОТПРАВИТЬ").performScrollTo().performClick()
        waitText("Голосов пока нет")
        compose.onNodeWithText("В субботу").performClick()
        waitText("100%")

        tap("Голосовое сообщение")
        val until = System.currentTimeMillis() + 2_500
        compose.waitUntil(5_000) { System.currentTimeMillis() > until } // в отличие от sleep двигает часы экрана
        shot("m-record")
        tap("Отправить")
        Thread.sleep(700)
        shot("m-sent")
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Слушать").fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(1_500)
        shot("m-room")

        compose.onNodeWithText("Когда встречаемся?").performTouchInput { longClick() }
        waitText("Закрыть опрос")
        Thread.sleep(400)
        shot("m-menu")
        compose.onNodeWithText("Закрепить").performClick()
        waitText("Опрос: Когда встречаемся?")
        compose.onNodeWithText("Отчёт.pdf").performTouchInput { longClick() }
        waitText("Выбрать")
        compose.onNodeWithText("Выбрать").performClick()
        compose.onNodeWithText("Когда встречаемся?").performClick()
        waitText("2 сообщения")
        Thread.sleep(400)
        shot("m-select")
        tap("Переслать")
        waitText("Найти чат")
        Thread.sleep(800)
        shot("m-forward")
        compose.onAllNodesWithText("Избранное")[0].performClick()
        waitText("Переслано от")
        Thread.sleep(1_500)
        shot("m-forwarded")

        val at = System.currentTimeMillis() + 7_200_000
        runBlocking { central.schedule(conv, "Напомнить про отчёт", at, null) }
        back()
        compose.onNodeWithText("Проверка").performClick()
        waitText("Опрос: Когда встречаемся?")
        tap("Ещё")
        waitText("Отложенные")
        compose.onNodeWithText("Отложенные").performClick()
        waitText("Напомнить про отчёт")
        Thread.sleep(400)
        shot("m-scheduled")
        back()
        compose.onNodeWithText("Опрос: Когда встречаемся?").performClick()
        Thread.sleep(1_000)
        compose.onNodeWithTag("messages").performTouchInput { swipeDown() }
        Thread.sleep(1_500)
        shot("m-album")
        compose.onNodeWithContentDescription("фото0.jpg").performClick()
        waitText("1 из 3")
        Thread.sleep(1_000)
        shot("m-viewer")
        tap("Закрыть")
        runBlocking { central.roomOp(conv) { deleteRoom(it) }; central.logout() }
    }

    /** Поиск, профиль и настройки. Имя demo в конце убираем. */
    @Test fun people() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("screenshots") == "1")
        waitText("ОТКРЫТЬ P2P")
        val central = AppGraph.central!!
        runBlocking { central.login(args.getString("centralUrl")!!, "demo", "demo") }
        compose.runOnUiThread { AppGraph.changeTheme(if (args.getString("light") == "1") "light" else "dark") }
        AppGraph.changed()
        waitText("Избранное")

        tap("Поиск")
        compose.onNodeWithTag("search").performTextInput("ме")
        waitText("СООБЩЕНИ")
        Thread.sleep(400)
        shot("p-search")
        compose.onNodeWithTag("search").performTextReplacement("запуск локально")
        // Счётчик не годится: у «ме» тоже одно-два сообщения, а новый поиск приходит через 200 мс
        val hit = hasText("nix develop", substring = true) and hasClickAction()
        compose.waitUntil(10_000) { compose.onAllNodes(hit).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodes(hit)[0].performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("Ещё").fetchSemanticsNodes().isNotEmpty() } // чат открылся
        Thread.sleep(700)
        shot("p-found")
        back()
        compose.onNodeWithTag("search").assertTextContains("запуск локально")
        back()

        val photo = File(compose.activity.cacheDir, "photo.jpg")
        android.graphics.Bitmap.createBitmap(1600, 1000, Bitmap.Config.ARGB_8888).apply {
            android.graphics.Canvas(this).apply {
                drawColor(0xFF2E5E4E.toInt())
                drawCircle(1100f, 500f, 300f, android.graphics.Paint().apply { color = 0xFFF3E9D2.toInt() })
            }
            photo.outputStream().use { compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
        tap("Настройки")
        waitText("ЗАДАТЬ ИМЯ")
        compose.onNodeWithText("ЗАДАТЬ ИМЯ").performClick()
        compose.onNodeWithTag("prompt").performTextInput("Дмитрий Мыс")
        compose.onNodeWithText("СОХРАНИТЬ").performClick()
        waitText("Логин: demo")
        back()
        tap("Настройки")
        waitText("УБРАТЬ ФОТО")
        Thread.sleep(1_000)
        shot("p-settings")
        compose.onNodeWithText("СМЕНИТЬ ПАРОЛЬ").performScrollTo()
        Thread.sleep(300)
        shot("p-settings-end")
        compose.onNodeWithText("СМЕНИТЬ ПАРОЛЬ").performClick()
        compose.onNodeWithTag("password_old").performTextInput("не тот")
        compose.onNodeWithTag("password_new").performTextInput("demo")
        compose.onNodeWithTag("password_again").performTextInput("demo")
        compose.onAllNodesWithText("СМЕНИТЬ ПАРОЛЬ").let { it[it.fetchSemanticsNodes().lastIndex] }.performClick()
        waitText("Текущий пароль не подошёл")
        shot("p-password")
        back()
        back()
        compose.onNodeWithText("Проект МЫС").performClick()
        waitText("Дмитрий Мыс")
        Thread.sleep(1_000)
        shot("p-room")
        compose.onNodeWithText("Проект МЫС").performClick() // название в шапке
        waitText("УЧАСТНИКИ")
        Thread.sleep(800)
        shot("p-about")
        runBlocking { central.api().setMe(name = ""); central.logout() }

        var done: ByteArray? = null
        compose.runOnUiThread {
            compose.activity.setContent { MysTheme(AppGraph.dark) { CropPhoto(android.net.Uri.fromFile(photo), {}) { done = it } } }
        }
        waitText("Сдвиньте")
        compose.onNodeWithTag("crop", useUnmergedTree = true).performTouchInput { swipeLeft(startX = right * 0.9f, endX = right * 0.3f) }
        Thread.sleep(300)
        shot("p-crop")
        compose.onNodeWithText("ГОТОВО").performClick()
        compose.waitForIdle()
        val out = android.graphics.BitmapFactory.decodeByteArray(done!!, 0, done!!.size)
        org.junit.Assert.assertEquals(512, out.width)
        org.junit.Assert.assertEquals(512, out.height)
    }

    private fun players(v: android.view.View): List<android.widget.VideoView> = when (v) {
        is android.widget.VideoView -> listOf(v)
        is android.view.ViewGroup -> (0 until v.childCount).flatMap { players(v.getChildAt(it)) }
        else -> emptyList()
    }

    /** В чате с alex заранее лежат видео clip.mp4 и anim.gif. */
    @Test fun video() {
        val args = androidx.test.platform.app.InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("screenshots") == "1")
        waitText("ОТКРЫТЬ P2P")
        val central = AppGraph.central!!
        runBlocking { central.login(args.getString("centralUrl")!!, "demo", "demo") }
        compose.runOnUiThread { AppGraph.changeTheme(if (args.getString("light") == "1") "light" else "dark") }
        AppGraph.changed()
        waitText("alex")
        compose.onAllNodesWithText("alex")[0].performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("clip.mp4").fetchSemanticsNodes().isNotEmpty() }
        Thread.sleep(2_500)
        shot("v-chat")
        compose.onAllNodesWithContentDescription("clip.mp4")[0].performClick()
        compose.waitUntil(20_000) { players(compose.activity.window.decorView).any { it.isPlaying && it.currentPosition > 300 } }
        tap("Закрыть")
        tap("Прикрепить")
        waitText("Мои GIF")
        compose.onNodeWithText("Мои GIF").performClick()
        compose.waitUntil(20_000) { compose.onAllNodesWithText("Загружаем…").fetchSemanticsNodes().isEmpty() }
        Thread.sleep(1_500)
        shot("v-gifs")
        back()
        runBlocking { central.logout() }
    }
}
