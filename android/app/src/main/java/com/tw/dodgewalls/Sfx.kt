package com.tw.dodgewalls

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * Tiny sound engine: the tones are synthesised as PCM and played through
 * AudioTrack. No audio files, no SoundPool, no lag on the first sound.
 */
class Sfx {

    private val rate = 22050
    private val handler = Handler(Looper.getMainLooper())

    /** simple tone with an exponential slide, soft attack and decay */
    private fun tone(
        freq: Double,
        dur: Double,
        vol: Double,
        slideTo: Double = freq,
        delay: Double = 0.0,
        square: Boolean = false
    ): ShortArray {
        val total = (rate * (dur + delay)).toInt()
        val out = ShortArray(total)
        val start = (rate * delay).toInt()
        var phase = 0.0
        val len = (total - start).coerceAtLeast(1)
        for (i in start until total) {
            val t = (i - start).toDouble() / len
            val f = freq + (slideTo - freq) * t
            phase += 2 * PI * f / rate
            val s = if (square) (if (sin(phase) >= 0) 1.0 else -1.0) else sin(phase)
            val attack = min(1.0, (i - start) / (rate * 0.006))
            val env = attack * (1.0 - t) * (1.0 - t)
            out[i] = (s * env * vol * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    /** filtered noise burst, for whooshes */
    private fun noise(dur: Double, vol: Double, from: Double, to: Double): ShortArray {
        val n = (rate * dur).toInt()
        val out = ShortArray(n)
        var lp = 0.0
        for (i in 0 until n) {
            val t = i.toDouble() / n
            val cutoff = from + (to - from) * t
            val a = (2 * PI * cutoff / rate).coerceAtMost(1.0)
            val white = Random.nextDouble(-1.0, 1.0)
            lp += (white - lp) * a
            val env = (1.0 - t) * min(1.0, i / (rate * 0.012))
            out[i] = (lp * env * vol * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }

    private fun mix(vararg parts: ShortArray): ShortArray {
        var len = 0
        for (p in parts) len = maxOf(len, p.size)
        val out = ShortArray(len)
        for (p in parts) for (i in p.indices) {
            val v = out[i] + p[i]
            out[i] = v.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    private fun play(buf: ShortArray) {
        try {
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(buf.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(buf, 0, buf.size)
            track.play()
            val ms = (buf.size * 1000L / rate) + 120
            handler.postDelayed({
                try { track.stop(); track.release() } catch (e: Exception) { /* ignore */ }
            }, ms)
        } catch (e: Exception) { /* sound is a nice-to-have */ }
    }

    // ---- sounds (built once, reused) --------------------------------------

    private val bPass by lazy { tone(760.0, 0.09, 0.32, 1250.0) }
    private val bHit by lazy { mix(tone(190.0, 0.35, 0.55, 55.0), noise(0.18, 0.25, 900.0, 120.0)) }
    private val bJump by lazy { tone(300.0, 0.22, 0.30, 820.0) }
    private val bMove by lazy { noise(0.34, 0.45, 300.0, 3000.0) }
    private val bLevel by lazy {
        mix(
            tone(523.0, 0.12, 0.28),
            tone(659.0, 0.12, 0.28, 659.0, 0.11),
            tone(784.0, 0.22, 0.32, 784.0, 0.22)
        )
    }
    private val bTick by lazy { tone(660.0, 0.08, 0.25, 660.0, 0.0, true) }
    private val bGo by lazy { tone(880.0, 0.22, 0.30, 880.0, 0.0, true) }
    private val bEnd by lazy {
        mix(tone(392.0, 0.25, 0.30), tone(523.0, 0.38, 0.30, 523.0, 0.22))
    }
    private val bStart by lazy {
        mix(tone(440.0, 0.12, 0.28), tone(660.0, 0.2, 0.30, 660.0, 0.1))
    }

    fun pass() { play(bPass) }
    fun hit() { play(bHit) }
    fun jump() { play(bJump) }
    fun move() { play(bMove) }
    fun level() { play(bLevel) }
    fun tick() { play(bTick) }
    fun go() { play(bGo) }
    fun end() { play(bEnd) }
    fun start() { play(bStart) }
}
