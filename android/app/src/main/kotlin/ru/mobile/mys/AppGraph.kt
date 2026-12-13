package ru.mobile.mys

import ru.mobile.mys.mesh.LinkCrypto
import ru.mobile.mys.mesh.MeshConfig
import ru.mobile.mys.mesh.MeshInternet
import ru.mobile.mys.mesh.MeshNode
import ru.mobile.mys.mesh.WsWire
import ru.mobile.mys.radio.BleMesh
import okhttp3.OkHttpClient
import android.content.Context
import androidx.core.content.ContextCompat
import android.content.IntentFilter
import android.content.Intent
import android.content.BroadcastReceiver
import android.bluetooth.BluetoothAdapter
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.mobile.mys.central.AuthException
import ru.mobile.mys.central.CentralEvent
import ru.mobile.mys.central.CentralService
import ru.mobile.mys.central.NetworkException
import ru.mobile.mys.central.ServerException
import ru.mobile.mys.crypto.Ristretto
import ru.mobile.mys.p2p.P2PEvent
import ru.mobile.mys.p2p.P2PService
import ru.mobile.mys.p2p.PakeException
import ru.mobile.mys.p2p.PeerUnavailable
import ru.mobile.mys.p2p.PhraseNeeded
import ru.mobile.mys.p2p.RendezvousException
import ru.mobile.mys.p2p.TransportException
import ru.mobile.mys.storage.BiometricKey
import ru.mobile.mys.storage.Vault
import ru.mobile.mys.storage.VaultCentralStore
import ru.mobile.mys.storage.VaultP2PStore
import ru.mobile.mys.ui.forgetImages
import ru.mobile.mys.ui.preview
import ru.mobile.mys.webrtc.WebRtcLink

const val DECENTRALIZED = "decentralized"
const val CENTRALIZED = "centralized"

/**
 * Состояние процесса: открытый vault и сервисы режимов. Живёт, пока жив процесс
 * (его держит [MysService]). UI читает Compose-состояние отсюда и перечитывает
 * vault по [tick].
 */
object AppGraph {
    const val DEFAULT_SERVER = "https://soufos.ru"
    const val K_SERVER = "app.server"
    /** Как узнавать о сообщениях в фоне: google, own или off. */
    const val K_BACKGROUND = "app.background"
    private const val K_ASKED_BATTERY = "app.asked_battery"
    private const val K_ASKED_NEAR = "app.asked_near"
    const val K_AUTOLOCK = "app.autolock_min"
    const val K_NOTIFY_TEXT = "app.notify_text"
    const val K_SCREENSHOTS = "app.screenshots"
    const val P2P_WAIT_MS = 5 * 60_000L
    // Ключи mesh — как у десктопа (mys_mesh/prefs.py).
    const val K_MESH = "mesh.enabled"
    const val K_MESH_RELAY = "mesh.relay"
    const val K_MESH_NODES = "mesh.nodes"
    const val K_MESH_PEERS = "mesh.peers"
    const val K_MESH_BLE = "mesh.ble"

    private lateinit var app: Context
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var vault: Vault? by mutableStateOf(null)
        private set
    var p2p: P2PService? = null
        private set
    var central: CentralService? = null
        private set
    var mesh: MeshNode? = null
        private set
    var meshNet: MeshInternet? = null
        private set
    var ble: BleMesh? = null
        private set

    /** Растёт на любое изменение данных — экраны перечитывают vault. */
    val tick = mutableIntStateOf(0)

