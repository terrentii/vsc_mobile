package ru.mobile.mys.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import ru.mobile.mys.AppGraph
import ru.mobile.mys.radio.BleMesh
import ru.mobile.mys.radio.WifiDirectMesh

/** Раздел «Mesh»: переключатели, соседи по проводам, узлы; пока открыт — Wi-Fi Direct. */
@Composable
fun MeshScreen(onBack: () -> Unit) {
    val c = colors
    val ctx = AppGraph.appContext()
    var enabled by remember { mutableStateOf(AppGraph.setting(AppGraph.K_MESH, "1") == "1") }
    var relay by remember { mutableStateOf(AppGraph.setting(AppGraph.K_MESH_RELAY, "1") == "1") }
    var bt by remember { mutableStateOf(AppGraph.setting(AppGraph.K_MESH_BLE, "1") == "1") }
    var nodes by remember { mutableStateOf(AppGraph.setting(AppGraph.K_MESH_NODES, "")) }
    var note by remember { mutableStateOf<String?>(null) }
    var stats by remember { mutableStateOf("") }
    var wifi by remember { mutableStateOf<WifiDirectMesh?>(null) }
    var granted by remember { mutableStateOf(0) }

    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted++
        if (bt) AppGraph.startBle()
    }
    LaunchedEffect(Unit) {
        val need = (BleMesh.permissions() + WifiDirectMesh.permissions()).distinct()
        if (AppGraph.mesh != null && !need.all { ctx.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }) {
            ask.launch(need.toTypedArray())
        } else if (bt) AppGraph.startBle()
    }
    // Wi-Fi Direct — только пока экран открыт
    DisposableEffect(granted) {
        val node = AppGraph.mesh
        val w = if (node != null && WifiDirectMesh.hasPermissions(ctx)) {
            WifiDirectMesh(ctx, node, AppGraph.scope).takeIf { runCatching { it.start() }.getOrDefault(false) }
        } else null
        wifi = w
        onDispose { w?.stop(); wifi = null }
    }
    LaunchedEffect(Unit) {
        while (true) {
            val node = AppGraph.mesh
            stats = if (node == null) "Выключено" else {
                val s = node.stats()
                listOf(
                    "Узлы в интернете: ${AppGraph.meshNet?.connected()?.size ?: 0}",
                    "Рядом по Bluetooth: " + (AppGraph.ble?.neighbors ?: "выключен"),
                    "Рядом по Wi-Fi: " + (wifi?.neighbors ?: "нет доступа"),
                    "Маршрутов: ${s["routes"]}",
                    "Передано чужого: ${(s["relayed_bytes"] ?: 0) / 1024} КБ",
                ).joinToString("\n")
            }
            delay(1_000)
        }
    }

    Column(Modifier.fillMaxSize()) {
        TopBar("Настройки P2P", onBack)
        Page {
            T("Если собеседник рядом, сообщения идут по Bluetooth, а файлы через интернет, пока он есть. Без сервера переписка может идти через чужие телефоны и узлы. Прочитать её они не могут.", Modifier.padding(top = 8.dp), color = c.muted)
            note?.let { T(it, color = c.blue) }
            Toggle("Связь через соседние телефоны", enabled) {
                enabled = it
                AppGraph.setSetting(AppGraph.K_MESH, if (it) "1" else "0")
                note = "Заработает после перезапуска приложения"
            }
            Toggle("Передавать чужие сообщения", relay, "Помогает другим, тратит немного трафика и заряда") {
                relay = it
                AppGraph.setSetting(AppGraph.K_MESH_RELAY, if (it) "1" else "0")
                note = "Заработает после перезапуска приложения"
            }
            Toggle("Bluetooth в фоне", bt) { bt = it; AppGraph.setBle(it) }

            Section("Сейчас")
            T(stats, color = c.muted)

            Section("Свои узлы")
            T("Узел нашего сервера подключается сам. Свои впишите по одному в строке.", size = 14, color = c.muted)
            BrutalField(nodes, { nodes = it }, "wss://example.org/mesh", Modifier.fillMaxWidth(), singleLine = false, secret = true)
            BrutalButton("Сохранить узлы", Modifier.fillMaxWidth()) {
                AppGraph.setSetting(AppGraph.K_MESH_NODES, nodes.trim())
                note = "Узлы сохранены"
            }
        }
    }
}
