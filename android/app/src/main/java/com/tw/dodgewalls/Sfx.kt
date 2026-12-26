package com.tw.dodgewalls

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.abs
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

    // ---- background music: a 4 second loop (120 bpm), built once -------

    private var music: AudioTrack? = null
    private val musicLock = Any()

    private fun musicLoop(): ShortArray {
        val n = (rate * 4.0).toInt()      // 4 s = 8 beats at 120 bpm
        val out = FloatArray(n)

        fun putTone(startSec: Double, dur: Double, freq: Double, vol: Double, slideTo: Double, saw: Boolean) {
            val s0 = (rate * startSec).toInt()
            val len = (rate * dur).toInt()
            var ph = 0.0
            for (i in 0 until len) {
                val idx = (s0 + i) % n
                val t = i.toDouble() / len
                val f = freq + (slideTo - freq) * t
                ph += 2 * PI * f / rate
                val v = if (saw) 2.0 * ((ph / (2 * PI)) % 1.0) - 1.0 else sin(ph)
                val env = min(1.0, i / (rate * 0.005)) * (1.0 - t)
                out[idx] += (v * env * vol).toFloat()
            }
        }

        fun putNoise(startSec: Double, dur: Double, vol: Double) {
            val s0 = (rate * startSec).toInt()
            val len = (rate * dur).toInt()
            for (i in 0 until len) {
                val idx = (s0 + i) % n
                val t = i.toDouble() / len
                out[idx] += (Random.nextDouble(-1.0, 1.0) * (1.0 - t) * vol).toFloat()
            }
        }

        // kick on every beat
        for (b in 0 until 8) putTone(b * 0.5, 0.18, 130.0, 0.5, 45.0, false)
        // hats on the off beats
        for (b in 0 until 16) putNoise(b * 0.25 + 0.125, 0.04, 0.1)
        // bass line (A minor)
        val bass = doubleArrayOf(110.0, 110.0, 130.81, 110.0, 164.81, 146.83, 130.81, 164.81)
        for (b in 0 until 8) putTone(b * 0.5, 0.42, bass[b], 0.15, bass[b], true)
        // arpeggio on 16th notes
        val arp = doubleArrayOf(440.0, 523.25, 659.25, 523.25, 440.0, 587.33, 659.25, 880.0)
        for (i in 0 until 32) putTone(i * 0.125, 0.12, arp[i % arp.size], 0.05, arp[i % arp.size], false)

        var peak = 0f
        for (v in out) peak = maxOf(peak, abs(v))
        val scale = if (peak > 1f) 1f / peak else 1f
        return ShortArray(n) { (out[it] * scale * Short.MAX_VALUE * 0.85f).toInt().toShort() }
    }

    private val bMusic by lazy { musicLoop() }

    fun startMusic() {
        synchronized(musicLock) {
            if (music != null) return
            try {
                val buf = bMusic
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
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
                track.setLoopPoints(0, buf.size, -1)
                track.setVolume(0.55f)
                track.play()
                music = track
            } catch (e: Exception) { /* ignore */ }
        }
    }

    fun stopMusic() {
        synchronized(musicLock) {
            try { music?.stop(); music?.release() } catch (e: Exception) { /* ignore */ }
            music = null
        }
    }

    fun pauseMusic() {
        synchronized(musicLock) { try { music?.pause() } catch (e: Exception) { /* ignore */ } }
    }

    fun resumeMusic() {
        synchronized(musicLock) { try { music?.play() } catch (e: Exception) { /* ignore */ } }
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
