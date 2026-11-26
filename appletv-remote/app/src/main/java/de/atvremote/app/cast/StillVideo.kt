package de.atvremote.app.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import java.io.File

/**
 * The Apple TV only plays videos via AirPlay, so a photo is turned into a short
 * H.264 MP4 that shows the still image (encoded with the phone's hardware encoder).
 */
object StillVideo {
    private const val DURATION_US = 30L * 60 * 1_000_000 // shown for up to 30 minutes

    fun make(context: Context, uri: Uri): File {
        val bitmap = load(context, uri)
        val out = File(context.cacheDir, "cast-photo.mp4")
        try {
            encode(bitmap, out, 1920, 1080)
        } catch (e: Exception) {
            encode(bitmap, out, 1280, 720)
        } finally {
            bitmap.recycle()
        }
        return out
    }

    private fun load(context: Context, uri: Uri): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val s = maxOf(1, maxOf(info.size.width / 2560, info.size.height / 2560))
                decoder.setTargetSampleSize(s)
            }
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        var sample = 1
        while (opts.outWidth / sample > 2560 || opts.outHeight / sample > 2560) sample *= 2
        val bmp = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IllegalArgumentException("Bild kann nicht gelesen werden")
        val rotation = try {
            context.contentResolver.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        if (rotation == 0f) return bmp
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation) }, true)
        bmp.recycle()
        return rotated
    }

    private fun encode(bitmap: Bitmap, out: File, w: Int, h: Int) {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        var muxer: MediaMuxer? = null
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()

            // letterboxed frame
            val dst = run {
                val scale = minOf(w.toFloat() / bitmap.width, h.toFloat() / bitmap.height)
                val bw = bitmap.width * scale; val bh = bitmap.height * scale
                RectF((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2)
            }
            val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

            out.delete()
            val mux = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var track = -1
            val info = MediaCodec.BufferInfo()
            val samples = ArrayList<Pair<ByteArray, Int>>() // data, flags
            val frames = 6
            var drawn = 0
            var eosSent = false
            var done = false
            val deadline = System.currentTimeMillis() + 15_000
            while (!done) {
                if (System.currentTimeMillis() > deadline) throw IllegalStateException("Encoder hängt")
                if (drawn < frames) {
                    val canvas = surface.lockHardwareCanvas()
                    canvas.drawColor(Color.BLACK)
                    canvas.drawBitmap(bitmap, null, dst, paint)
                    surface.unlockCanvasAndPost(canvas)
                    drawn++
                    Thread.sleep(34)
                } else if (!eosSent) {
                    codec.signalEndOfInputStream(); eosSent = true
                }
                while (true) {
                    val idx = codec.dequeueOutputBuffer(info, 10_000)
                    if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        track = mux.addTrack(codec.outputFormat); mux.start(); continue
                    }
                    if (idx < 0) continue
                    val buf = codec.getOutputBuffer(idx)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset); buf.get(data)
                        samples.add(data to info.flags)
                    }
                    val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(idx, false)
                    if (eos) { done = true; break }
                }
            }
            surface.release()
            if (track < 0 || samples.isEmpty()) throw IllegalStateException("Keine Videodaten")
            // rewrite timestamps: frames at the start, last frame at the very end -> long still video
            val bi = MediaCodec.BufferInfo()
            samples.forEachIndexed { i, (data, flags) ->
                val pts = if (i == samples.lastIndex && i > 0) DURATION_US else i * 33_333L
                bi.set(0, data.size, pts, flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv())
                mux.writeSampleData(track, java.nio.ByteBuffer.wrap(data), bi)
            }
            mux.stop()
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer?.release() }
        }
    }
}
