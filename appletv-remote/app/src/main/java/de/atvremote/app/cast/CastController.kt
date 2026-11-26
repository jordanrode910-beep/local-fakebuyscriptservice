package de.atvremote.app.cast

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import de.atvremote.app.AtvDevice
import de.atvremote.app.Prefs
import de.atvremote.protocol.AirPlayAuthRequired
import de.atvremote.protocol.AirPlayClient
import de.atvremote.protocol.MediaServer
import de.atvremote.protocol.MediaSource
import de.atvremote.protocol.PairingException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.channels.Channels

enum class CastKind { PHOTO, VIDEO, LINK, SCREEN }

sealed interface CastState {
    data object Idle : CastState
    data class Preparing(val title: String, val kind: CastKind, val step: String) : CastState
    data class NeedPin(val title: String) : CastState
    data class Playing(
        val title: String, val kind: CastKind,
        val position: Double = 0.0, val duration: Double? = null, val paused: Boolean = false,
    ) : CastState
    data class Failed(val message: String) : CastState
}

/**
 * Process-wide casting state: AirPlay session + local media server.
 * Kept outside the ViewModel so a cast survives screen rotation and the app going to background.
 */
object CastController {
    var state by mutableStateOf<CastState>(CastState.Idle)
        private set
    var pinError by mutableStateOf<String?>(null)
        private set
    var pinBusy by mutableStateOf(false)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var client: AirPlayClient? = null
    private var pinClient: AirPlayClient? = null
    private var pinResult: ((AirPlayClient?) -> Unit)? = null
    val server = MediaServer()
    private const val AIRPLAY_PORT = 7000

