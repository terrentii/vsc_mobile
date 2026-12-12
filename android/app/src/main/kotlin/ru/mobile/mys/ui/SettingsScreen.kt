package ru.mobile.mys.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.mobile.mys.AppGraph
import ru.mobile.mys.KeepAlive
import ru.mobile.mys.central.Me
import ru.mobile.mys.central.RestClient
import ru.mobile.mys.storage.BiometricKey
import ru.mobile.mys.storage.Sidecar
import ru.mobile.mys.storage.WrongPassword

private val AUTOLOCK_STEPS = listOf(1, 5, 10, 30, 0)

@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val c = colors
    val activity = androidx.activity.compose.LocalActivity.current as FragmentActivity
    val vault = AppGraph.vault ?: return
    val central = AppGraph.central
    val meta = File(AppGraph.vaultDir, "vault.meta")
    val ctx = LocalContext.current
    var background by remember { mutableStateOf(AppGraph.background()) }
    var notifyText by remember { mutableStateOf(AppGraph.notifyText()) }
    var bio by remember { mutableStateOf(BiometricKey(AppGraph.vaultDir).isEnabled()) }
    var autolock by remember { mutableStateOf(AppGraph.autolockMinutes()) }
    var server by remember { mutableStateOf(AppGraph.serverUrl()) }
    var wipe by remember { mutableStateOf(central?.wipeOnLogout() == true) }
    var duress by remember { mutableStateOf(Sidecar.read(meta).wipeEnabled) }
    var pin by remember { mutableStateOf<Pin?>(null) }
    val pinless = AppGraph.pinless
    var note by remember { mutableStateOf<String?>(null) }
    AppGraph.tick.intValue // перечитывать сессию «Центра» после выхода

    var leaving by remember { mutableStateOf(false) }
    var profile by remember { mutableStateOf<Me?>(null) }
    LaunchedEffect(central?.session) { profile = withContext(Dispatchers.IO) { runCatching { central?.api()?.me() }.getOrNull() } }
    /** [now] показываем сразу, а если сервер отказал, возвращаем как было. */
    fun change(now: Me? = profile, op: suspend RestClient.() -> Me) {
        val was = profile
        profile = now
        AppGraph.run { try { profile = central!!.api().op() } catch (e: Throwable) { profile = was; throw e } }
    }
    var renaming by remember { mutableStateOf(false) }
    var photo by remember { mutableStateOf<Uri?>(null) }
    var password by remember { mutableStateOf(false) }
    var leavingOthers by remember { mutableStateOf(false) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { photo = it }

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        TopBar("Настройки", onBack)
        Page {
            central?.session?.let { s ->
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    val p = profile
                    UserAvatar(s.username, p?.avatarRev ?: 0, p?.name ?: s.username, 72.dp)
                    Column(Modifier.weight(1f)) {
                        T(p?.name ?: s.username, size = 20, maxLines = 1)
                        if (p?.name != null) T("Логин: ${s.username}", size = 14, color = c.muted, maxLines = 1)
                        if (p != null) FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            PlainButton(if (p.name == null) "Задать имя" else "Сменить имя") { renaming = true }
                            PlainButton(if (p.avatarRev == 0) "Поставить фото" else "Сменить фото") { pick.launch("image/*") }
                            if (p.avatarRev > 0) PlainButton("Убрать фото") { change { deleteMyAvatar() } }
                        }
                    }
                }
            }
            note?.let { T(it, color = c.blue) }

            Section("Тема")
            Choice(listOf("system" to "Системная", "light" to "Светлая", "dark" to "Тёмная"), AppGraph.theme) { AppGraph.changeTheme(it) }

            Section("Уведомления")
            Choice(listOf("google" to "Google", "own" to "Своя связь", "off" to "Выключены"), background) { background = it; AppGraph.setBackground(it) }
            T(
                when {
                    background == "off" -> "Новые сообщения появятся, когда вы откроете приложение."
                    background == "own" -> "Телефон сам держит связь с сервером, Google ничего не узнаёт. Батареи уходит больше, в шторке висит значок."
                    AppGraph.pushReady -> "Google будит приложение, а сообщение оно забирает само. Google видит, когда вам пишут, но не кто и не что."
                    else -> "Сигналы Google сейчас недоступны, поэтому телефон сам держит связь с сервером."
                }, size = 14, color = c.muted,
            )
            if (background == "own" || (background == "google" && !AppGraph.pushReady)) {
                // Разрешение дают в системном окне, поэтому перечитываем, когда вернулись
                var allowed by remember { mutableStateOf(true) }
                androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { allowed = KeepAlive.allowed(ctx); onPauseOrDispose {} }
                if (!allowed) {
                    T("Телефон усыпляет МЫС, и сообщения приходят с опозданием.", size = 14, color = c.warn)
                    BrutalButton("Разрешить работу в фоне", Modifier.fillMaxWidth()) { KeepAlive.askAllowed(ctx) }
                }
                T("Если сообщения всё равно опаздывают, разрешите МЫСу автозапуск в настройках телефона. Это нужно на Xiaomi, Huawei, Honor, Oppo и Vivo.", size = 14, color = c.muted)
            }
            Toggle("Показывать текст", notifyText, "На экране блокировки всё равно будет только «Новое сообщение»") {
                notifyText = it
                AppGraph.setSetting(AppGraph.K_NOTIFY_TEXT, if (it) "1" else "0")
            }

            Section("Приватность")
            profile?.let { p ->
                Toggle("Отметки о прочтении", p.shareRead, "Собеседник в диалоге видит, что вы прочитали сообщение") { on -> change(p.copy(shareRead = on)) { setMe(shareRead = on) } }
                Toggle("Показывать, когда я в сети", p.shareOnline, "Только собеседникам в диалогах") { on -> change(p.copy(shareOnline = on)) { setMe(shareOnline = on) } }
            }
            Toggle("Разрешить скриншоты", AppGraph.screenshots, "И превью в списке недавних приложений") { AppGraph.allowScreenshots(it) }

            Section("Вход в приложение")
            Toggle("ПИН-код при запуске", !pinless) { on -> pin = if (on) Pin.Set else Pin.Drop }
            if (!pinless) {
                Toggle("Вход по отпечатку", bio) { on ->
                    if (on) enableBiometric(activity) { err -> bio = err == null; note = err ?: "Отпечаток включён" }
                    else { BiometricKey(AppGraph.vaultDir).disable(); bio = false }
                }
                Toggle("Стереть всё после 10 неверных ПИН-кодов", duress) { on ->
                    Sidecar.read(meta).apply { wipeEnabled = on }.write(meta)
                    duress = on
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T("Закрывать, если не пользуюсь", Modifier.weight(1f).padding(end = 12.dp))
                    BrutalButton(if (autolock == 0) "Никогда" else "$autolock мин", small = true) {
                        autolock = AUTOLOCK_STEPS[(AUTOLOCK_STEPS.indexOf(autolock) + 1) % AUTOLOCK_STEPS.size]
                        AppGraph.setSetting(AppGraph.K_AUTOLOCK, autolock.toString())
                    }
                }
                BrutalButton("Сменить ПИН-код", Modifier.fillMaxWidth()) { pin = Pin.Change }
                BrutalButton("Закрыть сейчас", Modifier.fillMaxWidth(), icon = Ico.Lock) { AppGraph.lock() }
            }

            Section("Сервер")
            T("Менять нужно, только если у вас свой сервер МЫСа. Новый адрес заработает после перезапуска приложения.", size = 14, color = c.muted)
            BrutalField(server, { server = it }, AppGraph.DEFAULT_SERVER, Modifier.fillMaxWidth(), tag = "settings_server", secret = true)
            if (server.trim().trimEnd('/') != AppGraph.serverUrl()) BrutalButton("Сохранить адрес", Modifier.fillMaxWidth()) {
                AppGraph.setSetting(AppGraph.K_SERVER, server.trim().trimEnd('/').ifEmpty { AppGraph.DEFAULT_SERVER })
                server = AppGraph.serverUrl()
                note = "Адрес сохранён"
            }

            if (central?.session != null) {
                Section("Аккаунт")
                Toggle("Стирать переписку с телефона при выходе", wipe) { wipe = it; central.setWipeOnLogout(it) }
                BrutalButton("Сменить пароль", Modifier.fillMaxWidth()) { password = true }
                BrutalButton("Выйти на других устройствах", Modifier.fillMaxWidth()) { leavingOthers = true }
                BrutalButton("Выйти из аккаунта", Modifier.fillMaxWidth(), Variant.Danger) { leaving = true }
            }
        }
    }
    if (leaving) Confirm("Выйти из аккаунта?", if (wipe) "Переписка «Центра» сотрётся с телефона, на сервере она останется." else "Чтобы вернуться, понадобятся логин и пароль.", "Выйти", { leaving = false }) {
        AppGraph.run { central?.logout() }
        onBack()
    }
    if (leavingOthers) Confirm("Выйти на других устройствах?", "Здесь вы останетесь в аккаунте, на остальных нужно будет войти заново.", "Выйти", { leavingOthers = false }) {
        AppGraph.run { central?.api()?.logoutOthers(); AppGraph.errors.tryEmit("На других устройствах вы вышли") }
    }
    if (renaming) TextPrompt("Имя", central?.session?.username.orEmpty(), initial = profile?.name.orEmpty(), okLabel = "Сохранить", blank = true,
        text = "Его видят во всех ваших чатах. Без имени будет виден логин.", onDone = { name -> renaming = false; if (name != null) change { setMe(name = name.trim()) } })
    photo?.let { uri -> CropPhoto(uri, { photo = null }) { data -> photo = null; change { putMyAvatar(data) } } }
    if (password) PasswordDialog { password = false }
    pin?.let { p -> PinDialog(p) { msg -> pin = null; if (msg != null) { note = msg; bio = false } } }
    }
}