    /** P2P: беседы с живым каналом и сроки ожидания пира (epoch ms). */
    val online = mutableStateMapOf<Long, Boolean>()
    val waiting = mutableStateMapOf<Long, Long>()
    /** P2P: фраза верна, но собеседника не узнали — ждём ответа человека. */
    val strangers = mutableStateMapOf<Long, Boolean>()
    /** P2P: путь живого канала — "direct" (WebRTC) или "mesh"; нет записи — через сервер. */
    val path = mutableStateMapOf<Long, String>()
    /** «Центр», диалог: собеседник печатает — до этого момента (epoch ms). */
    val typing = mutableStateMapOf<Long, Long>()
    /** Черновики: беседа → неотправленный текст (в памяти, пока открыто хранилище). */
    val drafts = mutableStateMapOf<Long, String>()
    /** ПИН только что поставили — предложить вход по отпечатку (один раз). */
    var offerBiometric by mutableStateOf(false)

    /** Беседа, которую просят открыть нажатием на уведомление. */
    var opening by mutableStateOf<Long?>(null)
    /** Держим связь сами, а телефон приложение усыпляет: один раз спросить разрешение. */
    var askBattery by mutableStateOf(false)
    /** Сигналы Google сейчас работают. */
    var pushReady by mutableStateOf(false)
        private set

    /** Тексты ошибок для баннера. */
    val errors = MutableSharedFlow<String>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** ПИН выключен: приложение открывается само. */
    var pinless by mutableStateOf(false)
        private set

    /** system, light или dark. */
    var theme by mutableStateOf("system")
        private set
    var systemDark by mutableStateOf(true)
    val dark get() = if (theme == "system") systemDark else theme == "dark"

    /** Скриншоты и превью в «Недавних» разрешены (только пока хранилище открыто). */
    var screenshots by mutableStateOf(false)
        private set

    fun allowScreenshots(on: Boolean) { setSetting(K_SCREENSHOTS, if (on) "1" else "0"); screenshots = on }

    fun notifyText() = setting(K_NOTIFY_TEXT, "0") == "1"

    @Volatile var foreground = false
        set(value) { field = value; central?.active = value; if (!value) leftAt = SystemClock.elapsedRealtime() }
    @Volatile private var resuming: Job? = null
    @Volatile private var lastInteraction = SystemClock.elapsedRealtime()
    private var collectors: List<Job> = emptyList()
    private val connectJobs = ConcurrentHashMap<Long, Job>()

    val vaultDir: File get() = File(app.filesDir, "vault")

