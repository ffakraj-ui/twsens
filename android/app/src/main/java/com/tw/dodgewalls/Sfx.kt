package com.tw.dodgewalls

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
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

    // short sounds are built + started on a background thread, so the game loop never hitches
    private val bgThread = android.os.HandlerThread("sfx").apply { start() }
    private val bg = Handler(bgThread.looper)

    /** master switch (settings SOUND toggle) */
    var enabled = true

    /** 0..1 volume (settings slider) */
    var volume = 1f
        set(v) { field = v.coerceIn(0f, 1f); try { fullTrack?.setVolume(field) } catch (e: Exception) { } }

    /** background music volume, alag slider */
    var musicVolume = 1f
        set(v) { field = v.coerceIn(0f, 1f); try { music?.setVolume(0.55f * field) } catch (e: Exception) { } }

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
        if (!enabled) return
        bg.post { playNow(buf) }
    }

    private val trackCache = java.util.IdentityHashMap<ShortArray, AudioTrack>()

    private fun playNow(buf: ShortArray) {
        try {
            synchronized(tapLock) {
                if (tapOn && tapVoices.size < 12) {
                    tapVoices.add(buf)
                    tapVoicePos.add(0)
                }
            }
        } catch (e: Exception) { }
        try {
            var track = trackCache[buf]
            if (track == null) {
                track = AudioTrack.Builder()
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
                trackCache[buf] = track
            }
            // reuse: rewind + play (no new AudioTrack per sound)
            try { track.stop() } catch (e: Exception) { }
            try { track.reloadStaticData() } catch (e: Exception) { }
            track.setVolume(volume)
            try {
                track.play()
            } catch (e: Exception) {
                // purana track kharab ho gaya -> naya banao aur ek baar phir try karo
                try { trackCache.remove(buf); try { track.release() } catch (e2: Exception) { } } catch (e2: Exception) { }
                val nt = AudioTrack.Builder()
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
                nt.write(buf, 0, buf.size)
                nt.setVolume(volume)
                nt.play()
                trackCache[buf] = nt
            }
        } catch (e: Exception) { /* sound is a nice-to-have */ }
    }

    // ---- game sound tap (rolling mix for the saved video) -------------------

    private val tapLock = Any()
    private var tapOn = false
    private var tapPaused = false
    private var tapBuf = ShortArray(rate * 32)
    private var tapWrite = 0
    private var tapTotal = 0L
    private val tapVoices = ArrayList<ShortArray>()
    private val tapVoicePos = ArrayList<Int>()
    private var tapMusicPos = 0
    private var tapMusicOn = false
    private var tapThread: Thread? = null

    fun tapStart(maxSeconds: Int = 64) {
        synchronized(tapLock) {
            if (tapOn) return
            val want = maxSeconds.coerceIn(16, 400)
            if (tapBuf.size < rate * want) tapBuf = ShortArray(rate * want)
            tapOn = true
            tapPaused = false
            tapWrite = 0
            tapTotal = 0
            tapVoices.clear()
            tapVoicePos.clear()
            tapMusicPos = 0
            tapMusicOn = music != null
            tapThread = Thread {
                var last = System.nanoTime()
                while (tapOn) {
                    val t = System.nanoTime()
                    val dtSec = ((t - last) / 1e9).coerceAtMost(0.2)
                    last = t
                    val n = (rate * dtSec).toInt().coerceAtLeast(1)
                    synchronized(tapLock) {
                        if (!tapPaused) {
                            for (i in 0 until n) {
                                var v = 0
                                var k = 0
                                while (k < tapVoices.size) {
                                    val buf = tapVoices[k]
                                    val pos = tapVoicePos[k]
                                    if (pos < buf.size) {
                                        v += buf[pos].toInt()
                                        tapVoicePos[k] = pos + 1
                                        k++
                                    } else {
                                        tapVoices.removeAt(k)
                                        tapVoicePos.removeAt(k)
                                    }
                                }
                                if (tapMusicOn) {
                                    val mb = if (musicKind == 0) bMenu else bMusic
                                    v += (mb[tapMusicPos % mb.size] * (0.55f * musicVolume)).toInt()
                                    tapMusicPos++
                                }
                                if (v > 32767) v = 32767 else if (v < -32768) v = -32768
                                tapBuf[tapWrite] = v.toShort()
                                tapWrite = (tapWrite + 1) % tapBuf.size
                                tapTotal++
                            }
                        }
                    }
                    try { Thread.sleep(15) } catch (e: Exception) { }
                }
            }.also { it.isDaemon = true; it.start() }
        }
    }

    fun tapSuspend() { synchronized(tapLock) { tapPaused = true } }
    fun tapResume() { synchronized(tapLock) { tapPaused = false } }

    fun tapStop() {
        synchronized(tapLock) {
            tapOn = false
            tapVoices.clear()
            tapVoicePos.clear()
        }
    }

    /** last [seconds] of the mixed game sound (null if nothing was recorded) */
    fun tapLast(seconds: Int): ShortArray? {
        synchronized(tapLock) {
            val want = min(tapTotal, rate.toLong() * seconds).toInt()
            if (want <= 0) return null
            val out = ShortArray(want)
            var idx = ((tapWrite - want) % tapBuf.size + tapBuf.size) % tapBuf.size
            for (i in 0 until want) {
                out[i] = tapBuf[idx]
                idx = (idx + 1) % tapBuf.size
            }
            return out
        }
    }

    // ---- encrypted sample assets (no raw wav in the APK) -------------------

    private var appCtx: Context? = null
    fun attach(ctx: Context) { appCtx = ctx.applicationContext }

    // 32-byte key, XOR-obfuscated
    private val KEY_MASK = 0x5A
    private val KEY_ENC = intArrayOf(
        32, 22, 67, 186, 236, 136, 5, 217, 251, 147, 36, 30, 138, 236, 101, 2,
        152, 253, 4, 67, 226, 137, 21, 58, 243, 155, 189, 113, 7, 213, 89, 28
    )

    private fun keyBytes(): ByteArray = ByteArray(KEY_ENC.size) { (KEY_ENC[it] xor KEY_MASK).toByte() }

    private val pcmCache = HashMap<String, ShortArray>()

    /** asset "snd/<name>.bin" = 12-byte IV + AES-GCM(wav). Wav = 22050 Hz 16-bit mono. */
    private fun loadPcm(name: String): ShortArray? {
        pcmCache[name]?.let { return it }
        val ctx = appCtx ?: return null
        return try {
            val enc = ctx.assets.open("snd/$name.bin").use { it.readBytes() }
            if (enc.size < 60) return null
            val iv = enc.copyOfRange(0, 12)
            val body = enc.copyOfRange(12, enc.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes(), "AES"), GCMParameterSpec(128, iv))
            val wav = cipher.doFinal(body)
            if (wav.size < 48) return null
            val n = (wav.size - 44) / 2
            val pcm = ShortArray(n)
            var j = 44
            for (i in 0 until n) {
                pcm[i] = ((wav[j].toInt() and 0xFF) or (wav[j + 1].toInt() shl 8)).toShort()
                j += 2
            }
            pcmCache[name] = pcm
            pcm
        } catch (e: Exception) { null }
    }

    // ---- power-up sound: full length, can pause / resume / stop ------------

    private val POWER_SND = arrayOf("shield", "score2", "slow", "auto", "rush")
    private var fullTrack: AudioTrack? = null
    private var fullThread: Thread? = null
    @Volatile private var fullPaused = false
    @Volatile private var fullStop = false

    fun playPower(kind: Int) {
        stopPower()
        if (!enabled) return
        val pcm = loadPcm(POWER_SND.getOrElse(kind) { "shield" }) ?: return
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
                .setBufferSizeInBytes(8192)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.setVolume(volume)
            track.play()
            fullTrack = track
            fullPaused = false
            fullStop = false
            val th = Thread {
                var pos = 0
                try {
                    while (!fullStop && pos < pcm.size) {
                        if (fullPaused) { Thread.sleep(15); continue }
                        val n = min(1024, pcm.size - pos)
                        val w = track.write(pcm, pos, n, AudioTrack.WRITE_NON_BLOCKING)
                        if (w > 0) pos += w else Thread.sleep(5)
                    }
                } catch (e: Exception) { }
            }
            th.isDaemon = true
            fullThread = th
            th.start()
        } catch (e: Exception) { }
    }

    fun pausePower() {
        fullPaused = true
        try { fullTrack?.pause() } catch (e: Exception) { }
    }

    fun resumePower() {
        if (fullTrack == null) return
        fullPaused = false
        try { fullTrack?.play() } catch (e: Exception) { }
    }

    fun stopPower() {
        fullStop = true
        try {
            fullTrack?.pause()
            fullTrack?.flush()
            fullTrack?.stop()
            fullTrack?.release()
        } catch (e: Exception) { }
        fullTrack = null
        fullThread = null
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
    private val bTick by lazy { mix(tone(620.0, 0.055, 0.22, 1020.0), tone(1900.0, 0.018, 0.05)) }
    private val bGo by lazy { tone(880.0, 0.22, 0.30, 880.0, 0.0, true) }
    private val bEnd by lazy {
        mix(tone(392.0, 0.25, 0.30), tone(523.0, 0.38, 0.30, 523.0, 0.22))
    }
    private val bStart by lazy {
        mix(tone(440.0, 0.12, 0.28), tone(660.0, 0.2, 0.30, 660.0, 0.1))
    }
    private val bPower by lazy {
        mix(
            tone(660.0, 0.1, 0.3, 880.0),
            tone(880.0, 0.12, 0.3, 1100.0, 0.1),
            tone(1320.0, 0.22, 0.32, 1320.0, 0.2)
        )
    }

    // ---- background music: a 4 second loop (120 bpm), built once -------

    private var music: AudioTrack? = null
    private val musicLock = Any()

    private fun musicLoop(): ShortArray {
        val n = (rate * 8.0).toInt()      // 8 s = 16 beats at 120 bpm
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
        for (b in 0 until 16) putTone(b * 0.5, 0.18, 130.0, 0.5, 45.0, false)
        // snare on beats 2 and 4
        for (b in 0 until 16) if (b % 4 == 1 || b % 4 == 3) putNoise(b * 0.5, 0.1, 0.16)
        // hats on the off beats
        for (b in 0 until 32) putNoise(b * 0.25 + 0.125, 0.04, 0.09)
        // bass line (A minor) - second half lifts to F/G
        val bassA = doubleArrayOf(110.0, 110.0, 130.81, 110.0, 164.81, 146.83, 130.81, 164.81)
        val bassB = doubleArrayOf(87.31, 87.31, 98.0, 87.31, 130.81, 146.83, 164.81, 130.81)
        for (b in 0 until 16) {
            val f = if (b < 8) bassA[b] else bassB[b - 8]
            putTone(b * 0.5, 0.42, f, 0.15, f, true)
        }
        // arpeggio on 16th notes
        val arpA = doubleArrayOf(440.0, 523.25, 659.25, 523.25, 440.0, 587.33, 659.25, 880.0)
        val arpB = doubleArrayOf(349.23, 440.0, 523.25, 440.0, 392.0, 493.88, 587.33, 698.46)
        for (i in 0 until 64) {
            val f = if (i < 32) arpA[i % 8] else arpB[i % 8]
            putTone(i * 0.125, 0.12, f, 0.045, f, false)
        }
        // soft pad chord (A minor -> F) under everything
        for (b in 0 until 4) {
            val base = if (b < 2) 220.0 else 174.61
            putTone(b * 2.0, 2.0, base, 0.035, base, false)
            putTone(b * 2.0, 2.0, base * 1.5, 0.03, base * 1.5, false)
            putTone(b * 2.0, 2.0, base * 2.0, 0.025, base * 2.0, false)
        }

        var peak = 0f
        for (v in out) peak = maxOf(peak, abs(v))
        val scale = if (peak > 1f) 1f / peak else 1f
        return ShortArray(n) { (out[it] * scale * Short.MAX_VALUE * 0.85f).toInt().toShort() }
    }

    private val bMusic by lazy { musicLoop() }

    // calm loop for the menu screens (no drums, soft pads)
    private fun menuLoop(): ShortArray {
        val n = (rate * 8.0).toInt()
        val out = FloatArray(n)
        fun putTone(startSec: Double, dur: Double, freq: Double, vol: Double) {
            val s0 = (rate * startSec).toInt()
            val len = (rate * dur).toInt()
            var ph = 0.0
            for (i in 0 until len) {
                val idx = (s0 + i) % n
                val t = i.toDouble() / len
                ph += 2 * PI * freq / rate
                val env = min(1.0, i / (rate * 0.15)) * (1.0 - t)
                out[idx] += (sin(ph) * env * vol).toFloat()
            }
        }
        val chords = arrayOf(
            doubleArrayOf(220.0, 261.63, 329.63),
            doubleArrayOf(174.61, 220.0, 261.63),
            doubleArrayOf(196.0, 246.94, 293.66),
            doubleArrayOf(164.81, 196.0, 246.94)
        )
        for (b in 0 until 4) {
            for (f in chords[b]) {
                putTone(b * 2.0, 2.4, f, 0.05)
                putTone(b * 2.0, 2.4, f * 2, 0.02)
            }
        }
        val mel = doubleArrayOf(440.0, 392.0, 523.25, 493.88, 440.0, 392.0, 329.63, 392.0)
        for (i in 0 until 8) putTone(i * 1.0, 0.9, mel[i], 0.035)

        var peak = 0f
        for (v in out) peak = maxOf(peak, abs(v))
        val scale = if (peak > 1f) 1f / peak else 1f
        return ShortArray(n) { (out[it] * scale * Short.MAX_VALUE * 0.85f).toInt().toShort() }
    }

    private val bMenu by lazy { menuLoop() }
    var musicKind = 1

    fun startMusic(kind: Int = 1) {
        if (!enabled) return
        synchronized(musicLock) {
            if (music != null && musicKind == kind) return
            try { music?.stop(); music?.release() } catch (e: Exception) { }
            music = null
            musicKind = kind
            try {
                val buf = if (kind == 0) bMenu else bMusic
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
                track.setVolume(0.55f * musicVolume)
                track.play()
                music = track
                tapMusicOn = true
                tapMusicPos = 0
            } catch (e: Exception) { /* ignore */ }
        }
    }

    fun stopMusic() {
        synchronized(musicLock) {
            try { music?.stop(); music?.release() } catch (e: Exception) { /* ignore */ }
            music = null
            tapMusicOn = false
        }
    }

    fun pauseMusic() {
        synchronized(musicLock) { try { music?.pause() } catch (e: Exception) { /* ignore */ } }
        tapMusicOn = false
    }

    fun resumeMusic() {
        synchronized(musicLock) { try { music?.play() } catch (e: Exception) { /* ignore */ } }
        tapMusicOn = music != null
    }

    fun pass() { play(bPass) }
    fun hit() { play(bHit) }
    fun jump() { play(bJump) }
    fun move() { play(bMove) }
    fun level() { play(bLevel) }
    fun tick() { play(bTick) }
    fun go() { play(bGo) }
    fun end() { play(bEnd) }
    fun power() { play(bPower) }

    fun start() { play(bStart) }
}