    private lateinit var app: Context
    private lateinit var prefs: Prefs

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        prefs = Prefs(app)
    }

    private suspend fun main(block: () -> Unit) = withContext(Dispatchers.Main) { block() }

    // ------------------------------------------------------------------ public API

    fun castPhoto(device: AtvDevice, uri: Uri) = start(device, displayName(uri) ?: "Foto", CastKind.PHOTO) {
        setStep("Foto wird vorbereitet …")
        val file = StillVideo.make(app, uri)
        serveFile("/photo-${System.currentTimeMillis()}.mp4", file, "video/mp4")
    }

    fun castVideo(device: AtvDevice, uri: Uri) = start(device, displayName(uri) ?: "Video", CastKind.VIDEO) {
        val mime = app.contentResolver.getType(uri) ?: "video/mp4"
        val ext = when {
            mime.contains("quicktime") -> "mov"
            mime.contains("x-m4v") -> "m4v"
            else -> "mp4"
        }
        serveUri("/video-${System.currentTimeMillis()}.$ext", uri, mime)
    }

    fun castUrl(device: AtvDevice, url: String) = start(device, url.substringAfterLast('/').ifBlank { url }, CastKind.LINK) { url }

    /** Called by [ScreenCastService] once the screen encoder is producing segments. */
    fun castScreen(device: AtvDevice) = start(device, "Bildschirm", CastKind.SCREEN) {
        setStep("Bildschirm wird aufgenommen …")
        // wait until the live playlist has enough segments
        var waited = 0
        while (ScreenCastService.hls?.playlist() == null) {
            delay(200); waited += 200
            if (waited > 15_000) throw IllegalStateException("Bildschirmaufnahme startet nicht")
        }
        ScreenCastService.hls!!.attach(server)
        "/live.m3u8"
    }

    fun startScreenShare(context: Context, device: AtvDevice, resultCode: Int, data: Intent) {
        init(context)
        val i = Intent(context, ScreenCastService::class.java)
            .putExtra(ScreenCastService.EXTRA_CODE, resultCode)
            .putExtra(ScreenCastService.EXTRA_DATA, data)
            .putExtra(ScreenCastService.EXTRA_HOST, device.host)
            .putExtra(ScreenCastService.EXTRA_NAME, device.name)
            .putExtra(ScreenCastService.EXTRA_PORT, device.port)
            .putExtra(ScreenCastService.EXTRA_MODEL, device.model)
        ContextCompat.startForegroundService(context, i)
    }

    fun togglePause() {
        val s = state as? CastState.Playing ?: return
        val c = client ?: return
        scope.launch {
            runCatching { c.setRate(if (s.paused) 1.0 else 0.0) }
            main { (state as? CastState.Playing)?.let { state = it.copy(paused = !s.paused) } }
        }
    }

    fun seek(seconds: Double) {
        val c = client ?: return
        scope.launch { runCatching { c.seek(seconds) } }
    }

    fun stop() {
        job?.cancel()
        job = null
        client?.close(); client = null
        pinClient?.close(); pinClient = null
        server.stop()
        state = CastState.Idle
        if (::app.isInitialized) {
            app.stopService(Intent(app, ScreenCastService::class.java))
            CastNotification.cancel(app)
        }
    }

    /** For UI screenshot tests only. */
    fun debugSetState(s: CastState) { state = s }

    fun dismissError() { if (state is CastState.Failed) state = CastState.Idle }

    // ------------------------------------------------------------------ pin pairing (AirPlay)

    fun submitPin(pin: String) {
        val c = pinClient ?: return
        pinBusy = true; pinError = null
        scope.launch {
            try {
                val creds = c.pinPairingFinish(pin)
                currentDevice?.let { prefs.saveAirplayCredentials(it.key, creds) }
                c.close()
                main { pinBusy = false }
                pinResult?.invoke(null)
            } catch (e: Exception) {
                c.close()
                main {
                    pinBusy = false
                    pinError = if (e is PairingException || e is AirPlayAuthRequired) "Falscher Code" else (e.message ?: "Fehler")
                }
                // start again so the TV shows a new code
                runCatching { requestPin() }
            }
        }
    }

    fun cancelPin() {
        pinClient?.close(); pinClient = null
        stop()
    }

    // ------------------------------------------------------------------ internals

    private var currentDevice: AtvDevice? = null
    private var currentTitle = ""
    private var currentKind = CastKind.VIDEO

    private suspend fun setStep(step: String) = main { state = CastState.Preparing(currentTitle, currentKind, step) }

    private fun start(device: AtvDevice, title: String, kind: CastKind, prepare: suspend () -> String) {
        job?.cancel()
        client?.close(); client = null
        if (kind != CastKind.SCREEN && ::app.isInitialized) app.stopService(Intent(app, ScreenCastService::class.java))
        currentDevice = device; currentTitle = title; currentKind = kind
        state = CastState.Preparing(title, kind, "Verbinde mit ${device.name} …")
        job = scope.launch {
            try {
                server.start()
                val pathOrUrl = prepare()
                setStep("Verbinde mit ${device.name} …")
                val c = authenticate(device)
                client = c
                val url = if (pathOrUrl.startsWith("http")) pathOrUrl
                else "http://${c.localAddress}:${server.port}$pathOrUrl"
                setStep("Starte Wiedergabe …")
                c.play(url)
                main {
                    state = CastState.Playing(title, kind)
                    if (kind != CastKind.SCREEN) CastNotification.show(app, title)
                }
                monitor(c, kind)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                client?.close(); client = null
                main { state = CastState.Failed(friendly(e)) }
            }
        }
    }

    private suspend fun authenticate(device: AtvDevice): AirPlayClient {
        fun fresh() = AirPlayClient(device.host, AIRPLAY_PORT, prefs.identity, prefs.deviceName).also { it.connect() }

        prefs.airplayCredentials(device.key)?.let { creds ->
            val c = fresh()
            try { c.authVerify(creds); return c } catch (e: AirPlayAuthRequired) { c.close(); prefs.forgetAirplay(device.key) }
        }
        run {
            val c = fresh()
            try { c.authTransient(); return c } catch (e: AirPlayAuthRequired) { c.close() }
        }
        // Remote (Companion) pairing may also be accepted for AirPlay
        prefs.credentials(device.key)?.let { creds ->
            val c = fresh()
            try {
                c.authVerify(creds)
                prefs.saveAirplayCredentials(device.key, creds)
                return c
            } catch (e: Exception) { c.close() }
        }
        // PIN pairing: the TV shows a code, the user types it into the app
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        pinResult = { done.complete(Unit) }
        requestPin()
        done.await()
        pinResult = null
        val creds = prefs.airplayCredentials(device.key) ?: throw IllegalStateException("Kopplung fehlgeschlagen")
        main { state = CastState.Preparing(currentTitle, currentKind, "Verbinde …") }
        val c = fresh()
        c.authVerify(creds)
        return c
    }

    private suspend fun requestPin() {
        val device = currentDevice ?: return
        val c = AirPlayClient(device.host, AIRPLAY_PORT, prefs.identity, prefs.deviceName)
        c.connect()
        c.pinPairingStart()
        pinClient = c
        main { state = CastState.NeedPin(currentTitle) }
    }

    private suspend fun monitor(c: AirPlayClient, kind: CastKind) {
        var started = false
        var misses = 0
        var failures = 0
        while (scope.isActive && client === c) {
            delay(1000)
            val info = try { c.playbackInfo().also { failures = 0 } } catch (e: Exception) {
                if (++failures >= 3) break else continue
            }
            if (info.error != null) throw IllegalStateException("Apple TV kann das nicht abspielen")
            val playing = info.duration != null || (info.rate ?: 0.0) > 0
            if (playing) {
                started = true; misses = 0
                main {
                    (state as? CastState.Playing)?.let {
                        state = it.copy(position = info.position ?: it.position,
                            duration = info.duration?.takeIf { d -> d.isFinite() && d > 0 } ?: it.duration)
                    }
                }
            } else if (kind != CastKind.SCREEN || started) {
                misses++
                if (misses > (if (started) 3 else 15)) break
            }
        }
        if (client === c) main { stop() }
    }

    private fun serveUri(path: String, uri: Uri, mime: String): String {
        val resolver = app.contentResolver
        val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        server.put(path, object : MediaSource {
            override val mimeType = mime
            override val length = size
            override fun open(offset: Long): InputStream {
                val pfd = resolver.openFileDescriptor(uri, "r") ?: throw java.io.IOException("Datei nicht lesbar")
                val fis = FileInputStream(pfd.fileDescriptor)
                fis.channel.position(offset)
                return object : java.io.FilterInputStream(fis) {
                    override fun close() { super.close(); pfd.close() }
                }
            }
        })
        return path
    }

    private fun serveFile(path: String, file: File, mime: String): String {
        server.put(path, object : MediaSource {
            override val mimeType = mime
            override val length = file.length()
            override fun open(offset: Long): InputStream {
                val raf = RandomAccessFile(file, "r"); raf.seek(offset)
                return Channels.newInputStream(raf.channel)
            }
        })
        return path
    }

    private fun displayName(uri: Uri): String? = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (_: Exception) { null }

    private fun friendly(e: Exception): String = when (e) {
        is java.net.ConnectException, is java.net.SocketTimeoutException -> "Apple TV nicht erreichbar (AirPlay aus?)"
        is AirPlayAuthRequired -> "AirPlay verweigert: ${e.message}"
        else -> e.message ?: e.javaClass.simpleName
    }

    val isScreenSupported get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
}
