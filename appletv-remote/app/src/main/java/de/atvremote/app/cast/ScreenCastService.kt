package de.atvremote.app.cast

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import de.atvremote.app.AtvDevice
import de.atvremote.app.MainActivity
import de.atvremote.app.R
import de.atvremote.protocol.HlsLive
import kotlin.concurrent.thread

object CastNotification {
    const val CHANNEL = "cast"
    const val ID = 42

    fun channel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Auf Apple TV zeigen", NotificationManager.IMPORTANCE_LOW))
        }
    }

    fun build(ctx: Context, title: String, text: String): Notification {
        channel(ctx)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getActivity(ctx, 1,
            Intent(ctx, MainActivity::class.java).setAction(ScreenCastService.ACTION_STOP)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, "Beenden", stop)
            .build()
    }

    fun show(ctx: Context, title: String) {
        try {
            ctx.getSystemService(NotificationManager::class.java)
                .notify(ID, build(ctx, "Läuft auf dem Apple TV", title))
        } catch (_: SecurityException) {}
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}

/**
 * Foreground service that records the screen with MediaProjection, encodes it to H.264
 * and offers it as a live HLS stream that the Apple TV plays via AirPlay.
 */
class ScreenCastService : Service() {
    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_HOST = "host"
        const val EXTRA_NAME = "name"
        const val EXTRA_PORT = "port"
        const val EXTRA_MODEL = "model"
        const val ACTION_STOP = "de.atvremote.STOP_CAST"

        @Volatile var hls: HlsLive? = null
            private set
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            CastController.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = CastNotification.build(this, "Bildschirm wird geteilt", "Tippe auf „Beenden“, um aufzuhören")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(CastNotification.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(CastNotification.ID, notification)
        }
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val device = AtvDevice(
            intent?.getStringExtra(EXTRA_NAME) ?: "Apple TV",
            intent?.getStringExtra(EXTRA_HOST) ?: "",
            intent?.getIntExtra(EXTRA_PORT, 0) ?: 0,
            intent?.getStringExtra(EXTRA_MODEL) ?: "",
        )
        if (data == null || device.host.isEmpty()) { stopSelf(); return START_NOT_STICKY }
        try {
            startCapture(code, data)
            CastController.init(this)
            CastController.castScreen(device)
        } catch (e: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(code: Int, data: Intent) {
        stopCapture()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("Keine Freigabe")
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                Handler(Looper.getMainLooper()).post {
                    if (running) {
                        val st = CastController.state
                        val kind = (st as? CastState.Playing)?.kind ?: (st as? CastState.Preparing)?.kind
                        if (kind == CastKind.SCREEN) CastController.stop()
                    }
                }
            }
        }, Handler(Looper.getMainLooper()))

        val metrics = resources.displayMetrics
        val sw = metrics.widthPixels; val sh = metrics.heightPixels
        // fit into 1280x720 (or 720x1280 in portrait), even sizes, multiple of 16
        val landscape = sw >= sh
        val maxW = if (landscape) 1280 else 720
        val maxH = if (landscape) 720 else 1280
        val scale = minOf(maxW.toFloat() / sw, maxH.toFloat() / sh, 1f)
        val w = ((sw * scale).toInt() / 16) * 16
        val h = ((sh * scale).toInt() / 16) * 16

        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = enc.createInputSurface()
        enc.start()
        codec = enc
        display = proj.createVirtualDisplay("tv-remote-cast", w, h, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)

        val live = HlsLive()
        hls = live
        running = true
        thread(name = "screen-encoder", isDaemon = true) {
            val info = MediaCodec.BufferInfo()
            var base = -1L
            while (running) {
                val idx = try { enc.dequeueOutputBuffer(info, 50_000) } catch (_: Exception) { break }
                if (idx < 0) continue
                val buf = enc.getOutputBuffer(idx)
                if (buf != null && info.size > 0) {
                    val bytes = ByteArray(info.size)
                    buf.position(info.offset); buf.get(bytes)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        live.setConfig(bytes)
                    } else {
                        if (base < 0) base = info.presentationTimeUs
                        live.addFrame(bytes, info.presentationTimeUs - base, info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0)
                    }
                }
                try { enc.releaseOutputBuffer(idx, false) } catch (_: Exception) { break }
            }
        }
    }

    private fun stopCapture() {
        running = false
        runCatching { display?.release() }; display = null
        runCatching { codec?.stop() }; runCatching { codec?.release() }; codec = null
        runCatching { projection?.stop() }; projection = null
        hls = null
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }
}
