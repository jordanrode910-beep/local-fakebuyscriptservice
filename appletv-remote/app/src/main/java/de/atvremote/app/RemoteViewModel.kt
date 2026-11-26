package de.atvremote.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.atvremote.app.cast.CastController
import de.atvremote.protocol.CompanionClient
import de.atvremote.protocol.PairingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

enum class Mode { WIFI, IR }

sealed interface ConnState {
    data object Idle : ConnState
    data object Connecting : ConnState
    data object AwaitingPin : ConnState
    data object Connected : ConnState
    data class Failed(val message: String) : ConnState
}

class RemoteViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    private val ir = IrBlaster(app)
    private val irDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val netDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    var mode by mutableStateOf(if (prefs.mode == "ir") Mode.IR else Mode.WIFI)
        private set
    val devices = mutableStateListOf<AtvDevice>()
    var current by mutableStateOf(prefs.lastDevice)
        private set
    var state by mutableStateOf<ConnState>(ConnState.Idle)
        private set
    var pinError by mutableStateOf<String?>(null)
        private set
    var pinBusy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    var deviceName by mutableStateOf(prefs.deviceName)
        private set
    var irRemoteId by mutableStateOf(prefs.irRemoteId)
        private set
    var irAluminium by mutableStateOf(prefs.irAluminium)
        private set
    var haptics by mutableStateOf(prefs.haptics)
        private set
    val pairedKeys = mutableStateListOf<String>().apply { addAll(prefs.pairedKeys()) }

    val irAvailable: Boolean get() = ir.available

    private var client: CompanionClient? = null
    private var irRepeat: Job? = null
    private val discovery = Discovery(app) { list ->
        devices.clear(); devices.addAll(list)
        // keep address of the current device fresh (DHCP changes etc.)
        val cur = current
        if (cur != null) list.firstOrNull { it.key == cur.key }?.let {
            if (it.host != cur.host || it.port != cur.port) {
                current = it; prefs.lastDevice = it
                if (state !is ConnState.Connected) connect(it)
            }
        }
    }

    init {
        CastController.init(app)
        discovery.start()
        current?.let { if (mode == Mode.WIFI && prefs.credentials(it.key) != null) connect(it) }
    }

    fun rescan() {
        devices.clear()
        discovery.start()
    }

    fun switchMode(m: Mode) {
        mode = m
        prefs.mode = if (m == Mode.IR) "ir" else "wifi"
        if (m == Mode.WIFI) current?.let { if (state !is ConnState.Connected) connect(it) }
    }

    // ------------------------------------------------------------------ Wi-Fi

    fun select(device: AtvDevice) {
        current = device
        prefs.lastDevice = device
        connect(device)
    }

    fun connectManual(host: String, port: Int) {
        select(AtvDevice(host, host.trim(), port))
    }

    fun connect(device: AtvDevice) {
        client?.close()
        client = null
        state = ConnState.Connecting
        viewModelScope.launch {
            val c = CompanionClient(device.host, device.port, prefs.identity, prefs.deviceName)
            try {
                c.connect()
                client = c
                c.onDisconnected = {
                    viewModelScope.launch {
                        if (client === c && state is ConnState.Connected) state = ConnState.Idle
                    }
                }
                val creds = prefs.credentials(device.key)
                if (creds != null) {
                    try {
                        c.verify(creds)
                    } catch (e: PairingException) {
                        // Apple TV forgot us – start fresh pairing on a new connection
                        prefs.forget(device.key); refreshPaired()
                        c.close()
                        connect(device)
                        return@launch
                    }
                    c.startSession()
                    state = ConnState.Connected
                    pendingLaunch?.let { (u, yt) -> pendingLaunch = null; launchOnTv(u, yt) }
                } else {
                    c.startPairing()
                    pinError = null
                    state = ConnState.AwaitingPin
                }
            } catch (e: Exception) {
                c.close()
                if (client === c) client = null
                state = ConnState.Failed(friendly(e))
            }
        }
    }

    fun submitPin(pin: String) {
        val c = client ?: return
        val device = current ?: return
        pinBusy = true
        pinError = null
        viewModelScope.launch {
            try {
                val creds = c.finishPairing(pin)
                prefs.saveCredentials(device, creds)
                refreshPaired()
                c.close()
                message = "Gekoppelt als „${prefs.deviceName}“"
                pinBusy = false
                connect(device)
            } catch (e: Exception) {
                pinBusy = false
                pinError = if (e is PairingException) e.message else friendly(e)
                // A failed attempt ends the session on the Apple TV – start again so a new code shows.
                c.close()
                delay(600)
                if (state == ConnState.AwaitingPin) restartPairing(device)
            }
        }
    }

    private fun restartPairing(device: AtvDevice) {
        viewModelScope.launch {
            val c = CompanionClient(device.host, device.port, prefs.identity, prefs.deviceName)
            try {
                c.connect(); client = c
                c.startPairing()
            } catch (e: Exception) {
                state = ConnState.Failed(friendly(e))
            }
        }
    }

    fun cancelPairing() {
        client?.close(); client = null
        state = ConnState.Idle
        pinError = null
    }

    fun disconnect() {
        client?.close(); client = null
        state = ConnState.Idle
    }

    private fun friendly(e: Exception): String = when (e) {
        is PairingException -> e.message ?: "Kopplung fehlgeschlagen"
        is java.net.ConnectException, is java.net.SocketTimeoutException -> "Apple TV nicht erreichbar"
        is java.net.UnknownHostException -> "Adresse unbekannt"
        is kotlinx.coroutines.TimeoutCancellationException -> "Zeitüberschreitung"
        else -> e.message ?: e.javaClass.simpleName
    }

    // ------------------------------------------------------------------ keys

    fun press(key: RemoteKey, down: Boolean) {
        if (mode == Mode.IR) return pressIr(key, down)
        val cmd = key.hid ?: return
        val c = client
        if (c == null || !c.isConnected || state != ConnState.Connected) {
            if (down) {
                val d = current
                if (d == null) message = "Bitte zuerst ein Apple TV auswählen"
                else if (state !is ConnState.Connecting && state != ConnState.AwaitingPin) connect(d)
            }
            return
        }
        viewModelScope.launch(netDispatcher) {
            try { c.hid(cmd, down) } catch (e: Exception) {
                withContext(Dispatchers.Main) { state = ConnState.Idle }
            }
        }
    }

    /** Quick press + release, used for swipe gestures. */
    fun click(key: RemoteKey) {
        press(key, true)
        viewModelScope.launch { delay(40); press(key, false) }
    }

    private fun pressIr(key: RemoteKey, down: Boolean) {
        val code = key.irCode(irAluminium)
        if (!ir.available) { if (down) message = "Dieses Handy hat keinen IR-Sender"; return }
        if (code == null) { if (down) message = "Diese Taste gibt es nur im WLAN-Modus"; return }
        irRepeat?.cancel()
        if (!down) return
        val id = irRemoteId
        irRepeat = viewModelScope.launch(irDispatcher) {
            ir.sendCommand(code, id)
            delay(110)
            while (isActive) { ir.sendRepeat(); delay(108) }
        }
    }

    fun irPair() = viewModelScope.launch(irDispatcher) {
        val ok = ir.pair(irRemoteId)
        withContext(Dispatchers.Main) {
            message = if (ok) "Kopplungssignal gesendet (ID $irRemoteId)" else "IR-Sender nicht verfügbar"
        }
    }

    fun irUnpair() = viewModelScope.launch(irDispatcher) {
        val ok = ir.unpair(irRemoteId)
        withContext(Dispatchers.Main) { message = if (ok) "Entkopplungssignal gesendet" else "IR-Sender nicht verfügbar" }
    }

    // ------------------------------------------------------------------ casting

    private fun castTarget(): AtvDevice? = current ?: run {
        message = "Bitte zuerst oben ein Apple TV auswählen"; null
    }

    fun castPhoto(uri: android.net.Uri) { castTarget()?.let { CastController.castPhoto(it, uri) } }
    fun castVideo(uri: android.net.Uri) { castTarget()?.let { CastController.castVideo(it, uri) } }

    fun castLink(text: String) {
        val d = castTarget() ?: return
        val url = Regex("""https?://\S+""").find(text)?.value?.trimEnd('.', ',', ')', '"')
        if (url == null) { message = "Kein Link gefunden"; return }
        val path = url.substringBefore('?').lowercase()
        if (listOf(".mp4", ".m4v", ".mov", ".m3u8").any { path.endsWith(it) }) {
            CastController.castUrl(d, url); return
        }
        val yt = youTubeId(url)
        launchOnTv(if (yt != null) "youtube://www.youtube.com/watch?v=$yt" else url, yt != null)
    }

    private var pendingLaunch: Pair<String, Boolean>? = null

    private fun youTubeId(url: String): String? {
        val patterns = listOf(
            Regex("""youtu\.be/([A-Za-z0-9_-]{6,})"""),
            Regex("""youtube\.com/.*[?&]v=([A-Za-z0-9_-]{6,})"""),
            Regex("""youtube\.com/(?:shorts|live|embed)/([A-Za-z0-9_-]{6,})"""),
        )
        return patterns.firstNotNullOfOrNull { it.find(url)?.groupValues?.get(1) }
    }

    private fun launchOnTv(url: String, youtube: Boolean) {
        val c = client
        if (c == null || state != ConnState.Connected) {
            pendingLaunch = url to youtube
            message = "Verbinde mit dem Apple TV …"
            current?.let { if (state !is ConnState.Connecting && state != ConnState.AwaitingPin) connect(it) }
            return
        }
        viewModelScope.launch {
            message = try {
                c.launchUrl(url)
                if (youtube) "YouTube wird auf dem Apple TV geöffnet" else "Wird auf dem Apple TV geöffnet"
            } catch (e: Exception) {
                "Das Apple TV kann diesen Link nicht öffnen – probiere „Bildschirm teilen“"
            }
        }
    }

    fun handleShare(intent: android.content.Intent?) {
        if (intent == null) return
        if (intent.action == de.atvremote.app.cast.ScreenCastService.ACTION_STOP) { CastController.stop(); return }
        if (intent.action != android.content.Intent.ACTION_SEND) return
        val type = intent.type ?: ""
        @Suppress("DEPRECATION")
        val stream: android.net.Uri? = if (android.os.Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
        else intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM)
        when {
            type.startsWith("image/") && stream != null -> castPhoto(stream)
            type.startsWith("video/") && stream != null -> castVideo(stream)
            else -> intent.getStringExtra(android.content.Intent.EXTRA_TEXT)?.let { castLink(it) }
        }
    }

    // ------------------------------------------------------------------ settings

    fun updateDeviceName(name: String) {
        deviceName = name
        prefs.deviceName = name
    }

    fun updateIrId(id: Int) { irRemoteId = id.coerceIn(0, 255); prefs.irRemoteId = irRemoteId }
    fun updateIrAluminium(v: Boolean) { irAluminium = v; prefs.irAluminium = v }
    fun updateHaptics(v: Boolean) { haptics = v; prefs.haptics = v }

    fun forget(key: String) {
        prefs.forget(key)
        refreshPaired()
        if (current?.key == key) { disconnect(); current = null }
    }

    /** Forget everything and appear as a new device with the current name. */
    fun repairWithNewName() {
        prefs.resetIdentity()
        refreshPaired()
        val d = current
        disconnect()
        if (d != null) connect(d)
    }

    fun pairedAs(key: String) = prefs.pairedAs(key)

    private fun refreshPaired() {
        pairedKeys.clear(); pairedKeys.addAll(prefs.pairedKeys())
    }

    fun onResume() {
        discovery.start()
        val d = current
        if (mode == Mode.WIFI && d != null && state !is ConnState.Connected &&
            state !is ConnState.Connecting && state != ConnState.AwaitingPin &&
            prefs.credentials(d.key) != null
        ) connect(d)
    }

    fun onPause() {
        discovery.stop()
        irRepeat?.cancel()
    }

    override fun onCleared() {
        discovery.stop()
        client?.close()
        irDispatcher.close()
        netDispatcher.close()
    }
}