    fun init(ctx: Context) {
        app = ctx.applicationContext
        theme = prefs().getString("theme", null)
            ?: if (prefs().contains("dark")) (if (prefs().getBoolean("dark", true)) "dark" else "light") else "system" // до 0.4 был только флаг
        // Bluetooth выключили и включили: прежние связи мертвы, поднимаем заново
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                    BluetoothAdapter.STATE_OFF -> { ble?.stop(); ble = null }
                    BluetoothAdapter.STATE_ON -> startBle()
                }
            }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun changeTheme(value: String) {
        theme = value
        prefs().edit().putString("theme", value).apply()
    }

    // Тема — до разблокировки, поэтому вне vault; секретного в ней нет.
    private fun prefs() = app.getSharedPreferences("ui", Context.MODE_PRIVATE)

    fun changed() { tick.intValue++ }

    fun appContext(): Context = app

    fun setting(key: String, default: String): String = vault?.settings?.get(key) ?: default

    fun setSetting(key: String, value: String) { vault?.settings?.set(key, value) }

    fun serverUrl() = setting(K_SERVER, DEFAULT_SERVER)

    fun rendezvousUrl(server: String = serverUrl()): String {
        val s = server.trimEnd('/')
        return when {
            s.startsWith("https://") -> "wss://" + s.removePrefix("https://")
            s.startsWith("http://") -> "ws://" + s.removePrefix("http://")
            else -> s
        } + "/p2p"
    }

    /** STUN на хосте сервера (coturn, 3478/udp); в локалке и на эмуляторе хватает host-кандидатов. */
    private fun iceServers(server: String): List<String> {
        val host = server.substringAfter("://").substringBefore('/').substringBefore(':')
        val local = host == "localhost" || host.startsWith("127.") || host.startsWith("10.0.2.") || host.startsWith("192.168.")
        return if (local) emptyList() else listOf("stun:$host:3478")
    }

    // До 1.0.1 здесь были «1» и «0»
    fun background() = when (val v = setting(K_BACKGROUND, "google")) { "0" -> "off"; "1" -> "google"; else -> v }

    fun setBackground(mode: String) {
        setSetting(K_BACKGROUND, mode)
        updateBackground()
        scope.launch { registerPush() }
    }

    /** Своя связь нужна, если выбрали её или Google недоступен. Живому P2P-каналу — в любом случае, кроме «выключено». */
    private fun updateBackground() {
        val v = vault ?: return
        val mode = background()
        pushReady = Push.ready(app) && central?.hasSavedSession() == true
        val own = mode == "own" || (mode == "google" && !pushReady)
        if (own) KeepAlive.start(app) else KeepAlive.stop(app)
        if (own || (mode != "off" && (online.containsValue(true) || waiting.isNotEmpty() || strangers.isNotEmpty()))) {
            runCatching { MysService.start(app) } // из фона Android может и не разрешить
        } else MysService.stop(app)
        if (own && central?.session != null && v.settings.get(K_ASKED_BATTERY) == null && !KeepAlive.allowed(app)) askBattery = true
    }

    fun batteryAnswered() { askBattery = false; setSetting(K_ASKED_BATTERY, "1") }

    private val pushLock = Mutex()
    /** Вход, для которого сервер уже знает адрес телефона (или отказ): при каждом переподключении не повторяем. */
    private var pushFor: String? = null

    suspend fun registerPush() = pushLock.withLock {
        val c = central ?: return@withLock
        val token = c.session?.token ?: return@withLock
        val mode = background()
        if (pushFor == mode + token) return@withLock
        try {
            if (mode == "google") Push.register(app, c.api()) else Push.forget(app, c.api())
            pushFor = mode + token
        } catch (e: TimeoutCancellationException) {
            // Google не ответил: пока держим связь сами, после переподключения попробуем снова
        } catch (e: CancellationException) {
            throw e
        } catch (e: NetworkException) {
            return@withLock // связи нет; прежняя регистрация, если была, в силе
        } catch (e: Exception) {
            if (mode == "google") runCatching { Push.forget(app, null) }
            pushFor = mode + token
        }
        updateBackground()
    }

    /** Открыть хранилище, если закрыто, и забрать новое. false — без ПИНа не открыть. */
    suspend fun wake(asleep: Boolean = true): Boolean {
        if (!Vault.exists(vaultDir)) return true
        KeepAlive.brief(app, 30_000)
        if (!openWithoutPin()) return false
        resuming?.join()
        central?.poke(asleep)
        return true
    }

    @Volatile private var leftAt = 0L

    /** Вернулись в приложение: за время сна соединение могло умереть. */
    fun returned() {
        Notifications.seen(app)
        if (leftAt != 0L && SystemClock.elapsedRealtime() - leftAt > 30_000) scope.launch { central?.poke() }
    }

    fun autolockMinutes() = setting(K_AUTOLOCK, "10").toInt()

    /** Стартовые узлы: публичный узел нашего сервера + свои из настроек. */
    fun meshBootstrap(server: String = serverUrl()): List<String> =
        listOf(rendezvousUrl(server).removeSuffix("/p2p") + "/mesh") +
            setting(K_MESH_NODES, "").lines().map { it.trim() }.filter { it.startsWith("wss://") || it.startsWith("ws://") }

    /** Mesh-узел + интернет-связь с публичными узлами; выученные адреса — в vault. */
    private fun startMesh(v: Vault, server: String): MeshNode {
        val node = MeshNode(LinkCrypto(sodium, sodium), MeshConfig(relay = v.settings.get(K_MESH_RELAY) != "0"))
        node.learnUrls(v.settings.get(K_MESH_PEERS).orEmpty().lines().filter { it.isNotBlank() })
        node.onPeers = { runCatching { v.settings.set(K_MESH_PEERS, node.knownUrls.joinToString("\n")) } }
        val http = OkHttpClient()
        val net = MeshInternet(node, { meshBootstrap(server) }, { WsWire.connect(http, it) })
        net.start(scope)
        mesh = node
        meshNet = net
        if (v.settings.get(K_MESH_BLE) != "0") ble = newBle(node)
        return node
    }

    /** Bluetooth-mesh (в фоне, пока жив процесс); без разрешений или с выключенным BT — молча нет. */
    fun startBle() {
        val node = mesh ?: return
        if (ble == null && setting(K_MESH_BLE, "1") == "1") ble = newBle(node)
    }

    private fun newBle(node: MeshNode) =
        if (!BleMesh.hasPermissions(app)) null else BleMesh(app, node, scope).takeIf { runCatching { it.start() }.getOrDefault(false) }

    /** Без разрешения телефоны рядом друг друга не найдут. Спрашиваем один раз, когда открыли P2P. */
    fun shouldAskNear() = mesh != null && setting(K_MESH_BLE, "1") == "1" && setting(K_ASKED_NEAR, "").isEmpty() && !BleMesh.hasPermissions(app)

    fun nearAnswered() = setSetting(K_ASKED_NEAR, "1")

    fun setBle(on: Boolean) {
        setSetting(K_MESH_BLE, if (on) "1" else "0")
        if (on) startBle() else { ble?.stop(); ble = null }
    }

    private fun deviceKey() = BiometricKey(vaultDir, requireAuth = false)

    /** Первый запуск или вход без ПИНа. false — нужен экран ПИНа. Argon2id и Keystore: не с главного потока. */
    @Synchronized
    fun openWithoutPin(): Boolean {
        if (vault != null) return true
        if (!Vault.exists(vaultDir)) {
            unlocked(Vault.createWithoutPin(vaultDir) ?: return false)
            return true
        }
        val device = deviceKey()
        val v = runCatching {
            val key = device.open(device.decryptCipher() ?: return false)
            Vault.openWithKey(vaultDir, key).also { key.fill(0) }
        }.getOrElse { return false }
        unlocked(v)
        return true
    }

    /** Включить или сменить ПИН; [old] — текущий, если он есть. */
    fun setPin(old: String?, new: String) {
        val v = vault ?: return
        old?.let { v.checkPassword(it.toByteArray()) }
        v.setPassword(new.toByteArray())
        // Ключ БД сменился: прежние обёртки больше не подходят
        deviceKey().disable()
        BiometricKey(vaultDir).disable()
        pinless = false
    }

    /** Открывать без ПИНа. Сам ПИН остаётся запасным ключом на случай сбоя Keystore. */
    fun dropPin(old: String) {
        val v = vault ?: return
        v.checkPassword(old.toByteArray())
        val device = deviceKey()
        device.seal(device.encryptCipher(), v.key)
        BiometricKey(vaultDir).disable()
        pinless = true
    }

    /** Vault открыт — поднять сервисы режимов и фон. */
    fun unlocked(v: Vault) {
        val server = v.settings.get(K_SERVER) ?: DEFAULT_SERVER
        val ice = iceServers(server)
        val node = if (v.settings.get(K_MESH) != "0") startMesh(v, server) else null
        val p = P2PService(
            VaultP2PStore(v), rendezvousUrl(server), Ristretto(sodium),
            directLinks = { WebRtcLink(app, ice) }, mesh = node,
        )
        val c = CentralService(VaultCentralStore(v), onWire = { KeepAlive.brief(app) })
        p2p = p
        central = c
        c.active = foreground
        collectors = listOf(
            scope.launch {
                p.events.collect { e ->
                    when (e) {
                        is P2PEvent.State -> {
                            online[e.conversationId] = e.connected
                            strangers.remove(e.conversationId)
                            updateBackground()
                            if (!e.connected) path.remove(e.conversationId)
                        }
                        is P2PEvent.Stranger -> {
                            strangers[e.conversationId] = true
                            updateBackground()
                        }
                        is P2PEvent.Path -> when {
                            e.mesh -> path[e.conversationId] = "mesh"
                            e.direct -> path[e.conversationId] = "direct"
                            else -> path.remove(e.conversationId)
                        }
                        is P2PEvent.Error -> errors.tryEmit(p2pMessage(e.error))
                        is P2PEvent.Message -> notifyIfBackground(e.conversationId, e.messageId)
                    }
                    changed()
                }
            },
            scope.launch {
                c.events.collect { e ->
                    if (e is CentralEvent.State && e.state in setOf("synced", "connected")) launch { registerPush() }
                    if (e is CentralEvent.Error) errors.tryEmit(centralMessage(e.error))
                    if (e is CentralEvent.Room && e.kind == "typing") typing[e.conversationId] = System.currentTimeMillis() + 5_000
                    if (e is CentralEvent.Room && e.kind == "presence") typing.remove(e.conversationId)
                    if (e is CentralEvent.Message && e.messageId != 0L && v.messages.get(e.messageId)?.direction == "in") {
                        typing.remove(e.conversationId)
                        notifyIfBackground(e.conversationId, e.messageId)
                    }
                    changed()
                }
            },
        )
        screenshots = v.settings.get(K_SCREENSHOTS) == "1"
        pinless = deviceKey().isEnabled()
        vault = v
        touch()
        resuming = if (!c.hasSavedSession()) null else scope.launch {
            runCatching { c.resume() }.onFailure { errors.tryEmit(centralMessage(it)) }
            changed()
        }
        updateBackground()
    }

    /** Закрыть всё: сервисы, vault, фон. Job — дождаться закрытия vault. */
    fun lock(): Job? {
        val v = vault ?: return null
        val p = p2p
        val c = central
        val node = mesh
        ble?.stop()
        ble = null
        meshNet?.stop()
        meshNet = null
        mesh = null
        collectors.forEach { it.cancel() }
        connectJobs.values.forEach { it.cancel() }
        connectJobs.clear()
        p2p = null
        central = null
        vault = null
        online.clear()
        waiting.clear()
        strangers.clear()
        path.clear()
        drafts.clear()
        askBattery = false
        pushFor = null
        screenshots = false
        forgetImages()
        MysService.stop(app)
        KeepAlive.stop(app)
        return scope.launch {
            runCatching { p?.stop() }
            runCatching { node?.close() }
            runCatching { c?.stop() }
            v.close()
        }
    }

    fun touch() { lastInteraction = SystemClock.elapsedRealtime() }

    /** При возврате в приложение после бездействия — замок. */
    fun checkAutoLock() {
        if (vault == null || pinless) return
        val minutes = autolockMinutes()
        if (minutes > 0 && SystemClock.elapsedRealtime() - lastInteraction > minutes * 60_000L) lock()
    }

    /** Поднять P2P-канал; ждём пира до 5 минут, отмена — [cancelConnect]. */
    fun connectP2P(conversationId: Long) {
        val p = p2p ?: return
        if (connectJobs[conversationId]?.isActive == true || p.hasSession(conversationId)) return
        waiting[conversationId] = System.currentTimeMillis() + P2P_WAIT_MS
        updateBackground()
        connectJobs[conversationId] = scope.launch {
            try {
                p.reconnect(conversationId, P2P_WAIT_MS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PhraseNeeded) {
                // экран сам просит фразу
            } catch (e: Exception) {
                // сетевые/PAKE-ошибки уже пришли событием P2PEvent.Error
            } finally {
                waiting.remove(conversationId)
                connectJobs.remove(conversationId)
                updateBackground()
                changed()
            }
        }
    }

    fun cancelConnect(conversationId: Long) { connectJobs.remove(conversationId)?.cancel() }

    /** Запустить действие сервиса с ошибкой в баннер. */
    fun run(block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors.tryEmit(centralMessage(e))
        } finally {
            changed()
        }
    }

    private fun notifyIfBackground(conversationId: Long, messageId: Long) {
        if (foreground || vault?.conversations?.get(conversationId)?.archived == true) return
        Notifications.newMessage(app, conversationId, if (notifyText()) messagePreview(conversationId, messageId) else null)
    }

    /** Текст для уведомления: беседа, отправитель, сообщение (вложение — значком). */
    private fun messagePreview(conversationId: Long, messageId: Long): Notifications.Preview? {
        val v = vault ?: return null
        val m = v.messages.get(messageId) ?: return null
        val conv = v.conversations.get(conversationId)
        val meta = central?.meta(conversationId)
        val p2p = conv?.mode == DECENTRALIZED
        val title = meta?.title ?: conv?.title?.takeIf { it.isNotBlank() } ?: if (p2p) "Собеседник" else "Комната"
        val body = preview(m).take(500)
        // в комнате — кто написал; в диалоге и P2P собеседник один
        val text = if (!p2p && meta?.isDialog != true && m.sender != null) "${meta?.names?.get(m.sender) ?: m.sender}: $body" else body
        return Notifications.Preview(title, text)
    }

    fun p2pMessage(e: Throwable): String = when (e) {
        is PakeException -> "Вход не прошёл проверку. Попробуйте ещё раз"
        is PeerUnavailable -> "Собеседник не вышел на связь"
        is RendezvousException -> "Нет связи с сервером"
        is TransportException -> "Связь оборвалась. Попробуйте ещё раз"
        else -> e.message ?: e.javaClass.simpleName
    }

    fun centralMessage(e: Throwable): String = when (e) {
        is AuthException -> "Нужно войти заново"
        is NetworkException -> "Нет связи с сервером"
        is ServerException -> when (e.code) {
            "not_found" -> "Не найдено"
            "forbidden" -> "У вас нет доступа"
            "bad_request" -> "Проверьте, всё ли заполнено правильно"
            "rate_limited" -> "Слишком много попыток. Подождите немного"
            "username_taken" -> "Этот логин занят"
            "name_taken" -> "Это чужой логин, выберите другое имя"
            "wrong_password" -> "Текущий пароль не подошёл"
            "invalid_username" -> "Для логина подойдут буквы, цифры и _, от 3 до 32 символов"
            "weak_password" -> "Пароль слишком короткий, нужно хотя бы 4 символа"
            "dialog" -> "В диалоге так нельзя"
            "not_dialog" -> "Так можно только в диалоге"
            "not_eligible" -> "Для диалога в комнате должно быть двое"
            "no_proposal" -> "Предложение уже отменили"
            "user_not_found" -> "Пользователя с таким логином нет"
            "self" -> "Это ваш логин"
            "creator" -> "Вы создали эту комнату, её можно только удалить"
            "bad_image" -> "Не получилось открыть картинку. Попробуйте PNG, JPEG или WebP"
            "bad_gif" -> "Нужен GIF, MP4 или WebM не больше 20 МБ"
            "too_large" -> "Файл слишком большой"
            "too_long" -> "Слишком длинный текст"
            "too_many_files" -> "За раз можно отправить до 10 файлов"
            "media_not_found", "file_gone" -> "Файл уже удалён с сервера"
            "closed" -> "Опрос уже закрыт"
            "bad_time" -> "Выберите время в пределах ближайшего года"
            "pending_invite" -> "Приглашение ещё не приняли"
            else -> "На сервере ошибка. Попробуйте ещё раз"
        }
        else -> e.message ?: e.javaClass.simpleName
    }
}