@Composable
private fun PasswordDialog(onDismiss: () -> Unit) {
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Overlay("Смена пароля", onDismiss) {
        Labelled("Текущий пароль") { BrutalField(old, { old = it }, "", Modifier.fillMaxWidth(), password = true, tag = "password_old") }
        Labelled("Новый пароль", "от 4 символов") { BrutalField(new, { new = it }, "", Modifier.fillMaxWidth(), password = true, tag = "password_new") }
        Labelled("Новый пароль ещё раз") { BrutalField(again, { again = it }, "", Modifier.fillMaxWidth(), password = true, tag = "password_again") }
        T("На других устройствах нужно будет войти заново. Восстановить забытый пароль не получится.", size = 14, color = colors.muted)
        error?.let { T(it, color = colors.warn) }
        BrutalButton(if (busy) "Подождите…" else "Сменить пароль", Modifier.fillMaxWidth(), Variant.Primary, enabled = !busy && old.isNotEmpty() && new.isNotEmpty()) {
            if (new != again) { error = "Новые пароли не совпадают"; return@BrutalButton }
            error = null
            busy = true
            AppGraph.scope.launch {
                try {
                    AppGraph.central!!.api().changePassword(old, new)
                    AppGraph.errors.tryEmit("Пароль изменён")
                    onDismiss()
                } catch (e: Exception) {
                    error = AppGraph.centralMessage(e)
                } finally { busy = false }
            }
        }
    }
}

