package com.tw.dodgewalls

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import java.io.File
import java.nio.ByteBuffer

/**
 * Rolling 30 second gameplay recorder.
 *
 * Game frame + camera frame are composed into a 9:16 frame (like the share template) and
 * encoded with MediaCodec (H.264). Only the last 30 s of encoded samples are kept in a ring
 * buffer; "save" muxes them (plus an end card) into an MP4 in the gallery.
 *
 * Everything heavy runs on a private worker thread, so the game loop never waits.
 */
class VideoRecorder(private val context: Context) {

    companion object {
        const val W = 720
        const val H = 1280
        const val FPS = 15
        const val MAX_FRAMES = 30 * FPS
        const val FULL_MAX_FRAMES = 6 * 60 * FPS      // full video capped at 6 minutes
        const val BITRATE = 4_000_000
        const val AUDIO_RATE = 22050
    }

    private class Sample(val data: ByteArray, val ptsUs: Long, val flags: Int)

    private val thread = HandlerThread("dodge-video").apply { start() }
    private val handler = Handler(thread.looper)

    private var encoder: MediaCodec? = null
    private var videoFormat: MediaFormat? = null
    private val ring = ArrayDeque<Sample>()
    private var frameIndex = 0L
    private var frozen = false
    private var active = false
    private var fullMode = false
    private var windowFrames = MAX_FRAMES
    private var lastGame: Bitmap? = null

    private val lock = Any()
    private var inGame: Bitmap? = null
    private var inCam: Bitmap? = null
    private var inLabel = ""
    private var inLevel = ""
    private var inProgress = 0f
    private var inHearts = 0
    private var inScore = 0
    private var pending = false

    private val composite: Bitmap by lazy { Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888) }
    private val compCanvas: Canvas by lazy { Canvas(composite) }
    private var pixels: IntArray? = null

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val rectF = RectF()
    private val path = Path()

    // ---- public API ---------------------------------------------------------

    /** start a fresh rolling buffer for a new run */
    fun startRun(full: Boolean = false, seconds: Int = 30) {
        handler.post {
            try {
                resetInternal()
                fullMode = full
                windowFrames = seconds.coerceIn(10, 120) * FPS
                startEncoder()
            } catch (e: Exception) {
                active = false
            }
        }
    }

    /** called on the UI thread; copies the frames and hands them to the worker */
    fun offerFrame(
        game: Bitmap, cam: Bitmap?,
        levelText: String, label: String, progress: Float, hearts: Int, score: Int
    ) {
        if (!active) return
        synchronized(lock) {
            if (pending) return                    // worker still busy: drop this frame
            try {
                var g = inGame
                if (g == null || g.width != game.width || g.height != game.height) {
                    g = Bitmap.createBitmap(game.width, game.height, Bitmap.Config.ARGB_8888)
                    inGame = g
                }
                Canvas(g).drawBitmap(game, 0f, 0f, null)
                if (cam != null) {
                    var cb = inCam
                    if (cb == null || cb.width != cam.width || cb.height != cam.height) {
                        cb = Bitmap.createBitmap(cam.width, cam.height, Bitmap.Config.ARGB_8888)
                        inCam = cb
                    }
                    Canvas(cb).drawBitmap(cam, 0f, 0f, null)
                }
                inLabel = label
                inLevel = levelText
                inProgress = progress
                inHearts = hearts
                inScore = score
                pending = true
                handler.post { work() }
            } catch (e: Exception) { }
        }
    }

    /** run is over: stop trimming so the end card can be appended */
    fun freeze() {
        handler.post {
            frozen = true
            try {
                val lg = lastGame ?: Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { lastGame = it }
                Canvas(lg).drawBitmap(composite, 0f, 0f, null)
            } catch (e: Exception) { }
        }
    }

    /** save the last 30 s (+ end card) into the gallery. pcm = optional game sound. */
    fun save(win: Boolean, stars: Int, score: Int, pcm: ShortArray?, onDone: (Boolean) -> Unit) {
        handler.post {
            var ok = false
            try {
                frozen = true
                addReaction(win)
                addEndCard(win, stars, score)
                endAndDrain()
                val out = File(context.cacheDir, "dodge_clip.mp4")
                if (out.exists()) out.delete()
                val audio = if (pcm != null) encodeAac(pcm) else null
                ok = mux(out, audio)
                if (ok) ok = publish(out)
                if (out.exists()) out.delete()
            } catch (e: Exception) { ok = false }
            resetInternal()
            try { onDone(ok) } catch (e: Exception) { }
        }
    }

    /** throw the buffer away */
    fun cancel() {
        handler.post { resetInternal() }
    }

    // ---- encoder ------------------------------------------------------------

    private fun startEncoder() {
        val fmt = MediaFormat.createVideoFormat("video/avc", W, H)
        fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        fmt.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
        fmt.setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
        fmt.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        val e = MediaCodec.createEncoderByType("video/avc")
        e.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        e.start()
        encoder = e
        videoFormat = null
        ring.clear()
        frameIndex = 0
        frozen = false
        active = true
        synchronized(lock) { pending = false }
    }

    private fun resetInternal() {
        active = false
        try { encoder?.stop() } catch (e: Exception) { }
        try { encoder?.release() } catch (e: Exception) { }
        encoder = null
        videoFormat = null
        ring.clear()
        frozen = false
        frameIndex = 0
        synchronized(lock) { pending = false }
    }

    private fun work() {
        synchronized(lock) {
            pending = false
            try { compose(inGame, inCam, inLevel, inLabel, inProgress, inHearts, inScore) } catch (e: Exception) { return }
        }
        encodeComposite()
    }

    private fun encodeComposite() {
        val e = encoder ?: return
        try {
            val idx = e.dequeueInputBuffer(0)
            if (idx < 0) return
            val img = e.getInputImage(idx)
            if (img != null) {
                fillYuv(img, composite)
                val pts = frameIndex * 1_000_000L / FPS
                e.queueInputBuffer(idx, 0, W * H * 3 / 2, pts, 0)
                frameIndex++
            } else {
                e.queueInputBuffer(idx, 0, 0, frameIndex * 1_000_000L / FPS, 0)
            }
            drain()
        } catch (ex: Exception) { }
    }

    private fun drain() {
        val e = encoder ?: return
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = e.dequeueOutputBuffer(info, 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) break
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoFormat = e.outputFormat
                    continue
                }
                if (idx < 0) continue
                if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    val buf = e.getOutputBuffer(idx)
                    if (buf != null) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(data)
                        ring.addLast(Sample(data, info.presentationTimeUs, info.flags))
                        val cap = if (fullMode) FULL_MAX_FRAMES else windowFrames
                        while (!frozen && ring.size > cap) ring.removeFirst()
                    }
                }
                e.releaseOutputBuffer(idx, false)
            }
        } catch (ex: Exception) { }
    }

    private fun endAndDrain() {
        val e = encoder ?: return
        try {
            val idx = e.dequeueInputBuffer(100_000)
            if (idx >= 0) {
                e.queueInputBuffer(idx, 0, 0, frameIndex * 1_000_000L / FPS, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            }
            val info = MediaCodec.BufferInfo()
            var guard = 0
            while (guard++ < 400) {
                val oi = e.dequeueOutputBuffer(info, 50_000)
                if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) continue
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { videoFormat = e.outputFormat; continue }
                if (oi < 0) continue
                if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    val buf = e.getOutputBuffer(oi)
                    if (buf != null) {
                        val data = ByteArray(info.size)
                        buf.position(info.offset)
                        buf.get(data)
                        ring.addLast(Sample(data, info.presentationTimeUs, info.flags))
                    }
                }
                e.releaseOutputBuffer(oi, false)
                if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
            }
        } catch (ex: Exception) { }
    }

    // ---- ARGB -> YUV420 (via the codec input Image) -------------------------

    private fun fillYuv(img: Image, bmp: Bitmap) {
        val px = pixels ?: IntArray(W * H).also { pixels = it }
        bmp.getPixels(px, 0, W, 0, 0, W, H)
        val yP = img.planes[0]
        val uP = img.planes[1]
        val vP = img.planes[2]
        val yB = yP.buffer
        val uB = uP.buffer
        val vB = vP.buffer
        val yRow = yP.rowStride
        val yPix = yP.pixelStride
        val uRow = uP.rowStride
        val uPix = uP.pixelStride
        val vRow = vP.rowStride
        val vPix = vP.pixelStride
        var p = 0
        for (y in 0 until H) {
            val yBase = y * yRow
            val uvRow = (y shr 1) * uRow
            val vvRow = (y shr 1) * vRow
            for (x in 0 until W) {
                val c = px[p++]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yB.put(yBase + x * yPix, yy.toByte())
                if ((x and 1) == 0 && (y and 1) == 0) {
                    val uu = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val vv = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    uB.put(uvRow + (x shr 1) * uPix, uu.toByte())
                    vB.put(vvRow + (x shr 1) * vPix, vv.toByte())
                }
            }
        }
    }

    // ---- frame composition (9:16 template look) -----------------------------

    private fun compose(
        game: Bitmap?, cam: Bitmap?,
        levelText: String, label: String, progress: Float, hearts: Int, score: Int
    ) {
        val c = compCanvas
        fill.shader = null
        fill.color = 0xFF10162E.toInt()
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), fill)

        // subtle grid
        line.color = 0x14FFFFFF
        line.strokeWidth = 1.5f
        var gx = 0f
        while (gx < W) { c.drawLine(gx, 0f, gx, H.toFloat(), line); gx += 60f }
        var gy = 0f
        while (gy < H) { c.drawLine(0f, gy, W.toFloat(), gy, line); gy += 60f }

        // title
        text.color = Color.WHITE
        text.textSize = 30f
        c.drawText("DODGE THE", W / 2f, 46f, text)
        text.color = 0xFFFFD34D.toInt()
        text.textSize = 56f
        c.drawText("WALLS", W / 2f, 100f, text)

        // gameplay panel: clean game view, cropped to fill the whole panel
        val gp = rectF.apply { set(18f, 116f, W - 18f, 836f) }
        fill.color = 0xFF0B1024.toInt()
        c.drawRoundRect(gp, 22f, 22f, fill)
        if (game != null) {
            c.save()
            path.reset()
            path.addRoundRect(gp, 22f, 22f, Path.Direction.CW)
            c.clipPath(path)
            val sc = maxOf(gp.width() / game.width, gp.height() / game.height)
            val dw = game.width * sc
            val dh = game.height * sc
            val dx = gp.centerX() - dw / 2f
            val dy = gp.centerY() - dh / 2f
            val r2 = RectF(dx, dy, dx + dw, dy + dh)
            c.drawBitmap(game, null, r2, null)
            c.restore()
        }
        line.color = 0xFFFF4F7B.toInt()
        line.strokeWidth = 5f
        c.drawRoundRect(gp, 22f, 22f, line)
        drawTag(c, 34f, 130f, "GAME", 0xFFFF4F7B.toInt())

        // camera panel
        val cp = rectF.apply { set(18f, 848f, W - 18f, 1066f) }
        fill.color = 0xFFDCE6F7.toInt()
        c.drawRoundRect(cp, 22f, 22f, fill)
        if (cam != null) {
            c.save()
            path.reset()
            path.addRoundRect(cp, 22f, 22f, Path.Direction.CW)
            c.clipPath(path)
            c.scale(-1f, 1f, cp.centerX(), cp.centerY())     // mirror: left is left
            val sc = maxOf(cp.width() / cam.width, cp.height() / cam.height)
            val dw = cam.width * sc
            val dh = cam.height * sc
            val dx = cp.centerX() - dw / 2f
            val dy = cp.centerY() - dh / 2f
            val r2 = RectF(dx, dy, dx + dw, dy + dh)
            c.drawBitmap(cam, null, r2, null)
            c.restore()
        }
        line.color = 0xFF3DD6F5.toInt()
        line.strokeWidth = 5f
        c.drawRoundRect(cp, 22f, 22f, line)
        drawTag(c, 34f, 862f, "REACTION", 0xFF3DD6F5.toInt())

        // info strip under the camera: level / hearts / score / wall counter
        fill.color = 0xFF18203C.toInt()
        rectF.set(18f, 1078f, W - 18f, 1206f)
        c.drawRoundRect(rectF, 22f, 22f, fill)

        text.textAlign = Paint.Align.LEFT
        text.textSize = 26f
        text.color = 0xFF3DD6F5.toInt()
        c.drawText(levelText, 42f, 1120f, text)

        if (hearts >= 0) {
            for (i in 0 until 10) {
                val hx = 300f + i * 26f
                fill.color = if (i < hearts) 0xFFFF4D7D.toInt() else 0x33FFFFFF
                c.drawCircle(hx, 1110f, 9f, fill)
            }
        }

        text.textAlign = Paint.Align.RIGHT
        text.textSize = 26f
        text.color = 0xFFFFD34D.toInt()
        c.drawText("SCORE $score", W - 42f, 1120f, text)

        text.textAlign = Paint.Align.LEFT
        text.textSize = 24f
        text.color = Color.WHITE
        c.drawText(label, 42f, 1174f, text)

        val barL = 300f
        val barR = W - 150f
        fill.color = 0xFF2A3358.toInt()
        rectF.set(barL, 1156f, barR, 1172f)
        c.drawRoundRect(rectF, 8f, 8f, fill)
        fill.color = 0xFFFFD34D.toInt()
        rectF.set(barL, 1156f, barL + (barR - barL) * progress.coerceIn(0f, 1f), 1172f)
        c.drawRoundRect(rectF, 8f, 8f, fill)

        text.textAlign = Paint.Align.RIGHT
        text.textSize = 22f
        text.color = 0xFFC9D4F0.toInt()
        c.drawText("by TW", W - 42f, 1174f, text)

        // bottom: app icon + name
        val ic = appIcon
        if (ic != null) {
            c.drawBitmap(ic, null, RectF(18f, 1218f, 70f, 1270f), null)
        }
        text.textAlign = Paint.Align.LEFT
        text.textSize = 20f
        text.color = 0xFF9AA6D0.toInt()
        c.drawText("DODGE THE WALLS", 86f, 1252f, text)
        text.textAlign = Paint.Align.CENTER
    }

    private val appIcon: Bitmap? by lazy {
        try {
            val d = context.packageManager.getApplicationIcon(context.packageName)
            val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            d.setBounds(0, 0, 96, 96)
            d.draw(cv)
            bmp
        } catch (e: Exception) { null }
    }

    private fun drawTag(c: Canvas, x: Float, y: Float, label: String, col: Int) {
        text.textAlign = Paint.Align.LEFT
        text.textSize = 20f
        val tw = text.measureText(label)
        fill.color = 0xCC0B1024.toInt()
        rectF.set(x, y, x + tw + 56f, y + 34f)
        c.drawRoundRect(rectF, 17f, 17f, fill)
        fill.color = col
        c.drawCircle(x + 18f, y + 17f, 6.5f, fill)
        text.color = Color.WHITE
        c.drawText(label, x + 34f, y + 25f, text)
        text.textAlign = Paint.Align.CENTER
    }

    // ---- end card -----------------------------------------------------------

    // short clip of the player's reaction right after the crash (before the end card)
    private fun addReaction(win: Boolean) {
        if (win) return
        val lg = lastGame ?: return
        val frames = 24      // 1.6 s
        for (i in 0 until frames) {
            val t = i.toFloat() / frames
            val c = compCanvas
            c.drawBitmap(lg, 0f, 0f, null)
            fill.color = Color.argb((110 * (1f - t)).toInt(), 255, 60, 90)
            c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), fill)
            text.textAlign = Paint.Align.CENTER
            text.textSize = 120f
            text.color = 0xFFFF4F7B.toInt()
            c.drawText("BONK!", W / 2f, H * 0.5f + (1f - t) * 40f, text)
            encodeComposite()
        }
    }

    private fun addEndCard(win: Boolean, stars: Int, score: Int) {
        val frames = 3 * FPS
        for (i in 0 until frames) {
            try { drawEndCard(win, stars, score, i.toFloat() / frames) } catch (e: Exception) { return }
            encodeComposite()
        }
    }

    private fun drawEndCard(win: Boolean, stars: Int, score: Int, t: Float) {
        val c = compCanvas
        val ease = 1f - (1f - t) * (1f - t)
        fill.color = if (win) 0xFF141B3C.toInt() else 0xFF1A1030.toInt()
        c.drawRect(0f, 0f, W.toFloat(), H.toFloat(), fill)

        text.textAlign = Paint.Align.CENTER
        text.textSize = 26f
        text.color = 0xFF3DD6F5.toInt()
        c.drawText("DODGE THE WALLS", W / 2f, 170f, text)

        text.textSize = 64f
        text.color = if (win) 0xFFFFD34D.toInt() else 0xFFFF4F7B.toInt()
        c.drawText(if (win) "CLEARED!" else "BONK!", W / 2f, 300f + (1f - ease) * 40f, text)

        if (win) {
            for (k in 0 until 3) {
                val sx = W / 2f + (k - 1) * 110f
                starPath(sx, 420f, 44f)
                fill.color = if (k < stars) 0xFFFFD34D.toInt() else 0xFF2A3358.toInt()
                c.drawPath(path, fill)
            }
        }

        text.textSize = 44f
        text.color = Color.WHITE
        c.drawText(score.toString(), W / 2f, 560f, text)
        text.textSize = 20f
        text.color = 0xFF9AA6D0.toInt()
        c.drawText("SCORE", W / 2f, 600f, text)

        // question box
        fill.color = 0xFF0E1630.toInt()
        rectF.set(50f, 660f, W - 50f, 760f)
        c.drawRoundRect(rectF, 24f, 24f, fill)
        text.textSize = 34f
        text.color = 0xFFFFD34D.toInt()
        c.drawText(if (win) "CAN YOU MATCH ME?" else "CAN YOU BEAT ME?", W / 2f, 722f, text)

        text.textSize = 22f
        text.color = 0xFF9AA6D0.toInt()
        c.drawText("by TW", W / 2f, 850f, text)
    }

    private fun starPath(cx0: Float, cy0: Float, r: Float) {
        path.reset()
        for (i in 0 until 10) {
            val a = Math.toRadians((i * 36 - 90).toDouble())
            val rr = if (i % 2 == 0) r else r * 0.45f
            val x = cx0 + Math.cos(a).toFloat() * rr
            val y = cy0 + Math.sin(a).toFloat() * rr
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    // ---- audio (game sound) -> AAC ------------------------------------------

    private class AudioOut(val format: MediaFormat, val samples: ArrayList<Sample>)

    private fun encodeAac(pcm: ShortArray): AudioOut? {
        return try {
            if (pcm.isEmpty()) return null
            val fmt = MediaFormat.createAudioFormat("audio/mp4a-latm", AUDIO_RATE, 1)
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            fmt.setInteger(MediaFormat.KEY_BIT_RATE, 64000)
            fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            val e = MediaCodec.createEncoderByType("audio/mp4a-latm")
            e.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            e.start()
            val out = ArrayList<Sample>()
            var outFmt: MediaFormat? = null
            var pos = 0
            var eos = false
            val info = MediaCodec.BufferInfo()
            var guard = 0
            while (guard++ < 20000) {
                if (!eos) {
                    val ii = e.dequeueInputBuffer(0)
                    if (ii >= 0) {
                        val buf = e.getInputBuffer(ii)
                        if (buf != null) {
                            buf.clear()
                            val n = minOf(1024, pcm.size - pos)
                            val sb = buf.asShortBuffer()
                            sb.put(pcm, pos, n)
                            buf.position(n * 2)
                            val pts = pos.toLong() * 1_000_000L / AUDIO_RATE
                            val flags = if (pos + n >= pcm.size) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                            e.queueInputBuffer(ii, 0, n * 2, pts, flags)
                            pos += n
                            if (pos >= pcm.size) eos = true
                        }
                    }
                }
                var go = true
                while (go) {
                    val oi = e.dequeueOutputBuffer(info, 0)
                    if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) go = false
                    else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) outFmt = e.outputFormat
                    else if (oi >= 0) {
                        if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val b = e.getOutputBuffer(oi)
                            if (b != null) {
                                val d = ByteArray(info.size)
                                b.position(info.offset)
                                b.get(d)
                                out.add(Sample(d, info.presentationTimeUs, info.flags))
                            }
                        }
                        e.releaseOutputBuffer(oi, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) go = false
                    }
                }
                if (eos && outFmt != null && out.isNotEmpty() && guard > 20) break
            }
            try { e.stop() } catch (ex: Exception) { }
            try { e.release() } catch (ex: Exception) { }
            if (outFmt != null && out.isNotEmpty()) AudioOut(outFmt!!, out) else null
        } catch (ex: Exception) { null }
    }

    // ---- mux + publish ------------------------------------------------------

    private fun mux(out: File, audio: AudioOut?): Boolean {
        val fmt = videoFormat ?: return false
        if (ring.isEmpty()) return false
        var start = 0
        for (i in ring.indices) {
            if ((ring[i].flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) { start = i; break }
        }
        val muxer = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val vTrack = muxer.addTrack(fmt)
        val aTrack = if (audio != null) muxer.addTrack(audio.format) else -1
        muxer.start()
        val bi = MediaCodec.BufferInfo()
        val base = ring[start].ptsUs
        for (i in start until ring.size) {
            val s = ring[i]
            bi.set(0, s.data.size, s.ptsUs - base, s.flags)
            muxer.writeSampleData(vTrack, ByteBuffer.wrap(s.data), bi)
        }
        if (audio != null && aTrack >= 0) {
            // audio ko video ke end par align karo (chhota ho to aage, lamba ho to shuru se kaato)
            val videoDur = ring.last().ptsUs - base
            val audioDur = audio.samples.last().ptsUs
            val shift = videoDur - audioDur
            for (s in audio.samples) {
                val pts = s.ptsUs + shift
                if (pts < 0) continue
                bi.set(0, s.data.size, pts, s.flags)
                muxer.writeSampleData(aTrack, ByteBuffer.wrap(s.data), bi)
            }
        }
        muxer.stop()
        muxer.release()
        return true
    }

    private fun publish(file: File): Boolean {
        return try {
            val values = ContentValues()
            values.put(MediaStore.Video.Media.DISPLAY_NAME, "dodge_" + System.currentTimeMillis() + ".mp4")
            values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/DodgeTheWalls")
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            context.contentResolver.openOutputStream(uri)?.use { os ->
                file.inputStream().use { it.copyTo(os) }
            }
            true
        } catch (e: Exception) { false }
    }
}