private enum class Pin(val title: String, val done: String) {
    Set("Новый ПИН-код", "ПИН-код включён"),
    Change("Смена ПИН-кода", "ПИН-код изменён; вход по отпечатку нужно включить заново"),
    Drop("Выключить ПИН-код", "Приложение открывается без ПИН-кода"),
}

@Composable
private fun PinDialog(kind: Pin, onDone: (String?) -> Unit) {
    var old by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var again by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Overlay(kind.title, onDismiss = { onDone(null) }) {
        when (kind) {
            Pin.Set -> T("Его спросят при каждом открытии. Восстановить забытый ПИН-код нельзя.", color = colors.muted)
            Pin.Change -> {}
            Pin.Drop -> T("Переписка останется зашифрованной, ключ будет храниться в защищённой памяти телефона.", color = colors.muted)
        }
        if (kind != Pin.Set) PinField(old, { old = it }, "Текущий ПИН-код", Modifier.fillMaxWidth(), tag = "pin_old")
        if (kind != Pin.Drop) {
            PinField(new, { new = it }, "Новый ПИН-код", Modifier.fillMaxWidth(), tag = "pin_new")
            PinField(again, { again = it }, "Ещё раз", Modifier.fillMaxWidth(), tag = "pin_again")
        }
        error?.let { T(it, color = colors.warn) }
        BrutalButton(if (busy) "Подождите…" else "Готово", Modifier.fillMaxWidth(), Variant.Primary, enabled = !busy) {
            error = when {
                kind == Pin.Drop -> null
                new.length < MIN_PIN -> "ПИН-код — не короче $MIN_PIN символов"
                new != again -> "ПИН-коды не совпадают"
                else -> null
            }
            if (error != null) return@BrutalButton
            busy = true
            AppGraph.scope.launch {
                try {
                    when (kind) {
                        Pin.Set -> AppGraph.setPin(null, new)
                        Pin.Change -> AppGraph.setPin(old, new)
                        Pin.Drop -> AppGraph.dropPin(old)
                    }
                    if (kind == Pin.Set) AppGraph.offerBiometric = biometricAvailable()
                    onDone(kind.done)
                } catch (e: WrongPassword) {
                    error = "Текущий ПИН-код неверен"
                } catch (e: Exception) {
                    error = "Не получилось. Попробуйте ещё раз"
                } finally {
                    busy = false
                }
            }
        }
    }
}
