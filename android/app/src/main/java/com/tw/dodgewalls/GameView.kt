package com.tw.dodgewalls

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * The whole game drawn on one canvas — same rules and look as the web version
 * (game.js), but native: 60 fps drawing, no DOM, no WebView.
 */
class GameView(context: Context) : View(context) {

    // called when the player taps "Start" / "Play again"
    var onStart: (() -> Unit)? = null

    // ---- tuning (same numbers as game.js) --------------------------------

    private val W = 1.18f
    private val H = 1.62f
    private val Z_FAR = 24f
    private val SPACING = 6f
    private val HIT_Z = 1.1f
    private val GONE_Z = 0.3f
    private val RING_STEP = 1.3f
    private val LEAN_TH = 0.03f
    private val JUMP_TH = 0.16f          // face height ka 16%
    private val JUMP_MS = 1500.0       // max jump hold
    private val CALIB_MS = 1800.0
    private val COUNTDOWN_S = 3
    private val GAP_MOVE_Z = 6.4f
    private val GAP_MOVE_MS = 1200.0
    private val GAP_SLIDE_MS = 420.0
    private val GAP_BURST_MS = 750.0
    private val SPEED_BASE = 3.4f
    private val SPEED_MAX_GAIN = 0.5f
    private val SUPER_FAST_MIN = 1.38f
    private val SUPER_FAST_MAX = 1.56f

    private val GAP_LEFT = 0
    private val GAP_CENTER = 1
    private val GAP_RIGHT = 2
    private val GAP_JUMP = 3
    private val GAP_DUAL = 4

    private val PHASE_HOME = 0
    private val PHASE_CALIB = 1
    private val PHASE_COUNT = 2
    private val PHASE_PLAY = 3
    private val PHASE_OVER = 4
    private val PHASE_HOWTO = 5
    private val PHASE_PAUSE = 6
    private val PHASE_SETTINGS = 7
    private val PHASE_MODE = 8
    private val PHASE_LEVELS = 9
    private val PHASE_SOON = 10
    private val PHASE_SPLASH = 11
    private val PHASE_VIDEO = 12
    private val PHASE_POWERS = 13
    private val PHASE_SCAN = 14
    private val PHASE_STYLE = 15

    // ---- levels: walls, gap-move walls, super-fast walls, reverse walls, allowed hits
    private class LevelSpec(val walls: Int, val moves: Int, val fast: Int, val reverse: Int, val maxHits: Int)

    private val LEVELS = arrayOf(
        LevelSpec(20, 0, 0, 0, 15),
        LevelSpec(30, 14, 0, 0, 14),
        LevelSpec(40, 16, 0, 0, 13),
        LevelSpec(50, 14, 10, 0, 12),
        LevelSpec(50, 14, 5, 5, 11),
        LevelSpec(70, 24, 10, 0, 10),
        LevelSpec(80, 24, 20, 5, 9),
        LevelSpec(80, 24, 20, 10, 7),
        LevelSpec(100, 26, 20, 10, 6),
        LevelSpec(100, 26, 30, 0, 5),
        LevelSpec(110, 28, 32, 5, 5),
        LevelSpec(120, 30, 35, 5, 6),
        LevelSpec(130, 32, 38, 10, 6),
        LevelSpec(140, 34, 40, 10, 7),
        LevelSpec(150, 36, 42, 10, 7),
        LevelSpec(160, 38, 45, 15, 8),
        LevelSpec(170, 40, 48, 15, 8),
        LevelSpec(180, 42, 50, 15, 9),
        LevelSpec(190, 44, 52, 20, 9),
        LevelSpec(200, 46, 55, 20, 10),
        LevelSpec(210, 48, 58, 20, 11),
        LevelSpec(220, 50, 60, 25, 12),
        LevelSpec(230, 52, 62, 25, 13),
        LevelSpec(240, 54, 65, 25, 14),
        LevelSpec(250, 56, 68, 30, 15),
        LevelSpec(260, 58, 70, 30, 16),
        LevelSpec(270, 60, 72, 30, 17),
        LevelSpec(280, 62, 75, 35, 18),
        LevelSpec(290, 64, 78, 35, 19),
        LevelSpec(300, 66, 80, 35, 20),
        LevelSpec(310, 68, 82, 40, 21),
        LevelSpec(320, 70, 85, 40, 22),
        LevelSpec(330, 72, 88, 40, 23),
        LevelSpec(340, 74, 90, 45, 24),
        LevelSpec(350, 76, 92, 45, 25),
        LevelSpec(360, 78, 95, 45, 26),
        LevelSpec(370, 80, 98, 50, 27),
        LevelSpec(380, 82, 100, 50, 28),
        LevelSpec(390, 84, 102, 50, 29),
        LevelSpec(400, 86, 105, 55, 30),
        LevelSpec(410, 88, 108, 55, 31),
        LevelSpec(420, 90, 110, 60, 32),
        LevelSpec(430, 92, 112, 60, 33),
        LevelSpec(440, 94, 115, 65, 34),
        LevelSpec(450, 96, 118, 65, 35),
        LevelSpec(460, 98, 120, 70, 36),
        LevelSpec(470, 100, 122, 70, 37),
        LevelSpec(480, 102, 125, 75, 38),
        LevelSpec(490, 104, 128, 75, 39),
        LevelSpec(500, 106, 130, 80, 40)
    )
    private val LEVEL_COUNT = LEVELS.size

    private val KIND_NORMAL = 0
    private val KIND_FAST = 1
    private val KIND_MOVE = 2
    private val KIND_REVERSE = 3

    private val SECTION_SUBS = arrayOf("DODGE THE WALLS", "SUPER FAST!", "THE GAP MOVES!", "INVERT!")
    private val THEME_RING = arrayOf(intArrayOf(80, 255, 170), intArrayOf(80, 200, 255), intArrayOf(170, 120, 255), intArrayOf(190, 150, 255))
    private val THEME_HEAD = intArrayOf(0xFF8ef7c4.toInt(), 0xFF3ec8ff.toInt(), 0xFFa78bfa.toInt(), 0xFFffd23f.toInt())

    // 4 worlds x 4 sections ke ring colours (neon / lava / space / ice)
    // room colour per challenge: normal = green, fast = cyan, gap move = purple, invert = red
    private val SECTION_RING = arrayOf(
        intArrayOf(80, 255, 170),
        intArrayOf(80, 200, 255),
        intArrayOf(170, 120, 255),
        intArrayOf(255, 95, 120)
    )

    private val ringThemeCache = IntArray(3)
    private var ringThemeKey = -1

    private fun ringTheme(): IntArray {
        val lvl = curLevel()
        val key = lvl * 16 + styleIndex
        if (key == ringThemeKey) return ringThemeCache
        ringThemeKey = key
        val base = SECTION_RING[lvl]
        val deg = STYLE_CORR_HUE[styleIndex.coerceIn(0, 3)]
        if (deg == 0f) {
            ringThemeCache[0] = base[0]; ringThemeCache[1] = base[1]; ringThemeCache[2] = base[2]
        } else {
            val o = FloatArray(3)
            hueRotateRgb(base[0] / 255f, base[1] / 255f, base[2] / 255f, deg, o)
            ringThemeCache[0] = (o[0] * 255f).toInt().coerceIn(0, 255)
            ringThemeCache[1] = (o[1] * 255f).toInt().coerceIn(0, 255)
            ringThemeCache[2] = (o[2] * 255f).toInt().coerceIn(0, 255)
        }
        return ringThemeCache
    }

    // ---- style colour helpers (2D fallback follows the style too) -----------

    private fun styleHue(): Float = STYLE_CORR_HUE[styleIndex.coerceIn(0, 3)]
    private fun styleWallHue(): Float = STYLE_WALL_HUE[styleIndex.coerceIn(0, 3)]

    private fun hueRotateRgb(r: Float, g: Float, b: Float, deg: Float, out: FloatArray) {
        val rad = Math.toRadians(deg.toDouble())
        val c = Math.cos(rad).toFloat()
        val sn = Math.sin(rad).toFloat()
        out[0] = (0.213f + c * 0.787f - sn * 0.213f) * r + (0.715f - c * 0.715f - sn * 0.715f) * g + (0.072f - c * 0.072f + sn * 0.928f) * b
        out[1] = (0.213f - c * 0.213f + sn * 0.143f) * r + (0.715f + c * 0.285f + sn * 0.140f) * g + (0.072f - c * 0.072f - sn * 0.283f) * b
        out[2] = (0.213f - c * 0.213f - sn * 0.787f) * r + (0.715f - c * 0.715f + sn * 0.715f) * g + (0.072f + c * 0.928f + sn * 0.072f) * b
    }

    private fun styleColor(col: Int, deg: Float): Int {
        if (deg == 0f) return col
        val o = FloatArray(3)
        hueRotateRgb(Color.red(col) / 255f, Color.green(col) / 255f, Color.blue(col) / 255f, deg, o)
        return Color.argb(
            Color.alpha(col),
            (o[0] * 255f).toInt().coerceIn(0, 255),
            (o[1] * 255f).toInt().coerceIn(0, 255),
            (o[2] * 255f).toInt().coerceIn(0, 255)
        )
    }

    private fun styleBitmap(src: Bitmap?, deg: Float): Bitmap? {
        if (src == null || deg == 0f) return src
        val rad = Math.toRadians(deg.toDouble())
        val c = Math.cos(rad).toFloat()
        val sn = Math.sin(rad).toFloat()
        val m = floatArrayOf(
            0.213f + c * 0.787f - sn * 0.213f, 0.715f - c * 0.715f - sn * 0.715f, 0.072f - c * 0.072f + sn * 0.928f, 0f, 0f,
            0.213f - c * 0.213f + sn * 0.143f, 0.715f + c * 0.285f + sn * 0.140f, 0.072f - c * 0.072f - sn * 0.283f, 0f, 0f,
            0.213f - c * 0.213f - sn * 0.787f, 0.715f - c * 0.715f + sn * 0.715f, 0.072f + c * 0.928f + sn * 0.072f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f
        )
        try {
            val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
            val cv = Canvas(out)
            val p = Paint()
            p.colorFilter = ColorMatrixColorFilter(ColorMatrix(m))
            cv.drawBitmap(src, 0f, 0f, p)
            return out
        } catch (t: Throwable) {
            return src
        }
    }
    private val HINT_TEXT = arrayOf("LEAN LEFT", "STAY CENTER", "LEAN RIGHT", "JUMP")
    private val HINT_ARROW = arrayOf("\u2190", "\u2022", "\u2192", "\u2191")

    // ---- power-ups (Endless only) ------------------------------------------
    private val PWR_SHIELD = 0
    private val PWR_SCORE2 = 1
    private val PWR_SLOW = 2
    private val PWR_AUTO = 3
    private val PWR_RUSH = 4
    private val PWR_NAMES = arrayOf("SHIELD", "5x SCORE", "SLOW-MO", "AUTO DODGE", "RUSH")
    private val PWR_SHORT = arrayOf("S", "2x", "SL", "A", "R")
    private val PWR_COLORS = intArrayOf(0xFF4FC3F7.toInt(), 0xFFFFD23F.toInt(), 0xFFA78BFA.toInt(), 0xFF38FF9A.toInt(), 0xFFFF7A45.toInt())

    private class DrawItem {
        var d = 0f
        var wall: Wall? = null
    }

    private class Wall(
        val index: Int,
        var worldZ: Float,
        var gap: Int,
        var prevGap: Int = -1,
        var moved: Boolean = false,
        var movedAt: Double = 0.0,
        var resolved: Boolean = false,
        var hit: Boolean = false,
        val mul: Float = 1f,
        var power: Int = -1,
        var altGap: Int = -1
    )

    // ---- state -------------------------------------------------------------

    private var phase = PHASE_SPLASH
    private var splashStart = 0.0
    private val walls = ArrayList<Wall>()
    private var nextWall = 0
    private var hits = 0
    private var dodged = 0

    private var lean = 0
    private var up = false
    private var headX = 0.5f
    private var headY = 0.5f
    private var baseX = 0.5f
    private var baseY = 0.5f
    private var sideways = 0f
    private var liftSm = 0f
    private var liftOff = 0f            // slow baseline of the resting lift (baseline offset fix)
    private var leanOff = 0f            // slow baseline of the resting lean (same fix for left/right)
    private var jumpReadyAt = 0.0       // jump re-arms after this even if the head stays up
    private var cdSx = 0f
    private var cdSy = 0f
    private var cdNose = 0f
    private var cdFaceH = 0f
    private var cdFaceW = 0f
    private var cdN = 0
    private var jumpArmed = true
    private var upAt = 0.0

    private var camX = 0f
    private var camXTarget = 0f
    private var camY = 0f
    private var roll = 0f
    private var camZ = 0f
    private var jumpAnim = 0f
    private var jumpVel = 0f
    private var shake = 0f
    private var hitFlash = 0f
    private var fadeIn = 0f
    private var screenAnim = 0f
    private var passPulse = 0f
    private var streak = 0
    private var slowWallsLeft = 0
    private var newBest = false
    private var bestHits = -1
    private var soundOn = true
    private var liveCam = true
    private var volume = 1f
    private var musicVol = 1f

    /** tells the activity to show / hide the mini camera preview */
    var onLiveCam: ((Boolean) -> Unit)? = null

    private class Particle(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, var max: Float, val col: Int)
    private val particles = ArrayList<Particle>()
    private val items = Array(64) { DrawItem() }
    private val rnd = java.util.Random()

    private var bgShader: RadialGradient? = null
    private var floorShader: LinearGradient? = null
    private var ceilShader: LinearGradient? = null
    private val prefs = context.getSharedPreferences("dodgewalls", Context.MODE_PRIVATE)

    private var levelShown = -1
    private var levelIndex = 0
    private var totalWalls = 20
    private var maxHits = 0
    private var levelWon = false
    private var hintShown = -1
    private var targetShown = -1
    private var reverseShown = false
    private var nearestWall: Wall? = null
    private var reverseNow = false

    private var now = 0.0
    private var lastT = 0.0
    private var countdownAt = 0.0
    private var introUntil = 0.0
    private var msgText = ""
    private var msgUntil = 0.0
    private var calibStart = 0.0
    private var calibSx = 0f
    private var calibSy = 0f
    private var calibN = 0
    private var faceSeen = false
    private var faceW = 0.2f
    private var noseYNow = 0.5f
    private var faceHNow = 0.2f
    private var baseNoseY = 0.5f
    private var baseFaceH = 0.2f
    private var calibNose = 0f
    private var calibFaceH = 0f
    private var baseFaceW = 0f
    private var lastFaceAt = 0.0
    private var autoPaused = false
    private var cameraDenied = false
    private var sensLevel = 1              // 0 low, 1 medium, 2 high
    private var vibrateOn = true
    private var bestStreak = 0
    private var hitsLeft = 0
    private var hitsRight = 0
    private var hitsCenter = 0
    private var hitsJump = 0
    private var endless = false
    private var endlessBest = -1
    private var endlessBestScore = -1
    private var hearts = 10
    private var score = 0
    private var playTime = 0.0
    private var breakMode = false
    private var breakAt = 0.0
    private var saveMsg = ""
    // ---- run data recording (settings toggle, default ON) -------------------
    private var dataOn = true
    // ---- save video (last 30 s) --------------------------------------------
    private var recOn = false              // settings: record gameplay
    private var micOn = false              // settings: mic audio in the video
    private var recFull = false            // (old) full video toggle
    private var recFullEndless = false     // settings: full endless run
    private var recWindow = 30             // settings: rolling window for endless (30 / 60 s)
    private var recorder: VideoRecorder? = null
    private var recGameBmp: Bitmap? = null
    private var recFrameAt = 0.0
    private var videoState = 0             // 0 none, 1 saving, 2 saved, 3 failed
    private var recConfirm = false
    private var cleanCapture = false
    private var cScoreTxt = ""
    private var cScoreVal = Int.MIN_VALUE
    private var cWallTxt = ""
    private var cWallVal = -1
    private var cStreakTxt = ""
    private var cStreakVal = -1
    // latest face sample, written by the camera thread and read in onDraw
    @Volatile private var facePending = false
    @Volatile private var faceNone = false
    @Volatile private var faceXv = 0.5f
    @Volatile private var faceYv = 0.5f
    @Volatile private var faceWv = 0.2f
    @Volatile private var faceNosev = 0.5f
    @Volatile private var faceHv = 0.2f

    fun setFaceData(x: Float, y: Float, w: Float, noseY: Float, faceH: Float) {
        faceXv = x; faceYv = y; faceWv = w; faceNosev = noseY; faceHv = faceH
        faceNone = false
        facePending = true
    }

    fun setNoFaceNow() {
        faceNone = true
        facePending = true
    }

    var camProvider: (() -> Bitmap?)? = null
    var micProvider: (() -> ShortArray?)? = null
    var onRequestMic: (() -> Unit)? = null
    private val runEvents = ArrayList<String>()
    private var hintAt = 0.0
    private var matchedAt = 0.0
    private var trackedWall: Wall? = null
    var onExportData: (() -> Unit)? = null
    private var sharePhoto: Bitmap? = null
    private val photoBox = RectF()
    var onPickPhoto: (() -> Unit)? = null

    fun setSharePhoto(b: Bitmap?) { sharePhoto = b }
    private var saveMsgUntil = 0.0
    private val endlessPlan = ArrayList<Int>()
    private var lastInvertEnd = 0
    private var lastJumpAt = -10
    private var power = -1
    private var powerTimeLeft = 0.0
    private var powerWallsLeft = 0
    private var powerNextAt = 30
    private var powerMeter = 0f            // 0..1 - 50 clean walls = full charge
    private fun meterStep(): Float = 1f / 50f        // 50 clean walls = full charge

    // score: har 100 walls par +10%
    private fun wallScoreMul(): Float = 1f + 0.10f * (dodged / 100)

    // streak bonus: har streak point par 10% (50 tak), 50 ke baad har point par 20% (cumulative)
    private fun streakScoreMul(): Float {
        val s = streak
        val pct = if (s <= 50) s * 10f else 500f + (s - 50) * 20f
        return 1f + pct / 100f
    }
    private var powerChoice = PWR_AUTO     // home -> POWERS screen
    private var lastTapAt = 0.0
    private var slowAfterUntil = 0.0
    private var shieldLeft = 0

    // guided scan (look left -> right -> up): baseline + threshold tuning
    private var scanStep = 0
    private var scanStepAt = 0.0
    private var scanNeutralX = 0f
    private var scanNeutralY = 0f
    private var scanNeutralNose = 0f
    private var scanMinX = 1f
    private var scanMaxX = 0f
    private var scanNeutralSum = 0f
    private var scanNeutralYSum = 0f
    private var scanNeutralNoseSum = 0f
    private var scanNeutralN = 0
    private var scanFaceSum = 0f
    private var scanFaceN = 0
    private var scanUpLift = 0f
    private var scanGotLeft = false
    private var scanGotRight = false
    private var scanGotUp = false
    private var leanMul = 1f
    private var jumpMul = 1f
    private var nearMisses = 0
    private var confirmKind = 0            // 0 none, 1 restart, 2 home, 3 clear data, 4 end run
    private var overPending = false
    private var noHitUntil = 0.0          // power khatam hone ke baad 2 s tak koi hit nahi
    private var hitWindowUntil = 0.0      // pehla hit -> 10 s ka window (meter gray)
    private var overAt = 0.0
    var onScanMode: ((Boolean) -> Unit)? = null
    var scene3D: Scene3D? = null            // Filament 3D scene (null = 2D fallback)
        set(value) { field = value; applyStyle() }
    private var scene3DActive = false
    private var captureMode = false
    private var lastTileCount = Scene3D.MAX_TILES
    private val hitTimes = ArrayList<Double>()
    private var powerSpeedMul = 1f

    // ---- view size / projection --------------------------------------------

    private var cw = 0f
    private var chh = 0f
    private var cx = 0f
    private var cy = 0f
    private var focal = 0f
    private var focalNow = 0f
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    // ---- paints ------------------------------------------------------------

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val rect = RectF()

    // ---- sound / haptics ---------------------------------------------------

    private val sfx = Sfx()

    init {
        bestHits = prefs.getInt("best", -1)
        soundOn = prefs.getBoolean("sound", true)
        liveCam = prefs.getBoolean("livecam", true)
        sfx.attach(context)
        volume = prefs.getFloat("volume", 1f)
        sfx.volume = volume
        musicVol = prefs.getFloat("musicvol", 1f)
        sfx.musicVolume = musicVol
        sfx.enabled = soundOn
        // purane version me pass hue levels (star system se pehle) -> 3 stars
        run {
            val ed = prefs.edit()
            for (i in 0 until LEVEL_COUNT) {
                if (prefs.getBoolean("lvl_done_" + i, false) && prefs.getInt("lvl_stars_" + i, 0) == 0) {
                    ed.putInt("lvl_stars_" + i, 3)
                }
            }
            ed.apply()
        }
        dataOn = prefs.getBoolean("data", true)
        recOn = prefs.getBoolean("record", false)
        micOn = prefs.getBoolean("mic", false)
        powerChoice = prefs.getInt("powerchoice", PWR_AUTO)
        recFullEndless = prefs.getBoolean("fullendless", false)
        recWindow = prefs.getInt("window", 30)
        recorder = VideoRecorder(context)
        sensLevel = prefs.getInt("sens", 1)
        vibrateOn = prefs.getBoolean("vibrate", true)
        endlessBest = prefs.getInt("endless_best", -1)
        endlessBestScore = prefs.getInt("endless_best_score", -1)
    }

    private fun sfxPass() { sfx.pass() }
    private fun sfxHit() { sfx.hit() }
    private fun sfxJump() { sfx.jump() }
    private fun sfxMove() { sfx.move() }
    private fun sfxLevel() { sfx.level() }
    private fun sfxTick() { sfx.tick() }
    private fun sfxGo() { sfx.go() }
    private fun sfxEnd() { sfx.end() }

    private fun vibrate() {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                v.vibrate(VibrationEffect.createOneShot(70, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (e: Exception) { /* ignore */ }
    }

    private fun spawnBurst(x: Float, y: Float, col: Int, n: Int) {
        for (i in 0 until n) {
            val a = rnd.nextFloat() * 6.28318f
            val sp = 140f + rnd.nextFloat() * 420f
            particles.add(
                Particle(
                    x, y,
                    Math.cos(a.toDouble()).toFloat() * sp,
                    Math.sin(a.toDouble()).toFloat() * sp,
                    0.35f + rnd.nextFloat() * 0.35f,
                    0.7f,
                    col
                )
            )
        }
        while (particles.size > 140) particles.removeAt(0)
    }

    // ---- rules -------------------------------------------------------------

    // Limitless: 5 normal walls, phir ek challenge section (fast / gap move / invert),
    // phir 5-6 normal walls ... invert kabhi 4-8 walls (max 10), sab kuch random
    private fun extendEndlessPlan() {
        if (endlessPlan.isEmpty()) repeat(5) { endlessPlan.add(KIND_NORMAL) }
        while (endlessPlan.size < 4000) {
            val r = Random.nextInt(100)
            var kind = when {
                r < 45 -> KIND_FAST
                r < 70 -> KIND_MOVE
                else -> KIND_REVERSE
            }
            // ek invert ke baad kam se kam 150 walls, tabhi agla invert
            if (kind == KIND_REVERSE && endlessPlan.size - lastInvertEnd < 150) kind = KIND_MOVE
            val grow = min(20, endlessPlan.size / 800)   // time ke saath lamba hota jata hai
            val len = when (kind) {
                KIND_FAST -> 20 + Random.nextInt(11) + grow     // 20-30+
                KIND_MOVE -> 20 + Random.nextInt(11) + grow     // 20-30+
                else -> 4 + Random.nextInt(3)                   // invert 4-6 (easy)
            }
            repeat(len) { endlessPlan.add(kind) }
            if (kind == KIND_REVERSE) lastInvertEnd = endlessPlan.size
            val normalAfter = if (kind == KIND_REVERSE) 5 + Random.nextInt(2) else 3 + Random.nextInt(2)
            repeat(normalAfter) { endlessPlan.add(KIND_NORMAL) }
        }
    }

    private fun kindOf(index: Int): Int {
        if (endless) {
            if (index > endlessPlan.size) extendEndlessPlan()
            return endlessPlan.getOrElse(index - 1) { KIND_NORMAL }
        }
        val sp = LEVELS[levelIndex]
        val normal = sp.walls - sp.moves - sp.fast - sp.reverse
        return when {
            index <= normal -> KIND_NORMAL
            index <= normal + sp.fast -> KIND_FAST
            index <= normal + sp.fast + sp.moves -> KIND_MOVE
            else -> KIND_REVERSE
        }
    }
    private fun isReverse(index: Int) = kindOf(index) == KIND_REVERSE
    private fun isSuperFast(index: Int) = kindOf(index) == KIND_FAST
    private fun gapMovesAt(index: Int) = kindOf(index) == KIND_MOVE
    private fun curLevel() = if (levelShown >= 0) levelShown else 0

    private fun speedNow(): Float {
        if (endless) {
            // 1000 walls tak dheere-dheere +15% (challenge walls ki apni speed alag hai)
            return SPEED_BASE * 1.05f * endlessSpeedMul(dodged)
        }
        val step = max(1f, totalWalls * 0.05f)
        val steps = (dodged / step).toInt()
        val gain = min(SPEED_MAX_GAIN, steps * 0.01f)
        val lvl = 1f + levelIndex * 0.012f     // har level thoda tez
        return SPEED_BASE * lvl * (1f + gain)
    }

    private val SP_W = intArrayOf(0, 100, 200, 300, 400, 500)
    private val SP_V = floatArrayOf(1f, 1.125f, 1.15f, 1.175f, 1.2f, 1.25f)

    private fun endlessSpeedMul(d: Int): Float {
        if (d >= 500) return 1.25f
        for (i in 1 until SP_W.size) {
            if (d <= SP_W[i]) {
                val t = (d - SP_W[i - 1]).toFloat() / (SP_W[i] - SP_W[i - 1])
                return SP_V[i - 1] + (SP_V[i] - SP_V[i - 1]) * t
            }
        }
        return 1.25f
    }

    private fun currentSpeed(): Float {
        // level 30 ke baad hit par 3 walls tak speed thodi kam
        val slowMul = if (slowWallsLeft > 0) 0.78f else 1f
        if (endless) {
            for (w in walls) if (!w.resolved) {
                val invMul = if (isReverse(w.index)) 0.82f else 1f     // invert me control easy
                return speedNow() * w.mul * powerSpeedMul * invMul
            }
            return speedNow() * powerSpeedMul
        }
        for (w in walls) if (!w.resolved) {
            val invMul = if (isReverse(w.index)) 0.82f else 1f
            return speedNow() * w.mul * slowMul * invMul
        }
        return speedNow() * slowMul
    }

    private fun pickGap(index: Int, prev: Int): Int {
        if (index == 1) return GAP_RIGHT
        if (index == 2) { lastJumpAt = 2; return GAP_JUMP }
        if (index == 3) return GAP_LEFT
        // endless me jump walls ke beech kam se kam 3 walls (warna re-arm hone se pehle agla jump aa jata hai)
        val jumpOk = !endless || index - lastJumpAt >= 4
        val bag = if (isReverse(index) || !jumpOk) intArrayOf(GAP_LEFT, GAP_LEFT, GAP_RIGHT, GAP_RIGHT, GAP_CENTER)
        else intArrayOf(GAP_LEFT, GAP_LEFT, GAP_RIGHT, GAP_RIGHT, GAP_CENTER, GAP_JUMP)
        var g = bag[Random.nextInt(bag.size)]
        var guard = 0
        while (g == prev && guard++ < 5) g = bag[Random.nextInt(bag.size)]
        if (g == GAP_JUMP) lastJumpAt = index
        return g
    }

    private fun spawnWall(index: Int, dist: Float = Z_FAR) {
        val prev = if (walls.isNotEmpty()) walls[walls.size - 1].gap else -1
        val mul = if (isSuperFast(index)) SUPER_FAST_MIN + Random.nextFloat() * (SUPER_FAST_MAX - SUPER_FAST_MIN) else 1f
        val picked = pickGap(index, prev)
        val w = Wall(index, camZ + dist, picked, mul = mul)
        // endless: dual wall - upar jump ka gap aur neeche ek floor gap (dono me se koi bhi)
        if (endless && picked != GAP_JUMP && !isReverse(index) && kindOf(index) != KIND_MOVE && Random.nextInt(100) < 20) {
            w.altGap = picked
            w.gap = GAP_DUAL
        }
        walls.add(w)
    }

    private fun activatePower(kind: Int) {
        power = kind
        powerWallsLeft = 0
        powerTimeLeft = 0.0
        when (kind) {
            PWR_SHIELD -> { powerTimeLeft = 30.0; shieldLeft = 1 }
            PWR_SCORE2 -> powerTimeLeft = 15.0
            PWR_SLOW -> powerTimeLeft = 15.0
            PWR_AUTO -> powerTimeLeft = 35.0      // sound jitna lamba hai utna hi
            PWR_RUSH -> powerTimeLeft = 10.0
        }
        msgText = PWR_NAMES[kind] + "!"
        msgUntil = now + 700.0
        shake = max(shake, 0.55f)
        sfx.playPower(kind)
        spawnBurst(cx, chh * 0.52f, PWR_COLORS[kind], 18)
    }

    private fun endPower() {
        power = -1
        powerTimeLeft = 0.0
        powerWallsLeft = 0
        slowAfterUntil = now + 4000.0        // khatam hote hi 4 s tak dheere-dheere normal
        noHitUntil = now + 2000.0            // aur 2 s tak koi wall hit nahi
        sfx.stopPower()
        // agla power-up kam se kam 85 walls baad, zyada se zyada 300 ke andar
        powerNextAt = dodged + 85 + Random.nextInt(0, 140)
    }

    private fun startEndless() {
        endless = true
        levelIndex = 0
        totalWalls = 1_000_000
        maxHits = 0
        endlessPlan.clear()
        lastInvertEnd = 0
        lastJumpAt = -10
        extendEndlessPlan()
        power = -1
        powerTimeLeft = 0.0
        powerWallsLeft = 0
        powerSpeedMul = 1f
        powerMeter = 0f
        hitTimes.clear()
        slowAfterUntil = 0.0
        noHitUntil = 0.0
        hitWindowUntil = 0.0
        lastTapAt = 0.0
        powerNextAt = 18 + Random.nextInt(0, 20)
        sharePhoto = null
        resetGame()
        beginRecording()
        beginScan(0)
    }

    private fun beginRecording() {
        videoState = 0
        if (!recOn) return
        if (endless) recorder?.startRun(recFullEndless, recWindow)
        else recorder?.startRun(true, 30)          // levels: poora level save hota hai
        val full = if (endless) recFullEndless else true
        sfx.tapStart(if (full) 320 else recWindow + 8)
    }

    private fun beginScan(reason: Int) {
        scanStep = 0
        scanStepAt = 0.0
        scanGotLeft = false
        scanGotRight = false
        scanGotUp = false
        scanMinX = 1f
        scanMaxX = 0f
        scanNeutralSum = 0f
        scanNeutralYSum = 0f
        scanNeutralNoseSum = 0f
        scanNeutralN = 0
        scanFaceSum = 0f
        scanFaceN = 0
        scanUpLift = 0f
        scanNeutralX = 0f
        scanNeutralY = 0f
        scanNeutralNose = 0f
        leanMul = 1f
        jumpMul = 1f
        nearMisses = 0
        liftSm = 0f
        liftOff = 0f
        leanOff = 0f
        up = false
        jumpArmed = true
        setPhase(PHASE_SCAN)
    }

    private fun scanFace(x: Float, y: Float, noseY: Float, faceH: Float) {
        if (scanStepAt == 0.0) {
            scanStepAt = now
            scanNeutralX = x
            scanNeutralY = y
            scanNeutralNose = noseY
        }
        // neutral samples (sirf step 0 ke pehle 0.5 s, jab player seedha hai) -> baseline
        if (scanStep == 0 && now - scanStepAt < 500.0) {
            scanNeutralSum += x
            scanNeutralYSum += y
            scanNeutralNoseSum += noseY
            scanNeutralN++
        }
        scanFaceSum += faceH
        scanFaceN++

        val raw = -(x - scanNeutralX)
        val lt = leanTh()
        val fh = max(0.05f, faceH)
        when (scanStep) {
            0 -> {                                  // LEAN LEFT
                scanMinX = min(scanMinX, x)
                if (raw < -lt * 1.2f) { scanGotLeft = true; nextScanStep() }
            }
            1 -> {                                  // LEAN RIGHT
                scanMaxX = max(scanMaxX, x)
                if (raw > lt * 1.2f) { scanGotRight = true; nextScanStep() }
            }
            else -> {                               // LOOK UP
                val lift = max((scanNeutralNose - noseY) / fh, (scanNeutralY - y) / fh)
                if (lift > scanUpLift) scanUpLift = lift
                if (lift > jumpTh() * 1.2f) { scanGotUp = true; nextScanStep() }
            }
        }
        // step timeout -> aage badho (kabhi block na ho)
        if (scanStepAt > 0.0 && now - scanStepAt > 4000.0) nextScanStep()
    }

    private fun nextScanStep() {
        if (scanStep >= 2) { finishScan(); return }
        scanStep++
        scanStepAt = 0.0
    }

    private fun finishScan() {
        if (scanNeutralN > 0) {
            baseX = scanNeutralSum / scanNeutralN
            baseY = scanNeutralYSum / scanNeutralN
            baseNoseY = scanNeutralNoseSum / scanNeutralN
        }
        if (scanFaceN > 0) {
            baseFaceH = scanFaceSum / scanFaceN
        }
        if (scanGotLeft && scanGotRight) {
            val amp = (scanMaxX - scanMinX) / 2f
            val cur = leanTh()
            if (amp > 0.0005f && cur > 0.0005f) leanMul = (0.45f * amp / cur).coerceIn(0.5f, 1.6f)
            if (scanNeutralN == 0) baseX = (scanMaxX + scanMinX) / 2f
        }
        if (scanGotUp) {
            val cur = jumpTh()
            if (scanUpLift > 0.0005f && cur > 0.0005f) jumpMul = (0.45f * scanUpLift / cur).coerceIn(0.5f, 1.6f)
        }
        liftSm = 0f
        liftOff = 0f
        leanOff = 0f
        up = false
        jumpArmed = true
        cdN = 0
        setPhase(PHASE_COUNT)
        countdownAt = now
    }

    private fun beginCalib() {
        cdN = 0
        calibStart = 0.0
        calibSx = 0f
        calibSy = 0f
        calibNose = 0f
        calibFaceH = 0f
        calibN = 0
        liftSm = 0f
        liftOff = 0f
        jumpReadyAt = 0.0
        up = false
        jumpArmed = true
        setPhase(PHASE_CALIB)
    }

    private fun finishEndless() {
        levelWon = false
        sfx.stopPower()
        if (dodged > endlessBest) {
            endlessBest = dodged
            prefs.edit().putInt("endless_best", endlessBest).apply()
        }
        if (score > endlessBestScore) {
            endlessBestScore = score
            prefs.edit().putInt("endless_best_score", endlessBestScore).apply()
        }
        writeRunLog(false)
        if (recOn) { recorder?.freeze(); sfx.tapSuspend() }
        nearestWall = null
        overPending = true
        overAt = now + 1100.0
        sfxEnd()
    }

    private fun startLevel(idx: Int) {
        endless = false
        levelIndex = max(0, min(LEVEL_COUNT - 1, idx))
        val sp = LEVELS[levelIndex]
        totalWalls = sp.walls
        maxHits = sp.maxHits
        resetGame()          // counters + walls abhi reset, countdown se pehle
        beginRecording()
        beginScan(0)
    }

    private fun resetGame() {
        walls.clear()
        nextWall = 1
        hits = 0
        dodged = 0
        shake = 0f
        levelShown = -1
        hintShown = -1
        targetShown = -1
        nearestWall = null
        reverseNow = false
        streak = 0
        bestStreak = 0
        score = 0
        playTime = 0.0
        runEvents.clear()
        hintAt = 0.0
        matchedAt = 0.0
        trackedWall = null
        if (endless) {
            hearts = 10
            breakMode = false
            power = -1
            powerTimeLeft = 0.0
            powerWallsLeft = 0
            powerSpeedMul = 1f
            sfx.stopPower()
        }
        hitsLeft = 0
        hitsRight = 0
        hitsCenter = 0
        hitsJump = 0
        slowWallsLeft = 0
        newBest = false
        particles.clear()
        hitFlash = 0f
        introUntil = now + 1600.0
    }

    private fun centerTol(): Float = leanTh() * 2.1f

    private fun sensMul(): Float = when (sensLevel) {
        0 -> 1.45f
        2 -> 0.72f
        else -> 1f
    }

    // face chhota (dur) ya bada (paas) hone par bhi control same lage
    private fun faceScale(): Float {
        if (baseFaceW < 0.01f || faceW < 0.01f) return 1f
        return (faceW / baseFaceW).coerceIn(0.55f, 1.8f)
    }

    private fun leanTh(): Float = LEAN_TH * sensMul() * faceScale() * leanMul
    private fun jumpTh(): Float = JUMP_TH * sensMul() * jumpMul

    private fun inGap(gap: Int, index: Int): Boolean {
        val l = if (isReverse(index)) -lean else lean
        return when (gap) {
            GAP_LEFT -> l == -1
            GAP_RIGHT -> l == 1
            GAP_JUMP -> up
            GAP_DUAL -> false
            // centre: thoda sa hilne par bhi pass, warna bich me chalti saans par hit lagta tha
            else -> abs(sideways) < centerTol()
        }
    }

    // dual wall: jump ka gap ho ya floor ka gap, dono me se koi bhi chalega
    private fun passes(w: Wall): Boolean {
        if (inGap(w.gap, w.index)) return true
        if (w.gap == GAP_DUAL) return inGap(w.altGap, w.index)
        return false
    }

    private fun inRect(r: FloatArray, x: Float, y: Float) = x > r[0] && x < r[1] && y > r[2] && y < r[3]

    private fun recordEvent(w: Wall, ok: Boolean) {
        if (!dataOn) return
        val fw = max(0.05f, faceW)
        val react = if (matchedAt > 0.0) (matchedAt - hintAt).toInt() else -1
        runEvents.add(
            "{\"i\":" + w.index +
                ",\"k\":" + kindOf(w.index) +
                ",\"g\":" + w.gap +
                ",\"a\":" + w.altGap +
                ",\"lean\":" + round3(sideways / fw) +
                ",\"thL\":" + round3(leanTh() / fw) +
                ",\"lift\":" + round3(liftSm) +
                ",\"thJ\":" + round3(jumpTh()) +
                ",\"rt\":" + react +
                ",\"r\":" + (if (ok) 1 else 0) + "}"
        )
        if (runEvents.size > 1200) runEvents.removeAt(0)
    }

    private fun round3(v: Float): Float = kotlin.math.round(v * 1000f) / 1000f

    private fun judge(w: Wall) {
        var ok = passes(w)
        if (!ok && now < noHitUntil) ok = true
        recordEvent(w, ok)

        if (ok) {
            dodged++
            // auto dodge aur rush ke dauran combo nahi badhta
            val noCombo = (power == PWR_AUTO || power == PWR_RUSH)
            if (!noCombo) {
                streak++
                if (streak > bestStreak) bestStreak = streak
            }
            passPulse = 1f
            if (endless && power < 0 && powerMeter < 1f) powerMeter = min(1f, powerMeter + meterStep())
            sfxPass()
            // power-up icon isi gap me tha to turant activate
            if (w.power >= 0) {
                activatePower(w.power)
                w.power = -1
            }
            if (endless) {
                var pts = (10 * streakScoreMul()).toInt()
                if (power == PWR_SCORE2) pts *= 5
                if (power == PWR_RUSH) pts *= 3
                val k = kindOf(w.index)
                if (k == KIND_FAST || k == KIND_REVERSE) pts += 5
                pts = (pts * wallScoreMul()).toInt()
                score += pts
                if (dodged % 100 == 0) {
                    score += (500 * streakScoreMul()).toInt()
                    if (hearts < 10) hearts++ else score += (1000 * streakScoreMul()).toInt()
                    msgText = if (hearts >= 10) "HEART FULL  +1000" else "HEART +1"
                    msgUntil = now + 700.0
                }
            } else {
                var pts = (10 * streakScoreMul()).toInt()
                val k = kindOf(w.index)
                if (k == KIND_FAST || k == KIND_REVERSE) pts += 5
                pts = (pts * wallScoreMul()).toInt()
                score += pts
            }
            spawnBurst(cx, chh * 0.52f, 0xFF5EEAD4.toInt(), 12)
            if (streak >= 5 && streak % 5 == 0) {
                msgText = "STREAK $streak"
                msgUntil = now + 600.0
            }
            // bilkul wall ke paas se nikla -> CLOSE!
            if (w.gap != GAP_JUMP && abs(sideways) < leanTh() * 1.15f) {
                msgText = "CLOSE!"
                msgUntil = now + 500.0
            }
        } else {
            // icon miss ho gaya -> 300 walls ke andar dobara aayega
            if (w.power >= 0) {
                w.power = -1
                powerNextAt = w.index + 10 + Random.nextInt(0, 40)
            }
            // shield: ek hit maaf
            if (power == PWR_SHIELD) {
                hitFlash = 0.5f
                shieldLeft--
                if (shieldLeft <= 0) {
                    endPower()
                    msgText = "SHIELD GONE"
                } else {
                    msgText = "SHIELD SAVED YOU"
                }
                msgUntil = now + 700.0
                return
            }
            hits++
            streak = 0
            if (endless) {
                // 1 hit -> 10 s ka window (meter gray + ulta time). Us window me dusra hit -> charge khatam
                if (now < hitWindowUntil) {
                    if (powerMeter < 1f) powerMeter = 0f
                    hitWindowUntil = 0.0
                } else {
                    hitWindowUntil = now + 10000.0
                }
                hearts--
                if (hearts <= 0) { finishEndless(); return }
            }
            when (w.gap) {
                GAP_LEFT -> hitsLeft++
                GAP_RIGHT -> hitsRight++
                GAP_JUMP -> hitsJump++
                else -> hitsCenter++
            }
            if (levelIndex >= 29) slowWallsLeft = 3     // level 30+: hit ke baad 3 walls slow
            w.hit = true
            shake = 1f
            hitFlash = 1f
            sfxHit()
            if (vibrateOn) vibrate()
            msgText = "HIT!"
            msgUntil = now + 450.0
            // hits limit cross hote hi level khatam
            if (maxHits > 0 && hits > maxHits) {
                endGame()
            }
            // near miss: player ne gesture kiya par count nahi hua -> 2 baar me guided recalibration
            if (phase == PHASE_PLAY) {
                val gg = if (w.gap == GAP_DUAL) w.altGap else w.gap
                var near = false
                when (gg) {
                    GAP_JUMP -> if (liftSm - liftOff >= jumpTh() * 0.45f) near = true
                    GAP_LEFT -> {
                        val ds = if (isReverse(w.index)) 1f else -1f
                        if (sideways * ds > 0f && abs(sideways) >= leanTh() * 0.25f) near = true
                    }
                    GAP_RIGHT -> {
                        val ds = if (isReverse(w.index)) -1f else 1f
                        if (sideways * ds > 0f && abs(sideways) >= leanTh() * 0.25f) near = true
                    }
                }
                if (near) {
                    nearMisses++
                    if (nearMisses >= 2) { nearMisses = 0; beginScan(2) }
                }
            }
        }
    }

    private fun writeRunLog(won: Boolean) {
        if (!dataOn) return
        // snapshot (cheap) on the UI thread; the string build + file work go to a background thread
        val events = runEvents.joinToString(",")
        runEvents.clear()
        val ts = System.currentTimeMillis()
        val mode = if (endless) "endless" else "level"
        val lvl = if (endless) 0 else levelIndex + 1
        val wallsV = if (endless) dodged + hits else totalWalls
        val d = dodged; val h = hits
        val hl = hitsLeft; val hr = hitsRight; val hc = hitsCenter; val hj = hitsJump
        val bs = bestStreak; val sc = score
        val tms = (playTime * 1000).toInt()
        val acc = if (d + h > 0) (d * 100f / (d + h)).toInt() else 100
        Thread {
            try {
                val dir = java.io.File(context.filesDir, "data/runs")
                if (!dir.exists()) dir.mkdirs()
                val sb = StringBuilder()
                sb.append("{\"v\":1")
                sb.append(",\"ts\":").append(ts)
                sb.append(",\"mode\":\"").append(mode).append("\"")
                sb.append(",\"level\":").append(lvl)
                sb.append(",\"won\":").append(if (won) "true" else "false")
                sb.append(",\"walls\":").append(wallsV)
                sb.append(",\"dodged\":").append(d)
                sb.append(",\"hits\":").append(h)
                sb.append(",\"hL\":").append(hl).append(",\"hR\":").append(hr)
                sb.append(",\"hC\":").append(hc).append(",\"hJ\":").append(hj)
                sb.append(",\"streak\":").append(bs)
                sb.append(",\"score\":").append(sc)
                sb.append(",\"timeMs\":").append(tms)
                sb.append(",\"acc\":").append(acc)
                sb.append(",\"events\":[").append(events).append("]}")
                java.io.File(dir, "run_" + ts + ".json").writeText(sb.toString())
                // total data max 10 MB -> purane runs delete
                val files = dir.listFiles()?.sortedBy { it.name } ?: return@Thread
                var total = files.sumOf { it.length() }
                val cap = 10L * 1024 * 1024
                var i = 0
                while (total > cap && i < files.size - 1) {
                    total -= files[i].length()
                    files[i].delete()
                    i++
                }
            } catch (e: Exception) { }
        }.start()
    }

    private var statsCache = "0 runs"
    private var statsAt = 0.0
    private var statsBusy = false

    private fun dataStats(): String {
        if (now - statsAt > 3000.0 && !statsBusy) {
            statsAt = now
            statsBusy = true
            Thread {
                try {
                    val dir = java.io.File(context.filesDir, "data/runs")
                    val files = dir.listFiles()
                    val txt = if (files == null) "0 runs"
                    else files.size.toString() + " runs  -  " + (files.sumOf { it.length() } / 1024) + " KB"
                    statsCache = txt
                } catch (e: Exception) { }
                statsBusy = false
            }.start()
        }
        return statsCache
    }

    private fun clearRunData() {
        Thread {
            try {
                val dir = java.io.File(context.filesDir, "data/runs")
                dir.listFiles()?.forEach { it.delete() }
                statsCache = "0 runs"
            } catch (e: Exception) { }
        }.start()
    }

    private fun endGame() {
        setPhase(PHASE_OVER)
        nearestWall = null
        // level pass: sab walls paar, aur hits limit ke andar
        levelWon = maxHits == 0 || hits <= maxHits
        if (levelWon) {
            // confetti
            val cols = intArrayOf(0xFF5EEAD4.toInt(), 0xFFFFD23F.toInt(), 0xFFFF4D7D.toInt(), 0xFF3EC8FF.toInt())
            for (k in 0 until 26) {
                particles.add(
                    Particle(
                        rnd.nextFloat() * cw,
                        -20f - rnd.nextFloat() * 120f,
                        (rnd.nextFloat() - 0.5f) * 120f,
                        160f + rnd.nextFloat() * 220f,
                        1.4f + rnd.nextFloat() * 0.8f,
                        2.2f,
                        cols[k % cols.size]
                    )
                )
            }
            val key = "lvl_best_" + levelIndex
            val prev = prefs.getInt(key, -1)
            if (prev < 0 || hits < prev) prefs.edit().putInt(key, hits).apply()
            prefs.edit().putBoolean("lvl_done_" + levelIndex, true).apply()

            val stars = when {
                hits == 0 -> 3
                hits <= max(1, maxHits / 2) -> 2
                else -> 1
            }
            val oldStars = prefs.getInt("lvl_stars_" + levelIndex, 0)
            if (stars > oldStars) prefs.edit().putInt("lvl_stars_" + levelIndex, stars).apply()
        }
        newBest = levelWon && (bestHits < 0 || hits < bestHits)
        if (newBest) {
            bestHits = hits
            prefs.edit().putInt("best", bestHits).apply()
        }
        writeRunLog(levelWon)
        if (recOn) { recorder?.freeze(); sfx.tapSuspend() }
        sfxEnd()
    }

    // ---- head input (from MainActivity) ------------------------------------

    fun onFace(x: Float, y: Float, w: Float, noseY: Float = 0.5f, faceH: Float = 0.2f) {
        faceSeen = true
        faceW = w.coerceIn(0.05f, 0.9f)
        noseYNow = noseY
        faceHNow = faceH.coerceIn(0.05f, 0.9f)
        lastFaceAt = now
        cameraDenied = false
        if (phase == PHASE_CALIB) {
            if (calibStart == 0.0) calibStart = now
            calibSx += x
            calibSy += y
            calibNose += noseY
            calibFaceH += faceH
            calibN++
            if (calibN == 1) baseFaceW = w
            if (now - calibStart >= CALIB_MS && calibN >= 3) {
                baseX = calibSx / calibN
                baseY = calibSy / calibN
                baseFaceW = w
                baseNoseY = calibNose / calibN
                baseFaceH = calibFaceH / calibN
                liftSm = 0f
                up = false
                jumpArmed = true
                setPhase(PHASE_COUNT)
                countdownAt = now
            }
        } else if (phase == PHASE_SCAN) {
            scanFace(x, y, noseY, faceH)
        } else if (phase == PHASE_COUNT) {
            // countdown ke dauraan bhi baseline banao (player asli khel position me hota hai)
            cdSx += x
            cdSy += y
            cdNose += noseY
            cdFaceH += faceH
            cdFaceW += w
            cdN++
        } else if (phase == PHASE_PLAY || phase == PHASE_OVER) {
            readHead(x, y)
        }
    }

    fun onNoFace() {
        faceSeen = false
    }

    fun onCameraDenied() {
        cameraDenied = true
        faceSeen = false
    }

    private fun readHead(hx: Float, hy: Float) {
        headX = hx
        headY = hy
        val dx = headX - baseX
        val raw0 = -dx
        // resting lean ka slow baseline: baseX kabhi galat ho jaye to bhi lean khud theek ho jata hai
        leanOff += (raw0 - leanOff) * 0.0012f
        val raw = raw0 - leanOff
        val lt = leanTh()
        lean = when {
            raw > lt * 0.55f -> 1
            raw < -lt * 0.55f -> -1
            else -> 0
        }
        // lift: nose tip + face centre, dono face height ke hisaab se (paas / door se farak nahi)
        val fh = max(0.05f, faceHNow)
        val lift = max((baseNoseY - noseYNow) / fh, (baseY - headY) / fh)
        liftSm += (lift - liftSm) * 0.75f

        // resting lift ka slow baseline: baseline offset (0.3-1.4 face heights) khud theek ho jata hai
        liftOff += (liftSm - liftOff) * 0.0015f
        val liftAdj = liftSm - liftOff

        // jump: sar jitna upar, utna upar; neeche aate hi band (max 1.5 s)
        // 1.5 s baad 0.35 s ke cooldown par dobara jump ho sakta hai (sar upar rahe to bhi)
        val jt = jumpTh()
        if (up) {
            if (liftAdj < jt * 0.45f) {
                up = false
                jumpArmed = true
            } else if (now - upAt > JUMP_MS) {
                up = false
                jumpArmed = false
                jumpReadyAt = now + 350.0
            }
        } else if (jumpArmed) {
            if (liftAdj > jt) {
                up = true
                upAt = now
                jumpArmed = false
                sfxJump()
            }
        } else if (liftAdj < jt * 0.45f || now > jumpReadyAt) {
            jumpArmed = true
        }

        // background recalibration (chupke se): sar lagbhag centre me ho to base dheere-dheere follow kare
        if (abs(raw) < lt * 0.45f && liftSm < jt * 0.45f) {
            val k = 0.0015f
            baseX += (headX - baseX) * k
            baseY += (headY - baseY) * k
            baseNoseY += (noseYNow - baseNoseY) * k
            baseFaceH += (faceHNow - baseFaceH) * k
        }

        sideways = raw

        // reverse walls: the camera is inverted
        val dir = if (reverseNow) -sideways else sideways
        camXTarget = (dir * 11f).coerceIn(-0.82f, 0.82f)
        roll = (dir * 1.9f).coerceIn(-0.22f, 0.22f)
    }

    // ---- update ------------------------------------------------------------

    // pehla gap-move wall aur pehla reverse wall = challenge shuru
    private fun isChallengeWall(w: Wall): Boolean {
        if (w.index > 1) {
            val k = kindOf(w.index)
            val prev = kindOf(w.index - 1)
            if (k != prev && (k == KIND_MOVE || k == KIND_REVERSE)) return true
        }
        return false
    }

    private fun update(dt: Float) {
        if (overPending) return
        playTime += dt
        if (endless) {
            if (playTime >= 300.0) {
                breakMode = true
                breakAt = now
                sfx.pauseMusic()
                setPhase(PHASE_PAUSE)
                return
            }
            // power-up timers (pause me update nahi chalta, isliye timer bhi ruk jata hai)
            if (power >= 0) {
                powerTimeLeft -= dt
                if (powerTimeLeft <= 0.0) endPower()
            }
            val targetMul = when {
                power == PWR_SLOW -> 0.55f
                power == PWR_RUSH -> 4.16f
                now < slowAfterUntil -> {
                    // power khatam hone ke baad dheere-dheere normal speed (4 s tak)
                    val left = ((slowAfterUntil - now) / 4000.0).toFloat().coerceIn(0f, 1f)
                    0.80f + 0.20f * (1f - left)
                }
                else -> 1f
            }
            powerSpeedMul += (targetMul - powerSpeedMul) * min(1f, dt * 2.5f)
        }
        // auto play (AUTO DODGE / RUSH): camera se zyada priority.
        // Judge se PEHLE chalta hai, warna readHead ki camera value judge ho jati hai.
        if (endless && (power == PWR_AUTO || power == PWR_RUSH)) {
            var nw: Wall? = null
            for (w in walls) if (!w.resolved) { nw = w; break }
            if (nw != null) {
                val g = if (nw.gap == GAP_DUAL) nw.altGap else nw.gap
                when (g) {
                    GAP_LEFT -> {
                        val sg = if (isReverse(nw.index)) 1 else -1
                        lean = sg
                        sideways = sg * leanTh() * 2f
                        camXTarget = sg * 0.8f
                        roll = sg * 0.2f
                    }
                    GAP_RIGHT -> {
                        val sg = if (isReverse(nw.index)) -1 else 1
                        lean = sg
                        sideways = sg * leanTh() * 2f
                        camXTarget = sg * 0.8f
                        roll = sg * 0.2f
                    }
                    GAP_CENTER -> { lean = 0; sideways = 0f; camXTarget = 0f; roll = 0f }
                    GAP_JUMP -> { up = true; upAt = now }
                }
            }
        }
        // naya challenge aane wala ho to us doori me speed slow
        var slow = 1f
        for (w in walls) {
            if (w.resolved) continue
            val d = w.worldZ - camZ
            if (isChallengeWall(w) && d > HIT_Z) slow = 0.62f
            break
        }
        camZ += currentSpeed() * slow * dt

        for (w in walls) {
            val d = w.worldZ - camZ
            if (!w.moved && gapMovesAt(w.index) && d <= GAP_MOVE_Z) {
                val opts = intArrayOf(GAP_LEFT, GAP_CENTER, GAP_RIGHT, GAP_JUMP).filter { it != w.gap }
                w.prevGap = w.gap
                w.gap = opts[Random.nextInt(opts.size)]
                w.moved = true
                w.movedAt = now
                shake = max(shake, 0.35f)
                sfxMove()
                hintShown = -1
            }
            if (!w.resolved && d <= HIT_Z) {
                w.resolved = true
                judge(w)
                if (slowWallsLeft > 0) slowWallsLeft--
            }
        }

        // walls that went past the camera are gone
        val it = walls.iterator()
        while (it.hasNext()) if (it.next().worldZ - camZ <= GONE_Z) it.remove()

        if (nextWall <= totalWalls) {
            val lastDist = if (walls.isEmpty()) Z_FAR else walls[walls.size - 1].worldZ - camZ
            if (walls.isEmpty() || lastDist <= Z_FAR - SPACING) {
                val idx = nextWall++
                // challenge shuru hone se pehle thoda extra gap, taki koi wall paas na aaye
                val k = kindOf(idx)
                val isChallengeStart = idx > 1 && k != kindOf(idx - 1) && (k == KIND_MOVE || k == KIND_REVERSE)
                spawnWall(idx, if (isChallengeStart) Z_FAR + SPACING * 1.8f else Z_FAR)
            }
        }

        var nearest: Wall? = null
        for (w in walls) if (!w.resolved) { nearest = w; break }
        nearestWall = nearest
        if (nearest != null && nearest !== trackedWall) {
            trackedWall = nearest
            hintAt = now
            matchedAt = 0.0
        }
        if (nearest != null && matchedAt == 0.0 && passes(nearest)) matchedAt = now
        reverseNow = nearest != null && isReverse(nearest.index)

        if (nearest != null) {
            val nd = nearest.worldZ - camZ
            val lv = kindOf(nearest.index)
            if (lv != levelShown) {
                levelShown = lv
                sfxLevel()
            }
            val cueGap = if (nearest.gap == GAP_DUAL) nearest.altGap else nearest.gap
            setCue(cueGap, nd)
            if (cueGap != targetShown) targetShown = cueGap
            setReverse(isReverse(nearest.index))
        } else {
            hintShown = -1
            targetShown = -1
            setReverse(false)
        }

        if (nextWall > totalWalls && walls.isEmpty()) endGame()
    }

    private fun setReverse(on: Boolean) {
        if (on == reverseShown) return
        reverseShown = on
        if (on) {
            msgText = "INVERT!"
            msgUntil = now + 900.0
            sfxLevel()
        }
    }

    private fun setCue(gap: Int, dist: Float) {
        if (gap != hintShown) hintShown = gap
    }

    // ---- projection --------------------------------------------------------

    private fun pz(z: Float) = focalNow / max(z, 0.05f)
    private fun px(x: Float, z: Float) = cx + (x - camX) * pz(z)
    private fun py(y: Float, z: Float) = cy + (y - camY) * pz(z)

    private val CW3 = (2 * W) / 3f
    private val CH3 = (2 * H) / 3f

    private fun gapRect(gap: Int): FloatArray = when (gap) {
        GAP_LEFT -> floatArrayOf(-W, -W + CW3, -H, H)
        GAP_CENTER -> floatArrayOf(-CW3 / 2f, CW3 / 2f, -H, H)
        GAP_RIGHT -> floatArrayOf(W - CW3, W, -H, H)
        GAP_JUMP -> floatArrayOf(-W, W, -H, -H + 2 * CH3)
        else -> floatArrayOf(-W, -W + CW3, -H, H)
    }

    private fun easeOutBack(t: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1f
        return 1f + c3 * (t - 1f).pow(3) + c1 * (t - 1f).pow(2)
    }

    private fun gapRectNow(w: Wall): FloatArray {
        val to = if (w.gap == GAP_DUAL) gapRect(GAP_JUMP) else gapRect(w.gap)
        if (w.movedAt == 0.0 || w.prevGap < 0) return to
        val t = ((now - w.movedAt) / GAP_SLIDE_MS).toFloat()
        if (t >= 1f) return to
        val from = gapRect(w.prevGap)
        val k = easeOutBack(t)
        fun mix(a: Float, b: Float) = a + (b - a) * k
        return floatArrayOf(
            max(-W, mix(from[0], to[0])),
            min(W, mix(from[1], to[1])),
            max(-H, mix(from[2], to[2])),
            min(H, mix(from[3], to[3]))
        )
    }

    private fun cellRect(c: Int, r: Int): FloatArray =
        floatArrayOf(-W + c * CW3, -W + (c + 1) * CW3, -H + r * CH3, -H + (r + 1) * CH3)

    // ---- drawing -----------------------------------------------------------

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cw = w.toFloat()
        chh = h.toFloat()
        cx = cw / 2f
        cy = chh * 0.5f
        focal = chh * 0.42f
        focalNow = focal
        bgShader = RadialGradient(
            cx, cy, chh * 0.8f,
            intArrayOf(0xFF0B3A28.toInt(), 0xFF04201A.toInt(), 0xFF010805.toInt()),
            floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP
        )
        floorShader = LinearGradient(
            0f, cy, 0f, chh,
            intArrayOf(0xFF073524.toInt(), 0xFF0B4A33.toInt()),
            null, Shader.TileMode.CLAMP
        )
        ceilShader = LinearGradient(
            0f, 0f, 0f, cy,
            intArrayOf(0xFF010F0A.toInt(), 0xFF04241A.toInt()),
            null, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(c: Canvas) {
        val t = System.nanoTime() / 1_000_000.0
        val dt = if (lastT == 0.0) 0f else ((t - lastT) / 1000.0).coerceAtMost(0.05).toFloat()
        lastT = t
        now = t

        if (facePending) {
            facePending = false
            if (faceNone) onNoFace() else onFace(faceXv, faceYv, faceWv, faceNosev, faceHv)
        }

        if (phase == PHASE_COUNT) {
            val left = ceil(COUNTDOWN_S - (t - countdownAt) / 1000.0).toInt()
            if (left <= 0) {
                if (cdN >= 5) {
                    baseX = cdSx / cdN
                    baseY = cdSy / cdN
                    baseNoseY = cdNose / cdN
                    baseFaceH = cdFaceH / cdN
                    baseFaceW = (cdFaceW / cdN).coerceIn(0.06f, 0.7f)
                    liftSm = 0f
                    liftOff = 0f
                    leanOff = 0f
                }
                cdSx = 0f
                cdSy = 0f
                cdNose = 0f
                cdFaceH = 0f
                cdFaceW = 0f
                cdN = 0
                setPhase(PHASE_PLAY)
                lastFaceAt = now          // auto-pause turant na ho
                levelShown = 0
                sfxGo()
            }
        }
        if (overPending && now >= overAt) {
            overPending = false
            setPhase(PHASE_OVER)
        }
        if (phase == PHASE_PLAY && now - lastFaceAt > 1200.0) {
            autoPaused = true
            setPhase(PHASE_PAUSE)
        }
        if (phase == PHASE_PAUSE && autoPaused && faceSeen && now - lastFaceAt < 400.0) {
            autoPaused = false
            beginScan(1)
        }
        if (phase == PHASE_PLAY) update(dt)

        if (fadeIn > 0f) fadeIn = max(0f, fadeIn - dt * 4.5f)
        screenAnim += dt
        if (passPulse > 0f) passPulse = max(0f, passPulse - dt * 3.5f)

        // camera smoothing + bob + jump spring
        camX += (camXTarget - camX) * min(1f, dt * (if (endless && (power == PWR_AUTO || power == PWR_RUSH)) 30f else 12f))
        val jt = if (up) 1f else 0f
        jumpVel += ((jt - jumpAnim) * 210f - jumpVel * 20f) * dt
        jumpAnim += jumpVel * dt
        if (jumpAnim < -0.15f) { jumpAnim = -0.15f; jumpVel = 0f }
        focalNow = focal * (1f + 0.05f * jumpAnim + 0.035f * passPulse)
        camY = sin((t / 1000.0) * 9.0).toFloat() * 0.012f - jumpAnim * 0.5f

        if (shake > 0f) shake = max(0f, shake - dt * 3f)
        if (hitFlash > 0f) hitFlash = max(0f, hitFlash - dt * 2.4f)

        var pi = particles.size - 1
        while (pi >= 0) {
            val p = particles[pi]
            p.life -= dt
            if (p.life <= 0f) {
                particles.removeAt(pi)
            } else {
                p.x += p.vx * dt
                p.y += p.vy * dt
                p.vx *= 0.94f
                p.vy = p.vy * 0.94f + 420f * dt
            }
            pi--
        }

        // 3D pehle render karo, phir 2D overlay -> dono ek hi frame me (koi lag nahi)
        val s3a = scene3D
        scene3DActive = s3a != null && s3a.ready &&
            (phase == PHASE_CALIB || phase == PHASE_COUNT || phase == PHASE_PLAY || phase == PHASE_PAUSE)
        updateScene3D()
        render(c)
        captureVideoFrame()
        invalidate()
    }

    // ---- 3D scene (Filament) -------------------------------------------------

    private fun updateScene3D() {
        val s3 = scene3D ?: return
        if (!s3.ready || !scene3DActive) return
        try {
            val fov = Math.toDegrees(2.0 * kotlin.math.atan(chh / (2.0 * focalNow))).toFloat()
            s3.setCamera(camX, -camY, camZ, roll, fov)
            s3.setCorridor(camZ, W, H)

            var ti = 0
            for (w in walls) {
                val d = w.worldZ - camZ
                if (d <= 0.3f || d > 26f) continue
                val g = gapRectNow(w)
                val g2: FloatArray? = if (w.gap == GAP_DUAL) gapRect(w.altGap) else null
                for (rr in 0..2) {
                    for (cc in 0..2) {
                        val x0 = -W + cc * CW3
                        val x1 = x0 + CW3
                        val y0 = -H + rr * CH3
                        val y1 = y0 + CH3
                        val tcx = (x0 + x1) / 2f
                        val tcy = (y0 + y1) / 2f
                        if (inRect(g, tcx, tcy)) continue
                        if (g2 != null && inRect(g2, tcx, tcy)) continue
                        if (ti >= Scene3D.MAX_TILES) break
                        // tile ka pivot neeche hai (y 0..1) -> centre ke liye aadha tile neeche
                        s3.setTile(ti, tcx, -(y0 + y1) / 2f - CH3 / 2f, w.worldZ + 0.093f, CW3, CH3)
                        ti++
                    }
                }
            }
            while (lastTileCount > ti) { lastTileCount--; s3.hideTile(lastTileCount) }
            lastTileCount = ti

            s3.render(System.nanoTime())
        } catch (t: Throwable) { }
    }


    // ---- save video: frame capture -----------------------------------------

    private fun captureVideoFrame() {
        if (!recOn || phase != PHASE_PLAY) return
        val rec = recorder ?: return
        if (rec.isBusy()) return
        val t = System.nanoTime() / 1_000_000.0
        if (t - recFrameAt < 1000.0 / VideoRecorder.FPS - 4.0) return
        recFrameAt = t
        try {
            val w = 432
            val h = ((w * chh / cw).toInt() / 2) * 2
            if (h < 100) return
            var bmp = recGameBmp
            if (bmp == null || bmp.width != w || bmp.height != h) {
                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                recGameBmp = bmp
            }
            val cv = Canvas(bmp)
            cv.save()
            cv.scale(w / cw, h / chh)
            cleanCapture = true
            captureMode = true
            try {
                render(cv)
            } finally {
                captureMode = false
                cleanCapture = false
            }
            cv.restore()
            rec.offerFrame(
                bmp, camProvider?.invoke(),
                if (endless) "ENDLESS" else "LEVEL " + (levelIndex + 1),
                wallLabelText(), wallProgressValue(),
                if (endless) hearts else -1, score
            )
        } catch (e: Exception) { }
    }

    private fun wallLabelText(): String {
        val n = dodged + hits + 1
        return if (endless) "WALL $n" else "WALL " + min(n, totalWalls) + "/" + totalWalls
    }

    private fun wallProgressValue(): Float =
        if (endless) hearts / 10f else (dodged + hits).toFloat() / max(1, totalWalls)

    private fun currentStars(): Int = when {
        hits == 0 -> 3
        hits <= max(1, maxHits / 2) -> 2
        else -> 1
    }

    private fun saveVideoNow() {
        if (!recOn || videoState == 1) return
        videoState = 1
        val fullRun = if (endless) recFullEndless else true
        val pcm = (if (micOn) micProvider?.invoke() else null) ?: sfx.tapLast(if (fullRun) 320 else recWindow + 4)
        val stars = if (endless) 3 else currentStars()
        recorder?.save(levelWon && !endless, stars, score, pcm) { ok ->
            post {
                videoState = if (ok) 2 else 3
                invalidate()
            }
        }
    }

    private fun render(c: Canvas) {
        val s3 = scene3D
        val use3D = !captureMode && s3 != null && s3.ready &&
            (phase == PHASE_CALIB || phase == PHASE_COUNT || phase == PHASE_PLAY || phase == PHASE_PAUSE)
        scene3DActive = use3D
        if (!use3D) {
            c.drawColor(0xFF02120c.toInt())
            // backdrop glow
            fill.shader = null
            fill.color = 0xFF03281c.toInt()
            c.drawRect(0f, 0f, cw, chh, fill)
        }

        if (phase == PHASE_HOME) { drawWithSlide(c) { drawHome(c) }; drawFade(c); return }
        if (phase == PHASE_HOWTO) { drawWithSlide(c) { drawHowTo(c) }; drawFade(c); return }
        if (phase == PHASE_SETTINGS) { drawWithSlide(c) { drawSettings(c) }; drawFade(c); return }
        if (phase == PHASE_VIDEO) { drawWithSlide(c) { drawVideoSettings(c) }; drawFade(c); return }
        if (phase == PHASE_POWERS) { drawWithSlide(c) { drawPowers(c) }; drawFade(c); return }
        if (phase == PHASE_MODE) { drawWithSlide(c) { drawMode(c) }; drawFade(c); return }
        if (phase == PHASE_LEVELS) { drawWithSlide(c) { drawLevels(c) }; drawFade(c); return }
        if (phase == PHASE_SOON) { drawWithSlide(c) { drawSoon(c) }; drawFade(c); return }
        if (phase == PHASE_STYLE) { drawWithSlide(c) { drawStyle(c) }; drawFade(c); return }
        if (phase == PHASE_SPLASH) { drawSplash(c); return }
        if (phase == PHASE_OVER) { drawWithSlide(c) { drawOver(c) }; drawFade(c); return }

        c.save()
        if (shake > 0.01f) {
            c.translate((Random.nextFloat() - 0.5f) * 22f * shake, (Random.nextFloat() - 0.5f) * 22f * shake)
        }
        c.rotate(Math.toDegrees(roll.toDouble()).toFloat(), cx, cy)

        if (!scene3DActive) drawCorridor(c)
        if (!scene3DActive && Scene3D.lastError.isNotEmpty()) {
            txt.textAlign = Paint.Align.CENTER
            txt.textSize = 9f * sp
            txt.color = 0xFFFF7A95.toInt()
            val msg = "3D off: " + Scene3D.lastError
            val per = 62
            var li = 0
            var off = 0
            while (off < msg.length && li < 4) {
                c.drawText(msg.substring(off, min(msg.length, off + per)), cx, chh - (10f + (3 - li) * 11f) * dp, txt)
                off += per
                li++
            }
        }

        // rings and walls together, far to near (reused array, no allocation)
        var count = 0
        val first = ceil((camZ + 0.45f) / RING_STEP) * RING_STEP
        var wz = first
        while (wz < camZ + 34f && count < items.size) {
            items[count].d = wz - camZ
            items[count].wall = null
            count++
            wz += RING_STEP
        }
        for (w in walls) {
            val d = w.worldZ - camZ
            if (d > 0.35f && count < items.size) {
                items[count].d = d
                items[count].wall = w
                count++
            }
        }
        for (i in 1 until count) {
            val td = items[i].d
            val tw = items[i].wall
            var j = i - 1
            while (j >= 0 && items[j].d < td) {
                items[j + 1].d = items[j].d
                items[j + 1].wall = items[j].wall
                j--
            }
            items[j + 1].d = td
            items[j + 1].wall = tw
        }
        for (i in 0 until count) {
            val it = items[i]
            if (it.wall == null) { if (!scene3DActive) drawRing(c, it.d) } else drawWall(c, it.wall!!, it.d)
        }

        c.restore()

        // particles (dodge sparks)
        for (p in particles) {
            fill.color = p.col
            fill.alpha = ((p.life / p.max) * 220f).toInt().coerceIn(0, 255)
            c.drawCircle(p.x, p.y, 3f * dp + 5f * dp * (p.life / p.max), fill)
        }
        fill.alpha = 255

        // active power-up effects
        if (endless && power >= 0) {
            when (power) {
                PWR_SLOW -> {
                    fill.color = 0x330066FF
                    c.drawRect(0f, 0f, cw, chh, fill)
                }
                PWR_RUSH -> {
                    fill.color = 0x22FF7A45
                    c.drawRect(0f, 0f, cw, chh, fill)
                    // speed lines
                    stroke.color = 0xCCFFFFFF.toInt()
                    stroke.strokeWidth = 2f * dp
                    val t = (now / 1000.0).toFloat()
                    for (i in 0 until 12) {
                        val a = (i * 30f + t * 90f) * 0.0174533f
                        val r0 = min(cw, chh) * (0.35f + 0.05f * sin(t * 9f + i))
                        val r1 = r0 + min(cw, chh) * 0.18f
                        c.drawLine(cx + cos(a) * r0, cy + sin(a) * r0, cx + cos(a) * r1, cy + sin(a) * r1, stroke)
                    }
                }
                PWR_SHIELD -> {
                    // no bubble: the icon + timer under the YOU track shows it
                }
                PWR_AUTO -> {
                    fill.color = 0x2238FF9A
                    c.drawRect(0f, 0f, cw, chh, fill)
                }
            }
        }

        if (overPending) {
            val k = ((now - (overAt - 1100.0)) / 1100.0).coerceIn(0.0, 1.0).toFloat()
            fill.color = Color.argb((120 * k).toInt(), 255, 30, 70)
            c.drawRect(0f, 0f, cw, chh, fill)
            txt.textAlign = Paint.Align.CENTER
            txt.textSize = (40f + 30f * k) * sp
            txt.color = Color.argb((255 * (0.4f + 0.6f * k)).toInt(), 255, 255, 255)
            c.drawText("OUT OF HEARTS", cx, chh * 0.46f, txt)
        }

        // red vignette when you get hit
        if (hitFlash > 0.01f) {
            fill.color = Color.argb((hitFlash * 120f).toInt(), 255, 30, 70)
            c.drawRect(0f, 0f, cw, chh, fill)
        }

        if (phase != PHASE_CALIB && phase != PHASE_SCAN) drawHud(c)

        if (phase == PHASE_CALIB) drawCalib(c)
        if (phase == PHASE_SCAN) drawScan(c)
        if (phase == PHASE_COUNT) drawCountdown(c)
        if (phase == PHASE_PAUSE) drawPause(c)
        if (now < msgUntil) drawMsg(c)
        if (now < introUntil) drawIntro(c)
        drawFade(c)
    }

    // flat dark background + a soft moving glow (no gradient on menu screens)
    // ---- v2 UI kit ---------------------------------------------------------

    private val UI_BG = 0xFF070C16.toInt()
    private val UI_TEXT = 0xFFF5F8FF.toInt()
    private val UI_MUTED = 0xFF8C99B8.toInt()
    private val UI_DIM = 0xFF5C6987.toInt()
    private val UI_GOLD = 0xFFFFD23F.toInt()
    private val UI_TEAL = 0xFF5EEAD4.toInt()

    // ---- styles (game look) -------------------------------------------------

    private val STYLE_NAMES = arrayOf("NEON NIGHT", "LAVA", "FROST", "NEBULA")
    private val STYLE_SUBS = arrayOf(
        "teal neon, navy corridor, red brick",
        "orange neon, molten wall, embers",
        "ice blue neon, pale blue wall, snow",
        "violet neon, purple wall, stars"
    )
    private val STYLE_NEON = intArrayOf(0xFF5EEAD4.toInt(), 0xFFFF7A45.toInt(), 0xFF9BE8FF.toInt(), 0xFFA78BFA.toInt())
    private val STYLE_BRICK = intArrayOf(0xFFF2486E.toInt(), 0xFFF2603A.toInt(), 0xFF7FC0DE.toInt(), 0xFF8A4FD0.toInt())
    private val STYLE_PREV_A = intArrayOf(0xFF16304F.toInt(), 0xFF3A1A10.toInt(), 0xFF1E3A4E.toInt(), 0xFF251A4E.toInt())
    private val STYLE_PREV_B = intArrayOf(0xFF08121F.toInt(), 0xFF120A08.toInt(), 0xFF0A1620.toInt(), 0xFF0C0820.toInt())
    private val STYLE_CORR_HUE = floatArrayOf(0f, -140f, 30f, 70f)
    private val STYLE_WALL_HUE = floatArrayOf(0f, 35f, 190f, -80f)
    private val STYLE_CORR_TINT = arrayOf(
        floatArrayOf(1f, 1f, 1f),
        floatArrayOf(1.10f, 0.90f, 0.75f),
        floatArrayOf(0.88f, 1.02f, 1.12f),
        floatArrayOf(1.02f, 0.90f, 1.15f)
    )
    private val STYLE_WALL_TINT = arrayOf(
        floatArrayOf(1f, 1f, 1f),
        floatArrayOf(1.06f, 0.94f, 0.86f),
        floatArrayOf(0.90f, 1.00f, 1.08f),
        floatArrayOf(1.04f, 0.90f, 1.12f)
    )
    private val STYLE_CLEAR = arrayOf(
        floatArrayOf(0.004f, 0.018f, 0.014f),
        floatArrayOf(0.022f, 0.010f, 0.006f),
        floatArrayOf(0.006f, 0.016f, 0.024f),
        floatArrayOf(0.014f, 0.008f, 0.028f)
    )
    private var styleIndex = prefs.getInt("style", 0).coerceIn(0, 3)

    private fun styleNeon(): Int = STYLE_NEON[styleIndex.coerceIn(0, STYLE_NEON.size - 1)]

    private fun applyStyle() {
        val i = styleIndex.coerceIn(0, STYLE_NAMES.size - 1)
        scene3D?.setStyle(STYLE_CORR_HUE[i], STYLE_WALL_HUE[i], STYLE_CORR_TINT[i], STYLE_WALL_TINT[i], STYLE_CLEAR[i])
        // 2D fallback: drop the cached textures so they reload with the new hue
        corrTexTried = false
        corrFloorTex = null
        corrWallTex = null
        wallTexTried = false
        wallTexBmp = null
        ringThemeKey = -1
    }

    /** deep navy menu background with a soft glow at the top */
    private fun uiBg(c: Canvas) {
        fill.shader = null
        fill.color = UI_BG
        c.drawRect(0f, 0f, cw, chh, fill)
        fill.shader = RadialGradient(cx, -chh * 0.04f, chh * 0.55f, 0x33234C8C, 0x00000000, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, cw, chh, fill)
        fill.shader = null
    }

    // flat dark background + soft glow (all menu screens)
    private fun screenBg(c: Canvas) {
        uiBg(c)
    }

    /** glass card: soft gradient fill + thin light edge */
    private fun glassCard(c: Canvas, r: RectF, rad: Float) {
        fill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0x1EFFFFFF, 0x08FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = 0x24FFFFFF
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(r, rad, rad, stroke)
    }

    /** gold call-to-action button with a gloss line */
    private fun goldBtn(c: Canvas, r: RectF, rad: Float) {
        fill.shader = LinearGradient(r.left, r.top, r.left, r.bottom, 0xFFFFE680.toInt(), 0xFFF0A400.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, fill)
        fill.shader = null
        rect.set(r.left + 6f * dp, r.top + 3f * dp, r.right - 6f * dp, r.top + r.height() * 0.44f)
        fill.color = 0x40FFFFFF
        c.drawRoundRect(rect, rad * 0.6f, rad * 0.6f, fill)
    }

    /** small dark pill used by the HUD; returns its width */
    private fun hudPill(c: Canvas, x: Float, y: Float, text: String, col: Int = 0xFFDCE6FA.toInt()): Float {
        txt.textAlign = Paint.Align.LEFT
        txt.textSize = 10.5f * sp
        val w = txt.measureText(text) + 26f * dp
        val h = 30f * dp
        rect.set(x, y, x + w, y + h)
        fill.shader = null
        fill.color = 0xB3060B16.toInt()
        c.drawRoundRect(rect, 11f * dp, 11f * dp, fill)
        stroke.shader = null
        stroke.color = 0x2EFFFFFF
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(rect, 11f * dp, 11f * dp, stroke)
        txt.color = col
        c.drawText(text, x + 13f * dp, y + h * 0.64f, txt)
        return w
    }

    /** settings toggle switch */
    private fun toggleSwitch(c: Canvas, right: Float, cy: Float, on: Boolean) {
        val w = 44f * dp
        val h = 26f * dp
        rect.set(right - w, cy - h / 2f, right, cy + h / 2f)
        if (on) {
            fill.shader = LinearGradient(right - w, cy - h / 2f, right - w, cy + h / 2f, 0xFFFFD94F.toInt(), 0xFFF0A400.toInt(), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, h / 2f, h / 2f, fill)
            fill.shader = null
        } else {
            fill.shader = null
            fill.color = 0x1AFFFFFF
            c.drawRoundRect(rect, h / 2f, h / 2f, fill)
        }
        fill.color = if (on) 0xFFFFF8E0.toInt() else 0xFFE6ECFA.toInt()
        c.drawCircle(if (on) right - h / 2f else right - w + h / 2f, cy, 10f * dp, fill)
    }

    /** shrink a font size so the text fits maxW */
    private fun fitTextSize(text: String, size: Float, maxW: Float): Float {
        txt.textSize = size * sp
        val w = txt.measureText(text)
        return if (w > maxW && w > 0f) size * maxW / w else size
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

    private fun drawStar(c: Canvas, cx0: Float, cy0: Float, r: Float, col: Int, filled: Boolean) {
        starPath(cx0, cy0, r)
        if (filled) {
            fill.color = col
            c.drawPath(path, fill)
        } else {
            stroke.color = col
            stroke.strokeWidth = 2f * dp
            c.drawPath(path, stroke)
        }
    }

    // little heart for the hit counter
    private fun drawHeart(c: Canvas, cx0: Float, cy0: Float, r: Float, col: Int) {
        fill.color = col
        c.drawCircle(cx0 - r * 0.42f, cy0 - r * 0.2f, r * 0.52f, fill)
        c.drawCircle(cx0 + r * 0.42f, cy0 - r * 0.2f, r * 0.52f, fill)
        path.reset()
        path.moveTo(cx0 - r * 0.9f, cy0 + r * 0.05f)
        path.lineTo(cx0, cy0 + r)
        path.lineTo(cx0 + r * 0.9f, cy0 + r * 0.05f)
        path.close()
        c.drawPath(path, fill)
    }

    // trophy for the winning board
    private fun drawTrophy(c: Canvas, cx0: Float, cy0: Float, r: Float, col: Int) {
        fill.color = col
        path.reset()
        path.moveTo(cx0 - r * 0.62f, cy0 - r * 0.75f)
        path.lineTo(cx0 + r * 0.62f, cy0 - r * 0.75f)
        path.lineTo(cx0 + r * 0.45f, cy0 + r * 0.05f)
        path.lineTo(cx0, cy0 + r * 0.35f)
        path.lineTo(cx0 - r * 0.45f, cy0 + r * 0.05f)
        path.close()
        c.drawPath(path, fill)
        c.drawRect(cx0 - r * 0.12f, cy0 + r * 0.3f, cx0 + r * 0.12f, cy0 + r * 0.62f, fill)
        c.drawRoundRect(cx0 - r * 0.45f, cy0 + r * 0.6f, cx0 + r * 0.45f, cy0 + r * 0.82f, r * 0.1f, r * 0.1f, fill)
        // handles
        stroke.color = col
        stroke.strokeWidth = r * 0.16f
        c.drawArc(cx0 - r * 1.05f, cy0 - r * 0.62f, cx0 - r * 0.5f, cy0 - r * 0.02f, 90f, 180f, false, stroke)
        c.drawArc(cx0 + r * 0.5f, cy0 - r * 0.62f, cx0 + r * 1.05f, cy0 - r * 0.02f, -90f, 180f, false, stroke)
    }

    private fun drawSplash(c: Canvas) {
        // navy corridor, a brick wall coming closer, logo + loading bar
        if (splashStart == 0.0) splashStart = now
        val p = ((now - splashStart) / 3000.0).coerceIn(0.0, 1.0).toFloat()

        fill.shader = null
        fill.color = 0xFF05080F.toInt()
        c.drawRect(0f, 0f, cw, chh, fill)

        val vx = cx
        val vy = chh * 0.42f
        val fw = cw * 0.18f
        val fh = chh * 0.09f
        val fl = vx - fw / 2f
        val fr = vx + fw / 2f
        val ft = vy - fh / 2f
        val fb = vy + fh / 2f

        // ceiling
        path.reset(); path.moveTo(0f, 0f); path.lineTo(fl, ft); path.lineTo(fr, ft); path.lineTo(cw, 0f); path.close()
        fill.shader = LinearGradient(0f, 0f, 0f, ft, 0xFF070C16.toInt(), 0xFF12233D.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        // floor
        path.reset(); path.moveTo(0f, chh); path.lineTo(fl, fb); path.lineTo(fr, fb); path.lineTo(cw, chh); path.close()
        fill.shader = LinearGradient(0f, chh, 0f, fb, 0xFF070C16.toInt(), 0xFF1C355C.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        // side walls
        path.reset(); path.moveTo(0f, 0f); path.lineTo(fl, ft); path.lineTo(fl, fb); path.lineTo(0f, chh); path.close()
        fill.shader = LinearGradient(0f, 0f, fl, 0f, 0xFF070C16.toInt(), 0xFF172A4C.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        path.reset(); path.moveTo(cw, 0f); path.lineTo(fr, ft); path.lineTo(fr, fb); path.lineTo(cw, chh); path.close()
        fill.shader = LinearGradient(cw, 0f, fr, 0f, 0xFF070C16.toInt(), 0xFF172A4C.toInt(), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null

        // far opening glow
        fill.shader = LinearGradient(0f, ft, 0f, fb, 0x8C78D2FF.toInt(), 0x59305A9E, Shader.TileMode.CLAMP)
        c.drawRect(fl, ft, fr, fb, fill)
        fill.shader = null

        // depth rings
        stroke.shader = null
        stroke.strokeWidth = 1.2f * dp
        for (k in 1..4) {
            val f = k / 5f
            val xl = fl + (0f - fl) * f
            val xr = fr + (cw - fr) * f
            val yt = ft + (0f - ft) * f
            val yb = fb + (chh - fb) * f
            stroke.color = Color.argb(40 - k * 6, 94, 234, 212)
            rect.set(xl, yt, xr, yb)
            c.drawRect(rect, stroke)
        }

        // neon edges
        stroke.color = 0xFF8FF6E6.toInt()
        stroke.strokeWidth = 2f * dp
        c.drawLine(0f, 0f, fl, ft, stroke)
        c.drawLine(cw, 0f, fr, ft, stroke)
        c.drawLine(0f, chh, fl, fb, stroke)
        c.drawLine(cw, chh, fr, fb, stroke)

        // the brick wall coming closer
        val s = 0.16f + 0.84f * p * p
        val wallW = fw + (cw * 0.86f - fw) * p * p
        val wallH = fh + (chh * 0.46f - fh) * p * p
        val wl = vx - wallW / 2f
        val wr = vx + wallW / 2f
        val wt = vy - wallH / 2f
        val wb = vy + wallH / 2f

        fill.shader = LinearGradient(wl, wt, wr, wb, 0xFFFF7C9C.toInt(), 0xFFB01E45.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(wl, wt, wr, wb, fill)
        fill.shader = null

        // bricks
        stroke.color = 0x57000014
        stroke.strokeWidth = max(1f, 1.4f * dp * s)
        val rows = 8
        val rowH = wallH / rows
        for (r in 1 until rows) c.drawLine(wl, wt + rowH * r, wr, wt + rowH * r, stroke)
        val cols = 4
        for (r in 0 until rows) {
            val off = if (r % 2 == 0) 0f else wallW / cols / 2f
            var x = wl + off
            while (x < wr) {
                c.drawLine(x, wt + rowH * r, x, wt + rowH * (r + 1), stroke)
                x += wallW / cols
            }
        }

        // the gap (right third) with a light rim
        val dl = wl + wallW * 0.66f
        fill.color = 0xFF0A1120.toInt()
        c.drawRect(dl, wt, wr, wb, fill)
        stroke.color = 0xFFFFBBD0.toInt()
        stroke.strokeWidth = 2f * dp
        c.drawRect(dl, wt, wr, wb, stroke)

        // logo mark
        val mk = 64f * dp
        val mx = cx - mk / 2f
        val my = chh * 0.19f
        rect.set(mx, my, mx + mk, my + mk)
        fill.color = 0xFF14203A.toInt()
        c.drawRoundRect(rect, 18f * dp, 18f * dp, fill)
        stroke.color = 0x29FFFFFF
        stroke.strokeWidth = 1.2f * dp
        c.drawRoundRect(rect, 18f * dp, 18f * dp, stroke)
        stroke.color = UI_GOLD
        stroke.strokeWidth = 4.5f * dp
        stroke.strokeCap = Paint.Cap.ROUND
        rect.set(mx + 20f * dp, my + 16f * dp, mx + mk - 20f * dp, my + 46f * dp)
        c.drawArc(rect, 180f, 180f, false, stroke)
        c.drawLine(mx + 20f * dp, my + 31f * dp, mx + 20f * dp, my + mk - 16f * dp, stroke)
        c.drawLine(mx + mk - 20f * dp, my + 31f * dp, mx + mk - 20f * dp, my + mk - 16f * dp, stroke)
        stroke.strokeCap = Paint.Cap.BUTT

        // title
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 38f * sp
        txt.color = Color.WHITE
        c.drawText("DODGE", cx, chh * 0.42f, txt)
        txt.textSize = 44f * sp
        txt.color = UI_GOLD
        c.drawText("THE WALLS", cx, chh * 0.42f + 46f * sp, txt)
        txt.textSize = 10f * sp
        txt.color = 0xFF93A6C6.toInt()
        c.drawText("LEAN  \u00B7  DODGE  \u00B7  SURVIVE", cx, chh * 0.42f + 78f * sp, txt)

        // loading bar
        val bw = cw * 0.72f
        val bx = cx - bw / 2f
        val by = chh - 84f * dp
        fill.color = 0x1AFFFFFF
        rect.set(bx, by, bx + bw, by + 4f * dp)
        c.drawRoundRect(rect, 4f * dp, 4f * dp, fill)
        fill.shader = LinearGradient(bx, by, bx + bw, by, UI_TEAL, UI_GOLD, Shader.TileMode.CLAMP)
        rect.set(bx, by, bx + bw * p, by + 4f * dp)
        c.drawRoundRect(rect, 4f * dp, 4f * dp, fill)
        fill.shader = null
        txt.textSize = 9.5f * sp
        txt.color = UI_DIM
        c.drawText("LOADING " + (p * 100).toInt() + "%", cx, by + 26f * dp, txt)
        c.drawText("by TW", cx, chh - 26f * dp, txt)

        if (p >= 1f) setPhase(PHASE_HOME)
    }

    private fun drawWithSlide(c: Canvas, block: () -> Unit) {
        val e = min(1f, screenAnim * 4.5f)
        val ee = 1f - (1f - e) * (1f - e) * (1f - e)
        c.save()
        c.translate(0f, (1f - ee) * 30f * dp)
        block()
        c.restore()
    }

    private fun drawFade(c: Canvas) {
        if (fadeIn > 0.01f) {
            fill.shader = null
            fill.color = Color.argb((fadeIn * 255f).toInt().coerceIn(0, 255), 2, 12, 8)
            c.drawRect(0f, 0f, cw, chh, fill)
        }
    }

    // ---- textured perspective corridor (custom 3D look) ----------------------

    private var corrFloorTex: android.graphics.Bitmap? = null
    private var corrWallTex: android.graphics.Bitmap? = null
    private var corrTexTried = false
    private val meshPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val MW = 10
    private val MH = 14
    private val meshVerts = FloatArray((MW + 1) * (MH + 1) * 2)
    private val meshColors = IntArray((MW + 1) * (MH + 1))

    private fun loadCorrTex() {
        if (corrTexTried) return
        corrTexTried = true
        try {
            corrFloorTex = styleBitmap(android.graphics.BitmapFactory.decodeStream(context.assets.open("tex/corridor_floor.png")), styleHue())
            corrWallTex = styleBitmap(android.graphics.BitmapFactory.decodeStream(context.assets.open("tex/corridor_wall.png")), styleHue())
        } catch (e: Exception) { }
    }

    /** which: 0 floor, 1 ceiling, 2 left wall, 3 right wall */
    private fun drawTexSurface(c: Canvas, bmp: android.graphics.Bitmap, which: Int) {
        val zNear = 0.45f
        val zFar = 26f
        var k = 0
        for (j in 0..MH) {
            val v = j / MH.toFloat()
            val z = zNear + (zFar - zNear) * v * v
            val shade = (1f - 0.86f * v).coerceIn(0.12f, 1f)
            val g = (shade * 255f).toInt()
            val col = Color.argb(255, g, g, g)
            for (i in 0..MW) {
                val u = i / MW.toFloat()
                val sx: Float
                val sy: Float
                when (which) {
                    0 -> { sx = px(-W + u * 2f * W, z); sy = py(H, z) }
                    1 -> { sx = px(-W + u * 2f * W, z); sy = py(-H, z) }
                    2 -> { sx = px(-W, z); sy = py(-H + u * 2f * H, z) }
                    else -> { sx = px(W, z); sy = py(-H + u * 2f * H, z) }
                }
                meshVerts[k * 2] = sx
                meshVerts[k * 2 + 1] = sy
                meshColors[k] = col
                k++
            }
        }
        c.drawBitmapMesh(bmp, MW, MH, meshVerts, 0, meshColors, 0, meshPaint)
    }

    private fun drawCorridor(c: Canvas) {
        val nz = 0.4f
        val fz = 60f
        val th = ringTheme()
        val r = th[0]; val g2 = th[1]; val b = th[2]

        // textured 3D surfaces (floor, ceiling, both walls) - perspective mapped
        loadCorrTex()
        val ft = if (captureMode) null else corrFloorTex
        val wt = if (captureMode) null else corrWallTex
        if (ft != null && wt != null) {
            drawTexSurface(c, ft, 0)
            drawTexSurface(c, ft, 1)
            drawTexSurface(c, wt, 2)
            drawTexSurface(c, wt, 3)
        } else {
            // fallback: flat gradient
            fill.shader = floorShader
            path.reset()
            path.moveTo(px(-W, nz), py(H, nz)); path.lineTo(px(-W, fz), py(H, fz))
            path.lineTo(px(W, fz), py(H, fz)); path.lineTo(px(W, nz), py(H, nz)); path.close()
            c.drawPath(path, fill)

            fill.shader = ceilShader
            path.reset()
            path.moveTo(px(-W, nz), py(-H, nz)); path.lineTo(px(-W, fz), py(-H, fz))
            path.lineTo(px(W, fz), py(-H, fz)); path.lineTo(px(W, nz), py(-H, nz)); path.close()
            c.drawPath(path, fill)

            fill.shader = null
            fill.color = Color.rgb(r / 7, g2 / 7, b / 7)
            for (s in intArrayOf(-1, 1)) {
                path.reset()
                path.moveTo(px(s * W, nz), py(-H, nz)); path.lineTo(px(s * W, fz), py(-H, fz))
                path.lineTo(px(s * W, fz), py(H, fz)); path.lineTo(px(s * W, nz), py(H, nz)); path.close()
                c.drawPath(path, fill)
            }
        }

        // panel seams scrolling past with camZ (floor, ceiling, both walls)
        stroke.color = Color.rgb(r, g2, b)
        stroke.alpha = 60
        stroke.strokeWidth = max(1f, cw / 520f)
        val first = ceil(camZ / RING_STEP) * RING_STEP
        var wz = first
        while (wz < camZ + 30f) {
            val z = wz - camZ
            if (z >= 0.4f) {
                c.drawLine(px(-W, z), py(H, z), px(W, z), py(H, z), stroke)
                c.drawLine(px(-W, z), py(-H, z), px(W, z), py(-H, z), stroke)
                c.drawLine(px(-W, z), py(-H, z), px(-W, z), py(H, z), stroke)
                c.drawLine(px(W, z), py(-H, z), px(W, z), py(H, z), stroke)
            }
            wz += RING_STEP
        }

        // long seams: floor/ceiling columns + wall rows (3 panels high, like the video)
        for (i in 0..3) {
            val x = -W + i * CW3
            c.drawLine(px(x, 0.4f), py(H, 0.4f), px(x, 30f), py(H, 30f), stroke)
            c.drawLine(px(x, 0.4f), py(-H, 0.4f), px(x, 30f), py(-H, 30f), stroke)
        }
        val wy1 = -H * 0.33f
        val wy2 = H * 0.33f
        c.drawLine(px(-W, 0.4f), py(wy1, 0.4f), px(-W, 30f), py(wy1, 30f), stroke)
        c.drawLine(px(-W, 0.4f), py(wy2, 0.4f), px(-W, 30f), py(wy2, 30f), stroke)
        c.drawLine(px(W, 0.4f), py(wy1, 0.4f), px(W, 30f), py(wy1, 30f), stroke)
        c.drawLine(px(W, 0.4f), py(wy2, 0.4f), px(W, 30f), py(wy2, 30f), stroke)

        // ceiling light strips (a small bright bar at every ring)
        fill.color = 0xFFD8FFE8.toInt()
        fill.alpha = 150
        wz = first
        while (wz < camZ + 24f) {
            val z = wz - camZ
            if (z >= 0.6f) {
                c.drawRect(px(-0.16f, z), py(-H, z), px(0.16f, z), py(-H + 0.05f, z), fill)
            }
            wz += RING_STEP
        }
        fill.alpha = 255

        // bright neon corner lines with a soft glow
        stroke.color = Color.rgb(r, g2, b)
        val base = max(1.6f, cw / 260f)
        for (pass in 0..2) {
            stroke.alpha = when (pass) { 0 -> 26; 1 -> 60; else -> 215 }
            stroke.strokeWidth = when (pass) { 0 -> base * 5f; 1 -> base * 2.5f; else -> base }
            for (cx0 in intArrayOf(-1, 1)) for (cy0 in intArrayOf(-1, 1)) {
                c.drawLine(px(cx0 * W, 0.4f), py(cy0 * H, 0.4f), px(cx0 * W, 40f), py(cy0 * H, 40f), stroke)
            }
        }
        stroke.alpha = 255

        // room tint: har challenge ka apna rang (normal me halka green)
        if (curLevel() != 0) {
            fill.shader = null
            fill.color = Color.argb(24, r, g2, b)
            c.drawRect(0f, 0f, cw, chh, fill)
        }
    }

    private fun drawRing(c: Canvas, d: Float) {
        val th = ringTheme()
        val boost = 1f + min(streak, 25) * 0.02f
        val alpha = max(0.06f, min(1f, (1.35f - d / 16f) * boost))
        stroke.color = Color.rgb(th[0], th[1], th[2])
        stroke.alpha = (alpha * 255).toInt()
        stroke.strokeWidth = max(1.2f, 9f / d)
        rect.set(px(-W, d), py(-H, d), px(W, d), py(H, d))
        c.drawRect(rect, stroke)
        stroke.alpha = 255
    }

    // outline of the open region of a dual wall (top jump band + one floor gap), drawn as one shape
    private fun drawDualOutline(c: Canvas, w: Wall, d: Float, good: Boolean, lw: Float) {
        val jy1 = -H + 2f * CH3
        path.reset()
        path.moveTo(px(-W, d), py(-H, d))
        path.lineTo(px(W, d), py(-H, d))
        when (w.altGap) {
            GAP_LEFT -> {
                val ax1 = -W + CW3
                path.lineTo(px(W, d), py(jy1, d))
                path.lineTo(px(ax1, d), py(jy1, d))
                path.lineTo(px(ax1, d), py(H, d))
                path.lineTo(px(-W, d), py(H, d))
            }
            GAP_RIGHT -> {
                val ax0 = W - CW3
                path.lineTo(px(W, d), py(H, d))
                path.lineTo(px(ax0, d), py(H, d))
                path.lineTo(px(ax0, d), py(jy1, d))
                path.lineTo(px(-W, d), py(jy1, d))
            }
            else -> {
                val ax0 = -CW3 / 2f
                val ax1 = CW3 / 2f
                path.lineTo(px(W, d), py(jy1, d))
                path.lineTo(px(ax1, d), py(jy1, d))
                path.lineTo(px(ax1, d), py(H, d))
                path.lineTo(px(ax0, d), py(H, d))
                path.lineTo(px(ax0, d), py(jy1, d))
                path.lineTo(px(-W, d), py(jy1, d))
            }
        }
        path.close()
        stroke.color = if (good) 0xFF38FF9A.toInt() else 0xFFFFD23F.toInt()
        stroke.alpha = if (good) 110 else 90
        stroke.strokeWidth = lw * 2.4f
        c.drawPath(path, stroke)
        stroke.alpha = 255
        stroke.strokeWidth = lw
        c.drawPath(path, stroke)
    }

    private var wallTexBmp: android.graphics.Bitmap? = null
    private var wallTexTried = false
    private val texPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val texRect = RectF()

    private fun wallTex(): android.graphics.Bitmap? {
        if (!wallTexTried) {
            wallTexTried = true
            try {
                wallTexBmp = styleBitmap(android.graphics.BitmapFactory.decodeStream(context.assets.open("tex/wall_tile.png")), styleWallHue())
            } catch (e: Exception) { wallTexBmp = null }
        }
        return wallTexBmp
    }

    private fun drawTile(c: Canvas, x0: Float, x1: Float, y0: Float, y1: Float, d: Float, hit: Boolean, good: Boolean) {
        var x = px(x0, d)
        var y = py(y0, d)
        var w = px(x1, d) - x
        var h = py(y1, d) - y
        if (w < 0.5f || h < 0.5f) return

        val inset = min(w, h) * 0.03f
        x += inset; y += inset; w -= inset * 2; h -= inset * 2

        c.save()
        path.reset(); path.addRect(x, y, x + w, y + h, Path.Direction.CW)
        c.clipPath(path)

        val tex = wallTex()
        if (tex != null) {
            // 3D asset (wall panel tile) ka texture
            texRect.set(x, y, x + w, y + h)
            c.drawBitmap(tex, null, texRect, texPaint)
            // theme ke hisaab se halka dim
            fill.shader = null
            fill.color = styleColor(if (hit) 0xB35c0a1c.toInt() else 0x55301018.toInt(), styleWallHue())
            c.drawRect(x, y, x + w, y + h, fill)
        } else {
            fill.shader = null
            fill.color = styleColor(if (hit) 0xFF5c0a1c.toInt() else 0xFF8d0f2e.toInt(), styleWallHue())
            c.drawRect(x, y, x + w, y + h, fill)

            // diagonal stripes
            stroke.color = styleColor(if (hit) 0x40ff5a78 else 0x6bff6e96, styleWallHue())
            stroke.strokeWidth = max(2f, h / 22f)
            val step = max(8f, h / 11f)
            var i = x - h
            while (i < x + w + h) {
                c.drawLine(i, y + h, i + h, y, stroke)
                i += step
            }
        }
        c.restore()

        // rounded outline: green when the player is lined up correctly
        stroke.color = when {
            hit -> 0xFFFF3D6E.toInt()
            good -> 0xFF38FF9A.toInt()
            else -> 0xD9FFEBF5.toInt()
        }
        stroke.strokeWidth = max(1.2f, min(w, h) / 40f) * (if (good) 1.5f else 1f)
        rect.set(x, y, x + w, y + h)
        c.drawRoundRect(rect, min(w, h) * 0.1f, min(w, h) * 0.1f, stroke)
        stroke.alpha = 255
    }

    private fun drawWall(c: Canvas, w: Wall, d: Float) {
        // 3D mode me sirf sabse najdeek wale wall ka gap frame (peeche wale walls ke outlines nahi)
        if (scene3DActive && w !== nearestWall) return
        val g = gapRectNow(w)
        val g2: FloatArray? = if (w.gap == GAP_DUAL) gapRect(w.altGap) else null
        val good = (w === nearestWall) && !w.resolved && passes(w)

        if (!scene3DActive) {
            for (rr in 0..2) {
                for (cc in 0..2) {
                    val x0 = -W + cc * CW3
                    val x1 = x0 + CW3
                    val y0 = -H + rr * CH3
                    val y1 = y0 + CH3
                    val tcx = (x0 + x1) / 2f
                    val tcy = (y0 + y1) / 2f
                    if (inRect(g, tcx, tcy)) continue
                    if (g2 != null && inRect(g2, tcx, tcy)) continue
                    drawTile(c, x0, x1, y0, y1, d, w.hit, good)
                }
            }
        }

        val gx0 = px(g[0], d); val gy0 = py(g[2], d)
        val gx1 = px(g[1], d); val gy1 = py(g[3], d)
        val lw = max(2f, 22f / d)
        val movedFor = if (w.movedAt > 0.0) now - w.movedAt else 1e9
        val movedHot = movedFor < GAP_MOVE_MS

        if (movedHot) {
            val pulse = 0.5f + 0.5f * sin((movedFor / 70.0)).toFloat()
            stroke.color = 0xFFA0F5FF.toInt()
            stroke.alpha = ((0.35f + 0.45f * pulse) * 255).toInt()
            stroke.strokeWidth = lw * (2.2f + 2.2f * pulse)
            c.drawRect(gx0, gy0, gx1, gy1, stroke)
            stroke.color = 0xFFEAFFFF.toInt()
            stroke.alpha = 255
            stroke.strokeWidth = lw * 0.8f
            c.drawRect(gx0, gy0, gx1, gy1, stroke)

            if (movedFor < GAP_BURST_MS) {
                val bcx = (gx0 + gx1) / 2f
                val bcy = (gy0 + gy1) / 2f
                val bw = (gx1 - gx0) / 2f
                val bh = (gy1 - gy0) / 2f
                for (k in 0..2) {
                    val u = (movedFor / GAP_BURST_MS).toFloat() - k * 0.16f
                    if (u <= 0f || u >= 1f) continue
                    val f = 1f + u * 0.85f
                    stroke.color = 0xFFBEFAFF.toInt()
                    stroke.alpha = ((1f - u) * 190).toInt()
                    stroke.strokeWidth = lw * (1.6f - u)
                    c.drawRect(bcx - bw * f, bcy - bh * f, bcx + bw * f, bcy + bh * f, stroke)
                }
                val seed = w.index * 97
                val dist = (movedFor / GAP_BURST_MS).toFloat()
                fill.color = 0xFFDCFFFF.toInt()
                fill.alpha = ((1f - dist) * 215).toInt()
                for (sp2 in 0..9) {
                    val ang = Math.toRadians(((seed + sp2 * 37) % 360).toDouble())
                    val sx = bcx + Math.cos(ang).toFloat() * bw * (1f + dist * 1.6f)
                    val sy = bcy + Math.sin(ang).toFloat() * bh * (1f + dist * 1.6f)
                    c.drawCircle(sx, sy, max(1.5f, lw * (1.3f - dist)), fill)
                }
                fill.alpha = 255
            }
        } else if (g2 == null) {
            val frame = if (good) 0xFF38FF9A.toInt() else 0xFFFFD23F.toInt()
            stroke.color = frame
            stroke.alpha = if (good) 110 else 90
            stroke.strokeWidth = lw * 2.4f
            c.drawRect(gx0, gy0, gx1, gy1, stroke)
            stroke.alpha = 255
            stroke.strokeWidth = lw
            c.drawRect(gx0, gy0, gx1, gy1, stroke)
        }

        // dual wall: dono gaps ka ek hi (union) outline - koi extra line nahi
        if (g2 != null) {
            drawDualOutline(c, w, d, good, lw)
        }

        // outer frame
        stroke.color = 0x8CFF78A0.toInt()
        stroke.alpha = 140
        stroke.strokeWidth = max(1f, 8f / d)
        c.drawRect(px(-W, d), py(-H, d), px(W, d), py(H, d), stroke)
        stroke.alpha = 255
    
        // power-up icon inside the gap
        if (w.power >= 0) {
            val gx = (g[0] + g[1]) / 2f
            val gy = (g[2] + g[3]) / 2f
            val sx = px(gx, d)
            val sy = py(gy, d)
            val rad = 0.24f * pz(d)
            if (rad > 6f * dp) {
                val pulse = 1f + 0.08f * sin(now / 140.0).toFloat()
                drawIcon(c, powerIconName(w.power), sx, sy, rad * 2.4f * pulse)
            }
        }
}

    // ---- HUD ---------------------------------------------------------------

    private fun label(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.CENTER) {
        txt.textSize = size * sp
        txt.color = color
        txt.textAlign = align
        c.drawText(text, x, y, txt)
    }

    private fun drawHud(c: Canvas) {
        val top = 26f * dp
        val pct = (dodged + hits).toFloat() / max(1, totalWalls)

        val barY = top + 42f * dp
        val dotY = barY + 20f * dp
        val youY = dotY + 22f * dp

        // player-only HUD (hidden in the clean video capture)
        if (!cleanCapture) {
            // pause button (top-right)
            if (phase == PHASE_PLAY) {
                pauseBtn.set(cw - 58f * dp, top, cw - 16f * dp, top + 42f * dp)
                glassCard(c, pauseBtn, 14f * dp)
                drawIcon(c, "icons/pause.gif", pauseBtn.centerX(), pauseBtn.centerY(), 26f * dp)
            }

            // left pills
            if (endless) {
                hudPill(c, 16f * dp, top, "WALL " + (dodged + hits + 1))
                if (score != cScoreVal) { cScoreVal = score; cScoreTxt = "SCORE $score" }
                label(c, cScoreTxt, 16f * dp, top + 58f * dp, 12f, UI_GOLD, Paint.Align.LEFT)
                for (i in 0 until 10) {
                    val hx = cw - 16f * dp - i * 13f * dp
                    drawHeart(c, hx, top + 58f * dp, 5.5f * dp, if (i < hearts) 0xFFFF4D7D.toInt() else 0x33FFFFFF)
                }
            } else {
                val wv = min(dodged + hits + 1, totalWalls) * 1000 + totalWalls
                if (wv != cWallVal) { cWallVal = wv; cWallTxt = min(dodged + hits + 1, totalWalls).toString() + " / " + totalWalls }
                val w1 = hudPill(c, 16f * dp, top, "WALL " + cWallTxt)
                val hitTxt = if (maxHits > 0) "HITS $hits / $maxHits" else "HITS $hits"
                hudPill(c, 16f * dp + w1 + 8f * dp, top, hitTxt, 0xFFFF9CB5.toInt())
            }

            // progress bar
            fill.shader = null
            fill.color = 0x24FFFFFF
            rect.set(16f * dp, barY, cw - 16f * dp, barY + 5f * dp)
            c.drawRoundRect(rect, 3f * dp, 3f * dp, fill)
            fill.shader = LinearGradient(16f * dp, barY, cw - 16f * dp, barY, styleNeon(), UI_GOLD, Shader.TileMode.CLAMP)
            rect.set(16f * dp, barY, 16f * dp + (cw - 32f * dp) * pct, barY + 5f * dp)
            c.drawRoundRect(rect, 3f * dp, 3f * dp, fill)
            fill.shader = null

            // dots: walls of the current section (clean row, max 30 dots)
            if (!endless) {
                val secKind = curLevel()
                var from = 1
                var to = totalWalls
                for (i in 1..totalWalls) {
                    if (kindOf(i) == secKind) { from = i; break }
                }
                for (i in totalWalls downTo 1) {
                    if (kindOf(i) == secKind) { to = i; break }
                }
                val n = to - from + 1
                if (n in 1..30) {
                    val gapDot = min(12f * dp, (cw - 40f * dp) / n)
                    val totalW = n * gapDot
                    var dx = cx - totalW / 2f + gapDot / 2f
                    for (i in from..to) {
                        val done = i <= dodged + hits
                        fill.color = if (done) UI_GOLD else 0x33FFFFFF
                        c.drawCircle(dx, dotY, if (done) 3.6f * dp else 3f * dp, fill)
                        dx += gapDot
                    }
                }
            }
        }

        // YOU track + target dot


        val trackW = cw * 0.44f
        val trackX = cx - trackW / 2f
        if (!cleanCapture) {
            fill.color = 0x24FFFFFF
            rect.set(trackX, youY - 5f * dp, trackX + trackW, youY + 5f * dp)
            c.drawRoundRect(rect, 5f * dp, 5f * dp, fill)
        }

        if (!cleanCapture && targetShown >= 0) {
            val tx = when (targetShown) {
                GAP_LEFT -> trackX + trackW * 0.04f
                GAP_RIGHT -> trackX + trackW * 0.96f
                else -> cx
            }
            fill.color = 0xFF38FF9A.toInt()
            c.drawCircle(tx, youY, 7f * dp, fill)
        }

        if (!cleanCapture) {
            val dir = if (reverseNow) -sideways else sideways
            val youX = cx + (dir / LEAN_TH).coerceIn(-1f, 1f) * (trackW / 2f)
            fill.color = styleNeon()
            c.drawCircle(youX, youY, 9f * dp, fill)

            label(c, "YOU", trackX - 22f * dp, youY + 4f * dp, 10f, 0xFF7FE7C8.toInt())
            label(c, "JUMP", trackX + trackW + 26f * dp, youY + 4f * dp, 10f, if (up) 0xFF8EF7C4.toInt() else 0x40FFFFFF)
        }

        // section header (small, persistent)
        if (levelShown >= 0) {
            val nm = if (endless) (if (levelShown == 0) "ENDLESS" else SECTION_SUBS[levelShown])
                     else (if (levelShown == 0) "LEVEL " + (levelIndex + 1) else SECTION_SUBS[levelShown])
            label(c, nm, cx, youY + 34f * dp, 13f, 0xFFFFFFFF.toInt())
            if (levelShown != 0) label(c, SECTION_SUBS[levelShown], cx, youY + 56f * dp, 21f, styleColor(THEME_HEAD[levelShown], styleHue()))
        }

        // cue: big arrow + hint + timing bar
        if (hintShown >= 0 && phase == PHASE_PLAY) {
            val nw = nearestWall
            val nd = if (nw != null) nw.worldZ - camZ else 99f
            val p = ((14f - nd) / (14f - HIT_Z)).coerceIn(0f, 1f)
            // invert walls: gap waisa hi hai, par lean ulta karna hai
            val shown = if (reverseShown) {
                when (hintShown) {
                    GAP_LEFT -> GAP_RIGHT
                    GAP_RIGHT -> GAP_LEFT
                    else -> hintShown
                }
            } else hintShown
            val hintCol = when (shown) {
                GAP_CENTER -> 0xFFCFE9FF.toInt()
                GAP_JUMP -> 0xFF8EF7C4.toInt()
                else -> 0xFFFFD23F.toInt()
            }
            val hy = chh * 0.86f
            txt.textAlign = Paint.Align.CENTER
            txt.textSize = 34f * sp
            txt.color = hintCol
            c.drawText(HINT_TEXT[shown], cx + 18f * dp, hy, txt)
            txt.textSize = 46f * sp
            c.drawText(HINT_ARROW[shown], cx - 105f * dp, hy, txt)
            if (nw != null && nw.gap == GAP_DUAL) {
                txt.textSize = 15f * sp
                txt.color = 0xFF8EF7C4.toInt()
                c.drawText("or JUMP", cx, hy - 34f * dp, txt)
            }

            val bw = cw * 0.58f
            val by = hy + 14f * dp
            fill.color = 0x29FFFFFF
            rect.set(cx - bw / 2f, by, cx + bw / 2f, by + 6f * dp)
            c.drawRoundRect(rect, 3f * dp, 3f * dp, fill)
            fill.color = if (p > 0.72f) 0xFFFF5D7A.toInt() else hintCol
            rect.set(cx - bw / 2f, by, cx - bw / 2f + bw * p, by + 6f * dp)
            c.drawRoundRect(rect, 3f * dp, 3f * dp, fill)
        }

        if (!cleanCapture) {
            if (!faceSeen && phase == PHASE_PLAY) {
                label(c, "Show your face to the camera", cx, chh * 0.66f, 15f, 0xFFFFD23F.toInt())
            } else if (faceSeen && faceW < 0.11f && phase == PHASE_PLAY) {
                label(c, "Move closer to the camera", cx, chh * 0.66f, 15f, 0xFFFFD23F.toInt())
            }

            // face status dot (bottom-left, clear of the counters)
            fill.color = if (faceSeen) 0xFF38FF9A.toInt() else 0xFFFF4D7D.toInt()
            c.drawCircle(22f * dp, chh - 28f * dp, 4.5f * dp, fill)
            label(c, if (faceSeen) "FACE" else "NO FACE", 32f * dp, chh - 24f * dp, 10f,
                if (faceSeen) 0xFF38FF9A.toInt() else 0xFFFF4D7D.toInt(), Paint.Align.LEFT)
        }

        // active power-up: icon + remaining time, centred just below the YOU track
        if (!cleanCapture && endless && power >= 0 && phase == PHASE_PLAY) {
            val blink = powerTimeLeft <= 3f && ((now / 180).toInt() % 2 == 0)
            if (!blink) {
                val py = youY + 92f * dp
                val col = PWR_COLORS[power]
                drawIcon(c, powerIconName(power), cx - 44f * dp, py, 42f * dp)
                label(c, PWR_NAMES[power], cx + 4f * dp, py - 2f * dp, 14f, col)
                label(c, ceil(powerTimeLeft).toInt().toString() + "s", cx + 4f * dp, py + 16f * dp, 13f, col)
            }
        }

        // endless: chhota liquid power meter (50 clean walls = full -> double tap)
        if (!cleanCapture && endless && phase == PHASE_PLAY && power < 0) {
            val mx = 16f * dp
            val mw = 22f * dp
            val mh = 96f * dp
            val my = chh * 0.30f
            fill.color = 0x33FFFFFF
            rect.set(mx, my, mx + mw, my + mh)
            c.drawRoundRect(rect, mw / 2f, mw / 2f, fill)
            val hitWin = now < hitWindowUntil
            val lvl = my + mh * (1f - powerMeter.coerceIn(0f, 1f))
            if (powerMeter > 0.01f) {
                c.save()
                path.reset()
                path.addRoundRect(rect, mw / 2f, mw / 2f, Path.Direction.CW)
                c.clipPath(path)
                fill.color = when {
                    hitWin -> 0xFF8A93A8.toInt()          // 1 hit ke baad gray
                    powerMeter >= 1f -> 0xFFFFD23F.toInt()
                    else -> 0xFF3DD6F5.toInt()
                }
                val wave = sin(now / 180.0).toFloat() * 2.5f * dp
                path.reset()
                path.moveTo(mx, lvl + wave)
                path.quadTo(mx + mw / 2f, lvl - wave, mx + mw, lvl + wave)
                path.lineTo(mx + mw, my + mh)
                path.lineTo(mx, my + mh)
                path.close()
                c.drawPath(path, fill)
                c.restore()
            }
            label(c, "POWER", mx + mw / 2f, my + mh + 14f * dp, 9f, 0xFF9DC3B3.toInt())
            if (hitWin) {
                // ulta time: kitna bacha hai (10 s se countdown)
                val left = ceil((hitWindowUntil - now) / 1000.0).toInt().coerceAtLeast(0)
                label(c, left.toString() + "s", mx + mw + 8f * dp, my + mh - 4f * dp, 13f, 0xFF8A93A8.toInt(), Paint.Align.LEFT)
                label(c, "1 HIT", mx + mw + 8f * dp, my + mh - 22f * dp, 10f, 0xFF8A93A8.toInt(), Paint.Align.LEFT)
            }
            if (powerMeter >= 1f) {
                val blink = ((now / 400).toInt() % 2 == 0)
                label(c, "DOUBLE TAP", mx + mw + 8f * dp, my + mh - 4f * dp, 12f,
                    if (blink) 0xFFFFD23F.toInt() else 0x99FFD23F.toInt(), Paint.Align.LEFT)
            }
        }

        // REC dot while recording (bottom-left, next to the face indicator)
        if (recOn && phase == PHASE_PLAY && !cleanCapture) {
            val blink = ((now / 500).toInt() % 2 == 0)
            fill.color = if (blink) 0xFFFF3D5A.toInt() else 0x55FF3D5A
            c.drawCircle(22f * dp, chh - 54f * dp, 5f * dp, fill)
            label(c, "REC", 32f * dp, chh - 50f * dp, 10f, 0xFFFF7A95.toInt(), Paint.Align.LEFT)
        }

        // streak chip (left, below the pause button)
        if (!cleanCapture && streak >= 3 && phase == PHASE_PLAY) {
            if (streak != cStreakVal) { cStreakVal = streak; cStreakTxt = "STREAK $streak" }
            label(c, cStreakTxt, 16f * dp, if (endless) 100f * dp else 78f * dp, 13f, 0xFFFFD23F.toInt(), Paint.Align.LEFT)
        }

        // reverse tag
        if (reverseShown) {
            label(c, "INVERT!  controls flipped", cx, chh * 0.70f, 15f, 0xFFFF5D7A.toInt())
        }
    }

    private fun drawIntro(c: Canvas) {
        val a = ((introUntil - now) / 400.0).coerceIn(0.0, 1.0).toFloat()
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 22f * sp
        txt.color = Color.argb((a * 255).toInt(), 255, 255, 255)
        c.drawText("DODGE WITH YOUR", cx, chh * 0.22f, txt)
        txt.textSize = 44f * sp
        txt.color = Color.argb((a * 255).toInt(), 255, 210, 63)
        c.drawText("REAL HEAD", cx, chh * 0.22f + 46f * sp, txt)
    }

    private fun drawMsg(c: Canvas) {
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 44f * sp
        txt.color = 0xFFEAFFFF.toInt()
        c.drawText(msgText, cx, chh * 0.5f, txt)
    }

    private fun drawCalib(c: Canvas) {
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 20f * sp
        txt.color = Color.WHITE
        if (cameraDenied) {
            txt.textSize = 22f * sp
            txt.color = 0xFFFF7A95.toInt()
            c.drawText("CAMERA PERMISSION REQUIRED", cx, chh * 0.42f, txt)
            txt.textSize = 14f * sp
            txt.color = 0xFFB8D6C8.toInt()
            c.drawText("Allow camera in Settings", cx, chh * 0.42f + 30f * sp, txt)
        } else if (faceSeen) {
            val left = ceil((CALIB_MS - (now - calibStart)) / 1000.0).toInt().coerceAtLeast(1)
            txt.textSize = 64f * sp
            c.drawText(left.toString(), cx, chh * 0.46f, txt)
            txt.textSize = 18f * sp
            c.drawText("Look straight at the camera...", cx, chh * 0.46f + 34f * sp, txt)
        } else {
            c.drawText("Look straight at the camera...", cx, chh * 0.46f, txt)
        }

        // back button (top-left)
        drawTopBack(c, calibBackBtn)
    }

    private fun drawScan(c: Canvas) {
        fill.color = 0xFF070C1C.toInt()
        c.drawRect(0f, 0f, cw, chh, fill)

        // soft glow behind the frame
        fill.color = 0x225EEAD4
        c.drawCircle(cx, chh * 0.30f, cw * 0.62f, fill)

        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 26f * sp
        txt.color = Color.WHITE
        c.drawText("FACE SCAN", cx, chh * 0.035f + 22f * sp, txt)
        txt.textSize = 12f * sp
        txt.color = 0xFF9DC3B3.toInt()
        c.drawText("keep your face inside the frame", cx, chh * 0.035f + 46f * sp, txt)

        // frame around the big camera preview (190dp x 16:9, screen ke bilkul center me)
        val pw = 190f * dp
        val ph = pw * 16f / 9f
        val ptop = chh / 2f - ph / 2f
        val fr = RectF(cx - pw / 2f - 10f * dp, ptop - 10f * dp, cx + pw / 2f + 10f * dp, ptop + ph + 10f * dp)
        stroke.color = 0x555EEAD4
        stroke.strokeWidth = 12f * dp
        c.drawRoundRect(fr, 30f * dp, 30f * dp, stroke)
        stroke.color = 0xFF5EEAD4.toInt()
        stroke.strokeWidth = 3f * dp
        c.drawRoundRect(fr, 30f * dp, 30f * dp, stroke)

        // corner brackets
        stroke.color = 0xFFFFD23F.toInt()
        stroke.strokeWidth = 5f * dp
        val bl = 26f * dp
        c.drawLine(fr.left, fr.top + bl, fr.left, fr.top, stroke)
        c.drawLine(fr.left, fr.top, fr.left + bl, fr.top, stroke)
        c.drawLine(fr.right, fr.top + bl, fr.right, fr.top, stroke)
        c.drawLine(fr.right, fr.top, fr.right - bl, fr.top, stroke)
        c.drawLine(fr.left, fr.bottom - bl, fr.left, fr.bottom, stroke)
        c.drawLine(fr.left, fr.bottom, fr.left + bl, fr.bottom, stroke)
        c.drawLine(fr.right, fr.bottom - bl, fr.right, fr.bottom, stroke)
        c.drawLine(fr.right, fr.bottom, fr.right - bl, fr.bottom, stroke)

        val by = fr.bottom + 22f * dp

        if (cameraDenied) {
            txt.textSize = 20f * sp
            txt.color = 0xFFFF7A95.toInt()
            c.drawText("CAMERA PERMISSION REQUIRED", cx, by + 20f * dp, txt)
            txt.textSize = 14f * sp
            txt.color = 0xFFB8D6C8.toInt()
            c.drawText("Allow camera in Settings", cx, by + 50f * dp, txt)
            drawTopBack(c, calibBackBtn)
            return
        }
        if (!faceSeen) {
            txt.textSize = 20f * sp
            txt.color = 0xFFFFD23F.toInt()
            c.drawText("Look at the camera", cx, by + 20f * dp, txt)
            drawTopBack(c, calibBackBtn)
            return
        }

        val stepText = when (scanStep) { 0 -> "LEAN LEFT"; 1 -> "LEAN RIGHT"; else -> "LOOK UP" }
        val arrow = when (scanStep) { 0 -> "\u2190"; 1 -> "\u2192"; else -> "\u2191" }
        txt.textSize = 30f * sp
        txt.color = 0xFFFFD23F.toInt()
        c.drawText(arrow + "  " + stepText, cx, by + 32f * dp, txt)
        txt.textSize = 12f * sp
        txt.color = 0xFF9DC3B3.toInt()
        c.drawText("hold it for a moment", cx, by + 54f * dp, txt)

        // progress bar (0-100%) + step dots
        val prog = ((scanStep + (if (scanStep == 0 && scanGotLeft) 1f else 0f)) / 3f).coerceIn(0f, 1f)
        val barW = cw * 0.56f
        val barY = by + 74f * dp
        fill.color = 0x33FFFFFF
        rect.set(cx - barW / 2f, barY, cx + barW / 2f, barY + 10f * dp)
        c.drawRoundRect(rect, 5f * dp, 5f * dp, fill)
        fill.color = 0xFF5EEAD4.toInt()
        rect.set(cx - barW / 2f, barY, cx - barW / 2f + barW * prog, barY + 10f * dp)
        c.drawRoundRect(rect, 5f * dp, 5f * dp, fill)
        txt.textSize = 11f * sp
        txt.color = 0xFF9DC3B3.toInt()
        c.drawText((prog * 100).toInt().toString() + "%", cx, barY + 26f * dp, txt)

        for (i in 0..2) {
            val dx = cx - 34f * dp + i * 34f * dp
            val done = (i == 0 && (scanGotLeft || scanStep > 0)) ||
                (i == 1 && (scanGotRight || scanStep > 1)) ||
                (i == 2 && scanGotUp)
            fill.color = when {
                done -> 0xFF5EEAD4.toInt()
                i == scanStep -> 0xFFFFD23F.toInt()
                else -> 0x33FFFFFF
            }
            c.drawCircle(dx, barY + 46f * dp, 6f * dp, fill)
        }

        txt.textSize = 10f * sp
        txt.color = 0xFF7FA596.toInt()
        c.drawText("auto-detects your lean and jump range", cx, barY + 68f * dp, txt)

        drawTopBack(c, calibBackBtn)
    }

    private fun drawCountdown(c: Canvas) {
        val left = ceil(COUNTDOWN_S - (now - countdownAt) / 1000.0).toInt()
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 72f * sp
        txt.color = Color.WHITE
        c.drawText(left.toString(), cx, chh * 0.5f, txt)
    }

    private val playBtn = RectF()
    private val howBtn = RectF()
    private val soundBtn = RectF()
    private val backBtn = RectF()
    private val pauseBtn = RectF()
    private val resumeBtn = RectF()
    private val restartBtn = RectF()
    private val homeBtn = RectF()
    private val againBtn = RectF()
    private val settingsBtn = RectF()
    private val levelsCard = RectF()
    private val levelsHomeBtn = RectF()
    private val dataBtn = RectF()
    private val recBtn = RectF()
    private val micBtn = RectF()
    private val videoBtn = RectF()
    private val fullBtn = RectF()
    private val clearBtn = RectF()
    private val powersBtn = RectF()
    private val powerCardBtn = arrayOf(RectF(), RectF(), RectF(), RectF(), RectF())
    private val styleHomeBtn = RectF()
    private val styleCardBtn = arrayOf(RectF(), RectF(), RectF(), RectF())
    private val win30Btn = RectF()
    private val win60Btn = RectF()
    private val saveVideoBtn = RectF()
    private val confirmYes = RectF()
    private val confirmNo = RectF()
    private val exportBtn = RectF()
    private val saveBtn = RectF()
    private val shareBtn = RectF()
    private var shareOpen = false
    private val soonCard = RectF()
    private val nextBtn = RectF()
    private val levelsBtn = RectF()
    private val volBar = RectF()
    private val volBar2 = RectF()
    private val calibBackBtn = RectF()
    private val recalBtn = RectF()
    private val sensLow = RectF()
    private val sensMed = RectF()
    private val sensHigh = RectF()
    private val vibBtn = RectF()
    private val endRunBtn = RectF()
    private val liveCamBtn = RectF()
    private val soundBtn2 = RectF()
    private val settingsBackBtn = RectF()

    fun isLiveCamOn(): Boolean = liveCam

    fun isPreviewVisible(): Boolean =
        liveCam && (phase == PHASE_CALIB || phase == PHASE_SCAN || phase == PHASE_COUNT || phase == PHASE_PLAY || phase == PHASE_PAUSE)

    private fun toggleLiveCam() {
        liveCam = !liveCam
        prefs.edit().putBoolean("livecam", liveCam).apply()
        onLiveCam?.invoke(isPreviewVisible())
    }

    private fun setPhase(p: Int) {
        val old = phase
        if (p != PHASE_OVER) shareOpen = false
        phase = p
        fadeIn = 1f
        screenAnim = 0f
        onLiveCam?.invoke(isPreviewVisible())
        // power-up sound: pause / face scan / countdown me ruke, sirf play me chale
        if (p == PHASE_PAUSE || p == PHASE_SCAN || p == PHASE_COUNT) sfx.pausePower()
        else if (p == PHASE_PLAY && (old == PHASE_PAUSE || old == PHASE_SCAN || old == PHASE_COUNT)) sfx.resumePower()
        if (p == PHASE_COUNT) { cdSx = 0f; cdSy = 0f; cdNose = 0f; cdFaceH = 0f; cdFaceW = 0f; cdN = 0 }
        if (p == PHASE_SCAN) onScanMode?.invoke(true)
        else if (old == PHASE_SCAN) onScanMode?.invoke(false)
        if (recOn) {
            if (p == PHASE_PAUSE) sfx.tapSuspend()
            else if (old == PHASE_PAUSE) sfx.tapResume()
            if (p == PHASE_HOME || p == PHASE_LEVELS || p == PHASE_MODE) { recorder?.cancel(); sfx.tapStop() }
        }
        // music: menu screens -> calm loop, gameplay -> game loop
        if (p == PHASE_HOME || p == PHASE_MODE || p == PHASE_LEVELS || p == PHASE_HOWTO || p == PHASE_SETTINGS || p == PHASE_SOON || p == PHASE_STYLE) {
            sfx.startMusic(0)
        } else if (p == PHASE_CALIB || p == PHASE_SCAN || p == PHASE_COUNT || p == PHASE_PLAY) {
            sfx.startMusic(1)
        } else if (p == PHASE_OVER) {
            sfx.startMusic(0)
        }
    }

    private fun toggleSound() {
        soundOn = !soundOn
        sfx.enabled = soundOn
        prefs.edit().putBoolean("sound", soundOn).apply()
        if (!soundOn) sfx.stopMusic() else sfx.startMusic(sfx.musicKind)
    }

    private fun startRun() {
        sfx.start()
        sfx.startMusic()
        beginScan(0)
        onStart?.invoke()
    }

    private fun currentLevelIndex(): Int {
        for (i in 0 until LEVEL_COUNT) if (!prefs.getBoolean("lvl_done_" + i, false)) return i
        return LEVEL_COUNT - 1
    }

    private fun drawHome(c: Canvas) {
        uiBg(c)

        // brand
        label(c, "DODGE THE", 20f * dp, 46f * dp, 9.5f, UI_MUTED, Paint.Align.LEFT)
        label(c, "WALLS", 20f * dp, 68f * dp, 19f, UI_GOLD, Paint.Align.LEFT)

        // settings (top-right)
        settingsBtn.set(cw - 62f * dp, 26f * dp, cw - 20f * dp, 68f * dp)
        glassCard(c, settingsBtn, 14f * dp)
        drawIcon(c, "icons/settings.gif", settingsBtn.centerX(), settingsBtn.centerY(), 30f * dp)

        // current level card
        val cur = currentLevelIndex()
        val cardTop = chh * 0.22f
        val cardH = 118f * dp
        rect.set(20f * dp, cardTop, cw - 20f * dp, cardTop + cardH)
        glassCard(c, rect, 24f * dp)

        fill.color = UI_GOLD
        c.drawCircle(24f * dp, cardTop - 22f * dp, 2.5f * dp, fill)
        label(c, "CURRENT LEVEL", 34f * dp, cardTop - 17f * dp, 10f, UI_MUTED, Paint.Align.LEFT)

        label(c, "LEVEL", 40f * dp, cardTop + 32f * dp, 9.5f, UI_MUTED, Paint.Align.LEFT)
        txt.textAlign = Paint.Align.LEFT
        txt.textSize = 54f * sp
        txt.color = UI_GOLD
        c.drawText((cur + 1).toString(), 40f * dp, cardTop + 84f * dp, txt)
        label(c, "of " + LEVEL_COUNT, 40f * dp, cardTop + 104f * dp, 10.5f, UI_DIM, Paint.Align.LEFT)

        // stars of the current level (right side of the card)
        val curStars = prefs.getInt("lvl_stars_" + cur, 0)
        val sx = cw - 40f * dp
        for (k in 0 until 3) {
            drawStar(c, sx - (2 - k) * 22f * dp, cardTop + 50f * dp, 8f * dp, if (k < curStars) UI_GOLD else 0x33FFFFFF, k < curStars)
        }
        label(c, curStars.toString() + " of 3 stars", cw - 40f * dp, cardTop + 82f * dp, 10.5f, UI_DIM, Paint.Align.RIGHT)

        // PLAY
        val playTop = cardTop + cardH + 16f * dp
        playBtn.set(20f * dp, playTop, cw - 20f * dp, playTop + 62f * dp)
        goldBtn(c, playBtn, 20f * dp)
        label(c, "PLAY", cx + 12f * dp, playBtn.centerY() + 7f * sp, 19f, 0xFF1B1200.toInt())
        path.reset()
        path.moveTo(cx - 38f * dp, playBtn.centerY() - 8f * dp)
        path.lineTo(cx - 38f * dp, playBtn.centerY() + 8f * dp)
        path.lineTo(cx - 25f * dp, playBtn.centerY())
        path.close()
        fill.color = 0xFF1B1200.toInt()
        c.drawPath(path, fill)

        // three tiles: LEVELS | POWERS | TUTORIAL
        val gap = 10f * dp
        val tileW = (cw - 40f * dp - gap * 2f) / 3f
        val tileTop = playBtn.bottom + 12f * dp
        val tileH = 84f * dp
        val names = arrayOf("LEVELS", "POWERS", "TUTORIAL")
        val icons = arrayOf("icons/levels.gif", powerIconName(powerChoice), "icons/help.gif")
        val btns = arrayOf(levelsHomeBtn, powersBtn, howBtn)
        for (i in 0..2) {
            val r = btns[i]
            r.set(20f * dp + i * (tileW + gap), tileTop, 20f * dp + i * (tileW + gap) + tileW, tileTop + tileH)
            glassCard(c, r, 20f * dp)
            drawIcon(c, icons[i], r.centerX(), r.top + 32f * dp, 28f * dp)
            label(c, names[i], r.centerX(), r.bottom - 16f * dp, 9.5f, UI_MUTED)
        }

        // STYLE card (pick the look of the corridor and the wall)
        val styleTop = tileTop + tileH + 12f * dp
        styleHomeBtn.set(20f * dp, styleTop, cw - 20f * dp, styleTop + 64f * dp)
        fill.shader = LinearGradient(styleHomeBtn.left, styleHomeBtn.top, styleHomeBtn.right, styleHomeBtn.bottom, 0x2E5EEAD4, 0xC00E1628.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(styleHomeBtn, 20f * dp, 20f * dp, fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = 0x575EEAD4
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(styleHomeBtn, 20f * dp, 20f * dp, stroke)

        rect.set(styleHomeBtn.left + 14f * dp, styleHomeBtn.centerY() - 17f * dp, styleHomeBtn.left + 48f * dp, styleHomeBtn.centerY() + 17f * dp)
        fill.color = 0x295EEAD4
        c.drawRoundRect(rect, 12f * dp, 12f * dp, fill)
        for (k in 0 until 4) {
            fill.color = STYLE_NEON[k]
            c.drawCircle(rect.left + 10f * dp + (k % 2) * 9f * dp, rect.top + 11f * dp + (k / 2) * 10f * dp, 3f * dp, fill)
        }

        label(c, "STYLE", styleHomeBtn.left + 58f * dp, styleHomeBtn.centerY() - 6f * dp, 9f, UI_MUTED, Paint.Align.LEFT)
        label(c, STYLE_NAMES[styleIndex.coerceIn(0, STYLE_NAMES.size - 1)], styleHomeBtn.left + 58f * dp, styleHomeBtn.centerY() + 12f * dp, 14f, 0xFFEAF6FF.toInt(), Paint.Align.LEFT)

        for (k in 0 until 4) {
            val dx = styleHomeBtn.right - 44f * dp - (3 - k) * 18f * dp
            fill.color = STYLE_NEON[k]
            c.drawCircle(dx, styleHomeBtn.centerY(), if (k == styleIndex) 6f * dp else 4.5f * dp, fill)
        }
        label(c, "\u203A", styleHomeBtn.right - 12f * dp, styleHomeBtn.centerY() + 6f * sp, 20f, UI_DIM, Paint.Align.RIGHT)

        // endless card + tip
        val bestTop = chh - 108f * dp
        rect.set(20f * dp, bestTop, cw - 20f * dp, bestTop + 46f * dp)
        glassCard(c, rect, 16f * dp)
        label(c, "ENDLESS MODE", 38f * dp, rect.centerY() + 4f * dp, 9.5f, UI_MUTED, Paint.Align.LEFT)
        label(c, if (endlessBestScore >= 0) "BEST " + endlessBestScore else "BEST --", cw - 38f * dp, rect.centerY() + 5f * dp, 16f, UI_TEAL, Paint.Align.RIGHT)
        label(c, "Lean left or right  -  lift your head to jump", cx, chh - 34f * dp, 10.5f, UI_DIM)
    }

    private val POWER_DESCS = arrayOf(
        "blocks one hit for you",
        "score x5 on every wall",
        "everything moves in slow motion",
        "plays the right gap automatically",
        "4x speed, auto-play, score x3"
    )
    private val PWR_SECS = arrayOf("lasts 30s or 1 hit", "lasts 15s", "lasts 15s", "lasts 35s", "lasts 10s")

    private fun drawPowers(c: Canvas) {
        uiBg(c)
        drawTopBack(c, backBtn)
        label(c, "POWERS", cx, 60f * dp, 15f, UI_TEXT)
        label(c, "Endless mode  -  pick one power", 20f * dp, 98f * dp, 11.5f, UI_MUTED, Paint.Align.LEFT)

        val left = 20f * dp
        val right = cw - 20f * dp
        var y = 116f * dp
        val rowH = 76f * dp
        val gap = 10f * dp
        for (i in 0..4) {
            val r = RectF(left, y, right, y + rowH)
            powerCardBtn[i].set(r)
            val sel = powerChoice == i
            if (sel) {
                fill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0x8C30509E.toInt(), 0xCC0E182C.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(r, 20f * dp, 20f * dp, fill)
                fill.shader = null
                stroke.shader = null
                stroke.color = 0x8CFFD23F.toInt()
                stroke.strokeWidth = 1.6f * dp
                c.drawRoundRect(r, 20f * dp, 20f * dp, stroke)
            } else {
                glassCard(c, r, 20f * dp)
            }

            // icon tile
            rect.set(r.left + 14f * dp, r.centerY() - 23f * dp, r.left + 60f * dp, r.centerY() + 23f * dp)
            fill.shader = null
            fill.color = Color.argb(48, Color.red(PWR_COLORS[i]), Color.green(PWR_COLORS[i]), Color.blue(PWR_COLORS[i]))
            c.drawRoundRect(rect, 15f * dp, 15f * dp, fill)
            drawIcon(c, powerIconName(i), rect.centerX(), rect.centerY(), 30f * dp)

            label(c, PWR_NAMES[i], r.left + 74f * dp, r.centerY() - 10f * dp, 13f, UI_TEXT, Paint.Align.LEFT)
            label(c, POWER_DESCS[i], r.left + 74f * dp, r.centerY() + 8f * dp,
                fitTextSize(POWER_DESCS[i], 11f, r.right - 44f * dp - (r.left + 74f * dp)), UI_MUTED, Paint.Align.LEFT)
            label(c, PWR_SECS[i], r.left + 74f * dp, r.centerY() + 25f * dp, 10f, UI_DIM, Paint.Align.LEFT)

            // check circle
            val ccx = r.right - 30f * dp
            val ccy = r.centerY()
            fill.shader = null
            if (sel) {
                fill.color = UI_GOLD
                c.drawCircle(ccx, ccy, 11f * dp, fill)
                stroke.color = 0xFF1B1200.toInt()
                stroke.strokeWidth = 2.2f * dp
                path.reset()
                path.moveTo(ccx - 4.5f * dp, ccy)
                path.lineTo(ccx - 1f * dp, ccy + 3.5f * dp)
                path.lineTo(ccx + 5f * dp, ccy - 4f * dp)
                c.drawPath(path, stroke)
            } else {
                stroke.color = 0x2EFFFFFF
                stroke.strokeWidth = 1.4f * dp
                c.drawCircle(ccx, ccy, 11f * dp, stroke)
            }
            y += rowH + gap
        }

        label(c, "in ENDLESS: 50 clean walls  ->  meter full  ->  double tap", cx, y + 16f * dp, 11f, UI_DIM)
    }

    private fun drawStyle(c: Canvas) {
        uiBg(c)
        drawTopBack(c, backBtn)
        label(c, "STYLE", cx, 60f * dp, 15f, UI_TEXT)
        label(c, "the look of the corridor, the neon and the wall", 20f * dp, 98f * dp, 11.5f, UI_MUTED, Paint.Align.LEFT)

        val left = 20f * dp
        val right = cw - 20f * dp
        var y = 116f * dp
        val rowH = 96f * dp
        val gap = 12f * dp
        val selIdx = styleIndex.coerceIn(0, STYLE_NAMES.size - 1)
        for (i in 0..3) {
            val r = RectF(left, y, right, y + rowH)
            styleCardBtn[i].set(r)
            val sel = i == selIdx
            if (sel) {
                fill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0x8C30509E.toInt(), 0xCC0E182C.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(r, 20f * dp, 20f * dp, fill)
                fill.shader = null
                stroke.shader = null
                stroke.color = 0x8CFFD23F.toInt()
                stroke.strokeWidth = 1.6f * dp
                c.drawRoundRect(r, 20f * dp, 20f * dp, stroke)
            } else {
                glassCard(c, r, 20f * dp)
            }

            // preview tile: corridor colour + a little wall + neon edge
            rect.set(r.left + 14f * dp, r.centerY() - 30f * dp, r.left + 78f * dp, r.centerY() + 30f * dp)
            fill.shader = LinearGradient(rect.left, rect.top, rect.right, rect.bottom, STYLE_PREV_A[i], STYLE_PREV_B[i], Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, 14f * dp, 14f * dp, fill)
            fill.shader = null
            rect.set(rect.centerX() - 13f * dp, r.centerY() - 12f * dp, rect.centerX() + 13f * dp, r.centerY() + 18f * dp)
            fill.color = STYLE_BRICK[i]
            c.drawRoundRect(rect, 5f * dp, 5f * dp, fill)
            rect.set(r.left + 14f * dp, r.centerY() - 30f * dp, r.left + 78f * dp, r.centerY() + 30f * dp)
            stroke.color = STYLE_NEON[i]
            stroke.strokeWidth = 2f * dp
            c.drawRoundRect(rect, 14f * dp, 14f * dp, stroke)

            label(c, STYLE_NAMES[i], r.left + 92f * dp, r.centerY() - 6f * dp, 13f, UI_TEXT, Paint.Align.LEFT)
            label(c, STYLE_SUBS[i], r.left + 92f * dp, r.centerY() + 12f * dp,
                fitTextSize(STYLE_SUBS[i], 10.5f, r.right - 46f * dp - (r.left + 92f * dp)), UI_MUTED, Paint.Align.LEFT)

            val ccx = r.right - 30f * dp
            val ccy = r.centerY()
            fill.shader = null
            if (sel) {
                fill.color = UI_GOLD
                c.drawCircle(ccx, ccy, 11f * dp, fill)
                stroke.color = 0xFF1B1200.toInt()
                stroke.strokeWidth = 2.2f * dp
                path.reset()
                path.moveTo(ccx - 4.5f * dp, ccy)
                path.lineTo(ccx - 1f * dp, ccy + 3.5f * dp)
                path.lineTo(ccx + 5f * dp, ccy - 4f * dp)
                c.drawPath(path, stroke)
            } else {
                stroke.color = 0x2EFFFFFF
                stroke.strokeWidth = 1.4f * dp
                c.drawCircle(ccx, ccy, 11f * dp, stroke)
            }
            y += rowH + gap
        }

        label(c, "NEON NIGHT is the default look", cx, y + 16f * dp, 11f, UI_DIM)
    }

    private fun drawVideoSettings(c: Canvas) {
        screenBg(c)

        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 28f * sp
        txt.color = Color.WHITE
        c.drawText("VIDEO", cx, 60f * dp, txt)
        txt.textSize = 13f * sp
        txt.color = 0xFF9DC3B3.toInt()
        c.drawText("record your last 30 seconds with your face", cx, 88f * dp, txt)

        val rowW = 290f * dp
        val left = cx - rowW / 2f
        val right = cx + rowW / 2f
        var y = chh * 0.19f
        val rowH = 62f * dp
        val gap = 12f * dp

        fun row2(title: String, sub: String, on: Boolean): RectF {
            val r = RectF(left, y, right, y + rowH)
            fill.color = 0x14FFFFFF
            c.drawRoundRect(r, 14f * dp, 14f * dp, fill)
            stroke.color = if (on) 0xFF5EEAD4.toInt() else 0x33FFFFFF
            stroke.strokeWidth = 1.4f * dp
            c.drawRoundRect(r, 14f * dp, 14f * dp, stroke)
            txt.textAlign = Paint.Align.LEFT
            txt.textSize = 15f * sp
            txt.color = Color.WHITE
            c.drawText(title, r.left + 18f * dp, r.centerY() - 2f * dp, txt)
            txt.textSize = 10f * sp
            txt.color = 0xFF9DC3B3.toInt()
            c.drawText(sub, r.left + 18f * dp, r.centerY() + 14f * dp, txt)
            y += rowH + gap
            return r
        }

        fun toggle(r: RectF, on: Boolean) {
            fill.color = if (on) 0xFF5EEAD4.toInt() else 0x44FFFFFF
            rect.set(r.right - 70f * dp, r.centerY() - 14f * dp, r.right - 16f * dp, r.centerY() + 14f * dp)
            c.drawRoundRect(rect, 14f * dp, 14f * dp, fill)
            fill.color = Color.WHITE
            c.drawCircle(if (on) r.right - 30f * dp else r.right - 56f * dp, r.centerY(), 11f * dp, fill)
        }

        val rRec = row2("RECORD GAMEPLAY", "saves your last 30 seconds with your face", recOn)
        recBtn.set(rRec)
        toggle(rRec, recOn)

        val rMic = row2("MIC", "mic audio in the saved video", micOn)
        micBtn.set(rMic)
        toggle(rMic, micOn)

        val rFull = row2("FULL ENDLESS", "save the whole endless run (off = last 30/60 s)", recFullEndless)
        fullBtn.set(rFull)
        toggle(rFull, recFullEndless)

        // window selector: 30 s / 60 s
        txt.textAlign = Paint.Align.LEFT
        txt.textSize = 14f * sp
        txt.color = Color.WHITE
        c.drawText("ENDLESS CLIP LENGTH", left + 4f * dp, y + 6f * dp, txt)
        val sw = (rowW - 10f * dp) / 2f
        val sy = y + 18f * dp
        val opts = intArrayOf(30, 60)
        for (i in 0..1) {
            val r = RectF(left + i * (sw + 10f * dp), sy, left + i * (sw + 10f * dp) + sw, sy + 46f * dp)
            fill.color = if (recWindow == opts[i]) 0xFF5EEAD4.toInt() else 0x14FFFFFF
            c.drawRoundRect(r, 12f * dp, 12f * dp, fill)
            txt.textAlign = Paint.Align.CENTER
            txt.textSize = 14f * sp
            txt.color = if (recWindow == opts[i]) 0xFF04211C.toInt() else Color.WHITE
            c.drawText(opts[i].toString() + " SEC", r.centerX(), r.centerY() + 5f * sp, txt)
            if (i == 0) win30Btn.set(r) else win60Btn.set(r)
        }
        y = sy + 46f * dp + 20f * dp

        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 12f * sp
        txt.color = 0xFF7FA596.toInt()
        c.drawText("levels always save the full game", cx, y + 8f * dp, txt)
        c.drawText("video saves to Movies/DodgeTheWalls", cx, y + 32f * dp, txt)
        c.drawText("nothing is uploaded anywhere", cx, y + 56f * dp, txt)

        drawTopBack(c, backBtn)
        drawRecConfirm(c)
    }

    private fun drawRecConfirm(c: Canvas) {
        if (recConfirm) {
            fill.color = 0xE6080C18.toInt()
            c.drawRect(0f, 0f, cw, chh, fill)
            rect.set(cw * 0.08f, chh * 0.30f, cw * 0.92f, chh * 0.70f)
            fill.color = 0xFF141B3C.toInt()
            c.drawRoundRect(rect, 24f * dp, 24f * dp, fill)
            stroke.color = 0xFF5EEAD4.toInt()
            stroke.strokeWidth = 1.6f * dp
            c.drawRoundRect(rect, 24f * dp, 24f * dp, stroke)

            txt.textAlign = Paint.Align.CENTER
            txt.textSize = 22f * sp
            txt.color = 0xFFFFD34D.toInt()
            c.drawText("RECORD GAMEPLAY?", cx, rect.top + 52f * dp, txt)
            txt.textSize = 14f * sp
            txt.color = 0xFFB8D6C8.toInt()
            c.drawText("Your last 30 seconds of gameplay", cx, rect.top + 96f * dp, txt)
            c.drawText("and your face will be saved on this", cx, rect.top + 120f * dp, txt)
            c.drawText("phone when you tap Save Video.", cx, rect.top + 144f * dp, txt)
            c.drawText("Nothing is uploaded anywhere.", cx, rect.top + 178f * dp, txt)

            val bw2 = (rect.width() - 60f * dp) / 2f
            confirmYes.set(rect.left + 20f * dp, rect.bottom - 62f * dp, rect.left + 20f * dp + bw2, rect.bottom - 18f * dp)
            confirmNo.set(rect.right - 20f * dp - bw2, rect.bottom - 62f * dp, rect.right - 20f * dp, rect.bottom - 18f * dp)
            fill.color = 0xFF5EEAD4.toInt()
            c.drawRoundRect(confirmYes, 14f * dp, 14f * dp, fill)
            fill.color = 0x22FFFFFF
            c.drawRoundRect(confirmNo, 14f * dp, 14f * dp, fill)
            txt.textSize = 16f * sp
            txt.color = 0xFF04211C.toInt()
            c.drawText("ALLOW", confirmYes.centerX(), confirmYes.centerY() + 6f * sp, txt)
            txt.color = Color.WHITE
            c.drawText("CANCEL", confirmNo.centerX(), confirmNo.centerY() + 6f * sp, txt)
        }
    }

    private fun drawSettings(c: Canvas) {
        uiBg(c)
        drawTopBack(c, settingsBackBtn)
        label(c, "SETTINGS", cx, 60f * dp, 15f, UI_TEXT)

        val left = 20f * dp
        val right = cw - 20f * dp
        val rowH = 52f * dp

        // ---- group 1: toggles ----
        val g1Top = 88f * dp
        val g1H = rowH * 5f
        rect.set(left, g1Top, right, g1Top + g1H)
        glassCard(c, rect, 20f * dp)

        fun toggleRow(i: Int, title: String, sub: String, on: Boolean): RectF {
            val top = g1Top + rowH * i
            val r = RectF(left + 16f * dp, top, right - 16f * dp, top + rowH)
            label(c, title, r.left, r.centerY() - 2f * dp, 12f, UI_TEXT, Paint.Align.LEFT)
            label(c, sub, r.left, r.centerY() + 13f * dp, 10f, UI_DIM, Paint.Align.LEFT)
            toggleSwitch(c, r.right, r.centerY(), on)
            if (i < 4) {
                fill.shader = null
                fill.color = 0x12FFFFFF
                c.drawRect(r.left, r.bottom - 0.5f * dp, r.right, r.bottom + 0.5f * dp, fill)
            }
            return r
        }

        val rCam = toggleRow(0, "LIVE CAM", "mini camera preview", liveCam)
        liveCamBtn.set(rCam)
        val rSnd = toggleRow(1, "SOUND", "music + effects on/off", soundOn)
        soundBtn2.set(rSnd)
        val rVib = toggleRow(2, "VIBRATE", "vibrate on hit", vibrateOn)
        vibBtn.set(rVib)
        val rData = toggleRow(3, "DATA", "save run data for tuning (max 10 MB)", dataOn)
        dataBtn.set(rData)

        val rVid = RectF(left + 16f * dp, g1Top + rowH * 4f, right - 16f * dp, g1Top + rowH * 5f)
        videoBtn.set(rVid)
        label(c, "VIDEO", rVid.left, rVid.centerY() - 2f * dp, 12f, UI_TEXT, Paint.Align.LEFT)
        label(c, "recording, mic, full video", rVid.left, rVid.centerY() + 13f * dp, 10f, UI_DIM, Paint.Align.LEFT)
        label(c, "\u203A", rVid.right - 2f * dp, rVid.centerY() + 6f * sp, 20f, UI_DIM, Paint.Align.RIGHT)

        // ---- group 2: sensitivity ----
        val g2Top = g1Top + g1H + 12f * dp
        val g2H = 92f * dp
        rect.set(left, g2Top, right, g2Top + g2H)
        glassCard(c, rect, 20f * dp)
        label(c, "SENSITIVITY", left + 16f * dp, g2Top + 24f * dp, 9.5f, UI_DIM, Paint.Align.LEFT)
        val sw = (right - left - 32f * dp - 12f * dp) / 3f
        val sy = g2Top + 36f * dp
        val sens = arrayOf("LOW", "MEDIUM", "HIGH")
        for (i in 0..2) {
            val r = RectF(left + 16f * dp + i * (sw + 6f * dp), sy, left + 16f * dp + i * (sw + 6f * dp) + sw, sy + 40f * dp)
            if (sensLevel == i) {
                fill.shader = LinearGradient(r.left, r.top, r.left, r.bottom, 0x38FFD23F, 0x14FFD23F, Shader.TileMode.CLAMP)
                c.drawRoundRect(r, 12f * dp, 12f * dp, fill)
                fill.shader = null
                stroke.color = 0x8CFFD23F.toInt()
                stroke.strokeWidth = 1.4f * dp
                c.drawRoundRect(r, 12f * dp, 12f * dp, stroke)
                label(c, sens[i], r.centerX(), r.centerY() + 4.5f * sp, 11f, UI_GOLD)
            } else {
                fill.shader = null
                fill.color = 0x0AFFFFFF
                c.drawRoundRect(r, 12f * dp, 12f * dp, fill)
                stroke.color = 0x12FFFFFF
                stroke.strokeWidth = 1f * dp
                c.drawRoundRect(r, 12f * dp, 12f * dp, stroke)
                label(c, sens[i], r.centerX(), r.centerY() + 4.5f * sp, 11f, UI_MUTED)
            }
            when (i) { 0 -> sensLow.set(r); 1 -> sensMed.set(r); else -> sensHigh.set(r) }
        }

        // ---- group 3: music + sound fx sliders ----
        val g3Top = g2Top + g2H + 12f * dp
        val g3H = 128f * dp
        rect.set(left, g3Top, right, g3Top + g3H)
        glassCard(c, rect, 20f * dp)

        fun sliderRow(i: Int, name: String, v: Float, bar: RectF) {
            val cy = g3Top + 36f * dp + i * 62f * dp
            label(c, name, left + 16f * dp, cy + 4f * sp, 11f, 0xFFC9D4EE.toInt(), Paint.Align.LEFT)
            label(c, (v * 100).toInt().toString() + "%", right - 16f * dp, cy + 4f * sp, 10.5f, UI_MUTED, Paint.Align.RIGHT)
            bar.set(left + 96f * dp, cy - 3f * dp, right - 56f * dp, cy + 3f * dp)
            fill.shader = null
            fill.color = 0x1FFFFFFF
            c.drawRoundRect(bar, 3f * dp, 3f * dp, fill)
            rect.set(bar.left, bar.top, bar.left + bar.width() * v, bar.bottom)
            fill.shader = LinearGradient(bar.left, bar.top, bar.right, bar.top, 0xFF2CC9B4.toInt(), UI_TEAL, Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, 3f * dp, 3f * dp, fill)
            fill.shader = null
            fill.color = 0xFFF2F6FF.toInt()
            c.drawCircle(bar.left + bar.width() * v, bar.centerY(), 7f * dp, fill)
        }

        sliderRow(0, "MUSIC", musicVol, volBar2)
        sliderRow(1, "SOUND FX", volume, volBar)

        // ---- export / clear data ----
        val btnTop = g3Top + g3H + 14f * dp
        val bw2 = (right - left - 10f * dp) / 2f
        exportBtn.set(left, btnTop, left + bw2, btnTop + 50f * dp)
        clearBtn.set(right - bw2, btnTop, right, btnTop + 50f * dp)

        glassCard(c, exportBtn, 16f * dp)
        label(c, "EXPORT DATA", exportBtn.centerX(), exportBtn.centerY() - 3f * dp, 12f, UI_TEXT)
        label(c, dataStats(), exportBtn.centerX(), exportBtn.centerY() + 12f * dp,
            fitTextSize(dataStats(), 9f, exportBtn.width() - 16f * dp), UI_DIM)

        fill.shader = LinearGradient(clearBtn.left, clearBtn.top, clearBtn.left, clearBtn.bottom, 0x2EFF4D7D, 0x14FF4D7D, Shader.TileMode.CLAMP)
        c.drawRoundRect(clearBtn, 16f * dp, 16f * dp, fill)
        fill.shader = null
        stroke.color = 0x6BFF4D7D
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(clearBtn, 16f * dp, 16f * dp, stroke)
        label(c, "CLEAR DATA", clearBtn.centerX(), clearBtn.centerY() + 4.5f * sp, 12f, 0xFFFF9CB5.toInt())

        drawRecConfirm(c)
        drawConfirmOverlay(c)
    }

    private fun drawHowTo(c: Canvas) {
        uiBg(c)
        drawTopBack(c, backBtn)
        label(c, "HOW TO PLAY", cx, 60f * dp, 15f, UI_TEXT)

        val cardL = 16f * dp
        val cardR = cw - 16f * dp
        val tL = cardL + 14f * dp
        val tR = cardR - 14f * dp
        val dx2 = tL + 112f * dp
        var y = 100f * dp
        val rh = 19f * dp
        val hh = 22f * dp

        fun row(l: String, d: String, col: Int = UI_TEXT) {
            label(c, l, tL, y, 12f, col, Paint.Align.LEFT)
            label(c, d, dx2, y, fitTextSize(d, 10f, tR - dx2), UI_MUTED, Paint.Align.LEFT)
            y += rh
        }

        fun section(title: String, n: Int, body: () -> Unit) {
            val top = y - 14f * dp
            val h = hh + n * rh + 12f * dp
            rect.set(cardL, top, cardR, top + h)
            glassCard(c, rect, 16f * dp)
            label(c, title, tL, y, 9.5f, UI_GOLD, Paint.Align.LEFT)
            y += hh
            body()
            y += 6f * dp
        }

        section("CONTROLS  (use your real head)", 4) {
            row("\u2190 LEAN LEFT", "lean your head left for a left gap", UI_TEAL)
            row("\u2192 LEAN RIGHT", "lean your head right for a right gap", UI_TEAL)
            row("\u2191 JUMP", "lift your head up for a jump gap", 0xFF8EF7C4.toInt())
            row("\u2022 CENTER", "stay straight for a centre gap", 0xFFCFE9FF.toInt())
        }

        section("WALLS", 4) {
            row("SUPER FAST!", "wall rushes at you - speed stays but harder", 0xFFA78BFA.toInt())
            row("GAP MOVES!", "gap jumps to a new spot just before you reach it", 0xFFA78BFA.toInt())
            row("INVERT!", "left/right are flipped for a few walls", 0xFFFF5D7A.toInt())
            row("DUAL GAP", "two gaps - any one of them works", UI_MUTED)
        }

        section("HEARTS (ENDLESS)", 2) {
            row("10 hearts", "every hit takes one heart, 0 = game over", 0xFFFF7A95.toInt())
            row("+1 heart", "every 100 walls you pass", 0xFF7FE7C8.toInt())
        }

        section("CHARGE -> POWER", 5) {
            row("50 clean walls", "the liquid bar fills, full = double tap to use", 0xFF3DD6F5.toInt())
            row("1 hit", "bar turns GRAY + 10 s countdown starts", 0xFF8A93A8.toInt())
            row("2nd hit in 10 s", "charge is lost - start filling again", 0xFFFF7A95.toInt())
            row("after 10 s", "colour returns to blue, charge is safe", 0xFF7FE7C8.toInt())
            row("bar full", "hits cannot reset it - use it any time", UI_GOLD)
        }

        section("POWERS  (pick one on home -> POWERS)", 5) {
            for (i in 0..4) {
                row(PWR_NAMES[i], POWER_DESCS[i] + "  -  " + PWR_SECS[i], UI_TEXT)
            }
        }

        val n1 = "when a power ends: 4 s slow speed + 2 s safe (no wall can hit you)"
        val n2 = "auto dodge and rush play the real gaps for you - camera control is off"
        val n3 = "score: +10% every 100 walls, streak: +10% per point (50+ = +20%)"
        label(c, n1, tL, y + 8f * dp, fitTextSize(n1, 9.5f, tR - tL), UI_DIM, Paint.Align.LEFT)
        label(c, n2, tL, y + 26f * dp, fitTextSize(n2, 9.5f, tR - tL), UI_DIM, Paint.Align.LEFT)
        label(c, n3, tL, y + 44f * dp, fitTextSize(n3, 9.5f, tR - tL), UI_DIM, Paint.Align.LEFT)
    }

    private fun drawConfirmOverlay(c: Canvas) {
        if (confirmKind == 0) return
        fill.color = 0xE6080C18.toInt()
        c.drawRect(0f, 0f, cw, chh, fill)
        rect.set(cw * 0.08f, chh * 0.34f, cw * 0.92f, chh * 0.64f)
        fill.color = 0xFF141B3C.toInt()
        c.drawRoundRect(rect, 24f * dp, 24f * dp, fill)
        stroke.color = 0xFFFFD23F.toInt()
        stroke.strokeWidth = 1.6f * dp
        c.drawRoundRect(rect, 24f * dp, 24f * dp, stroke)
        val title = when (confirmKind) {
            1 -> "RESTART LEVEL?"
            2 -> "GO HOME?"
            3 -> "CLEAR ALL DATA?"
            else -> "END RUN?"
        }
        val sub = when (confirmKind) {
            3 -> "all saved run data will be deleted"
            else -> "current run will be lost"
        }
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 22f * sp
        txt.color = 0xFFFFD23F.toInt()
        c.drawText(title, cx, rect.top + 56f * dp, txt)
        txt.textSize = 14f * sp
        txt.color = 0xFFB8D6C8.toInt()
        c.drawText(sub, cx, rect.top + 96f * dp, txt)
        val bw2 = (rect.width() - 60f * dp) / 2f
        confirmYes.set(rect.left + 20f * dp, rect.bottom - 62f * dp, rect.left + 20f * dp + bw2, rect.bottom - 18f * dp)
        confirmNo.set(rect.right - 20f * dp - bw2, rect.bottom - 62f * dp, rect.right - 20f * dp, rect.bottom - 18f * dp)
        fill.color = 0xFFFFD23F.toInt()
        c.drawRoundRect(confirmYes, 14f * dp, 14f * dp, fill)
        fill.color = 0x22FFFFFF
        c.drawRoundRect(confirmNo, 14f * dp, 14f * dp, fill)
        txt.textSize = 16f * sp
        txt.color = 0xFF04211C.toInt()
        c.drawText("YES", confirmYes.centerX(), confirmYes.centerY() + 6f * sp, txt)
        txt.color = Color.WHITE
        c.drawText("CANCEL", confirmNo.centerX(), confirmNo.centerY() + 6f * sp, txt)
    }

    private fun drawPause(c: Canvas) {
        fill.shader = null
        fill.color = 0xCC04070D.toInt()
        c.drawRect(0f, 0f, cw, chh, fill)

        val cardW = min(cw - 40f * dp, 330f * dp)
        val left = cx - cardW / 2f
        val right = cx + cardW / 2f
        val cardTop = chh * 0.24f
        val cardH = 364f * dp
        rect.set(left, cardTop, right, cardTop + cardH)
        fill.shader = LinearGradient(left, cardTop, right, cardTop + cardH, 0xEE1A2640.toInt(), 0xF20A101E.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, 28f * dp, 28f * dp, fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = 0x29FFFFFF
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(rect, 28f * dp, 28f * dp, stroke)

        label(c, if (endless) "ENDLESS" else "LEVEL " + (levelIndex + 1), cx, cardTop + 34f * dp, 10f, UI_MUTED)
        label(c, if (breakMode) "TAKE A BREAK" else "PAUSED", cx, cardTop + 74f * dp, 27f, UI_TEXT)

        if (breakMode) {
            label(c, "5 minutes of play - give your neck a rest", cx, cardTop + 98f * dp, 12f, UI_MUTED)
        } else if (autoPaused) {
            label(c, "Show your face to the camera", cx, cardTop + 98f * dp, 12f, UI_GOLD)
        }

        val bw = cardW - 44f * dp
        var by = cardTop + 118f * dp
        val bh = 56f * dp

        val waitLeft = if (breakMode) ceil((3000.0 - (now - breakAt)) / 1000.0).toInt().coerceAtLeast(0) else 0
        resumeBtn.set(cx - bw / 2f, by, cx + bw / 2f, by + bh)
        if (waitLeft > 0) {
            fill.color = 0x22FFFFFF
            c.drawRoundRect(resumeBtn, 18f * dp, 18f * dp, fill)
            label(c, "CONTINUE  $waitLeft", cx, resumeBtn.centerY() + 6f * sp, 17f, 0x99FFFFFF.toInt())
        } else {
            goldBtn(c, resumeBtn, 18f * dp)
            label(c, "RESUME", cx + 10f * dp, resumeBtn.centerY() + 6.5f * sp, 18f, 0xFF1B1200.toInt())
            path.reset()
            path.moveTo(cx - 46f * dp, resumeBtn.centerY() - 7f * dp)
            path.lineTo(cx - 46f * dp, resumeBtn.centerY() + 7f * dp)
            path.lineTo(cx - 34f * dp, resumeBtn.centerY())
            path.close()
            fill.color = 0xFF1B1200.toInt()
            c.drawPath(path, fill)
        }
        by += bh + 10f * dp

        recalBtn.set(cx - bw / 2f, by, cx + bw / 2f, by + 48f * dp)
        glassCard(c, recalBtn, 16f * dp)
        label(c, "RECALIBRATE", cx, recalBtn.centerY() + 5f * sp, 14f, UI_TEXT)
        by += 58f * dp

        if (endless) {
            endRunBtn.set(cx - bw / 2f, by, cx + bw / 2f, by + 48f * dp)
            fill.color = 0x2EFF4D7D
            c.drawRoundRect(endRunBtn, 16f * dp, 16f * dp, fill)
            label(c, "END RUN", cx, endRunBtn.centerY() + 5f * sp, 14f, 0xFFFF9CB5.toInt())
            by += 58f * dp
        } else {
            restartBtn.set(cx - bw / 2f, by, cx + bw / 2f, by + 48f * dp)
            glassCard(c, restartBtn, 16f * dp)
            label(c, "RESTART", cx, restartBtn.centerY() + 5f * sp, 14f, UI_TEXT)
            by += 58f * dp
        }

        homeBtn.set(cx - bw / 2f, by, cx + bw / 2f, by + 48f * dp)
        glassCard(c, homeBtn, 16f * dp)
        label(c, "HOME", cx, homeBtn.centerY() + 5f * sp, 14f, UI_TEXT)

        drawConfirmOverlay(c)
    }

    private fun drawReady(c: Canvas) {
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 24f * sp
        txt.color = Color.WHITE
        c.drawText("DODGE WITH YOUR", cx, chh * 0.34f, txt)
        txt.textSize = 46f * sp
        txt.color = 0xFFFFD23F.toInt()
        c.drawText("REAL HEAD", cx, chh * 0.34f + 48f * sp, txt)

        txt.textSize = 15f * sp
        txt.color = 0xFFB8D6C8.toInt()
        c.drawText("Lean left or right, lift your head to jump.", cx, chh * 0.56f, txt)
        c.drawText("100 walls.", cx, chh * 0.56f + 22f * sp, txt)

        txt.textSize = 22f * sp
        txt.color = 0xFF5EEAD4.toInt()
        c.drawText("TAP TO START", cx, chh * 0.78f, txt)
    }

    private fun videoBtnLabel(): String = when (videoState) {
        1 -> "SAVING..."
        2 -> "SAVED"
        3 -> "SAVE FAILED"
        else -> "SAVE VIDEO"
    }

    private fun drawSaveVideoButton(c: Canvas, y: Float) {
        if (!recOn) return
        saveVideoBtn.set(cx - 120f * dp, y, cx + 120f * dp, y + 42f * dp)
        fill.color = 0x22FFFFFF
        c.drawRoundRect(saveVideoBtn, 12f * dp, 12f * dp, fill)
        stroke.color = if (videoState == 2) 0xFF5EEAD4.toInt() else 0xFFFFD34D.toInt()
        stroke.strokeWidth = 1.4f * dp
        c.drawRoundRect(saveVideoBtn, 12f * dp, 12f * dp, stroke)
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 14f * sp
        txt.color = if (videoState == 2) 0xFF5EEAD4.toInt() else 0xFFFFD34D.toInt()
        c.drawText(videoBtnLabel(), cx, saveVideoBtn.centerY() + 5f * sp, txt)
    }

    private fun drawShareCard(c: Canvas) {
        fill.shader = null
        fill.color = 0xFFFFD23F.toInt()
        c.drawRect(0f, 0f, cw, chh, fill)

        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 22f * sp
        txt.color = 0xFF0E1630.toInt()
        c.drawText("MY SCORE", cx, chh * 0.075f, txt)

        txt.textSize = 60f * sp
        c.drawText(score.toString(), cx, chh * 0.16f, txt)

        val pw = cw * 0.74f
        val ph = chh * 0.34f
        photoBox.set(cx - pw / 2f, chh * 0.205f, cx + pw / 2f, chh * 0.205f + ph)
        rect.set(photoBox)
        fill.color = 0xFFDCE6F7.toInt()
        c.drawRoundRect(rect, 22f * dp, 22f * dp, fill)

        val bmp = sharePhoto
        if (bmp != null) {
            c.save()
            c.clipRect(rect)
            val bw2 = bmp.width.toFloat()
            val bh2 = bmp.height.toFloat()
            val sc = max(rect.width() / bw2, rect.height() / bh2)
            val dw = bw2 * sc
            val dh = bh2 * sc
            val lx = rect.centerX() - dw / 2f
            val ty = rect.centerY() - dh / 2f
            c.drawBitmap(bmp, null, RectF(lx, ty, lx + dw, ty + dh), null)
            c.restore()
        } else {
            txt.textSize = 16f * sp
            txt.color = 0xFF5A6A8A.toInt()
            c.drawText("TAP TO ADD PHOTO", cx, rect.centerY(), txt)
        }

        stroke.color = 0xFF0E1630.toInt()
        stroke.strokeWidth = 4f * dp
        c.drawRoundRect(rect, 22f * dp, 22f * dp, stroke)

        rect.set(cx - pw / 2f, chh * 0.60f, cx + pw / 2f, chh * 0.60f + 60f * dp)
        fill.color = 0xFF0E1630.toInt()
        c.drawRoundRect(rect, 18f * dp, 18f * dp, fill)
        txt.textSize = 21f * sp
        txt.color = 0xFFFFD23F.toInt()
        c.drawText("CAN YOU BEAT ME?", cx, rect.centerY() + 8f * sp, txt)

        txt.textSize = 14f * sp
        txt.color = 0xFF0E1630.toInt()
        c.drawText("DODGE THE WALLS", cx, chh * 0.715f, txt)
    }

    private fun saveShareCard() {
        try {
            val w = cw.toInt()
            val h = chh.toInt()
            if (w <= 0 || h <= 0) return
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cv = Canvas(bmp)
            drawShareCard(cv)
            val values = ContentValues()
            values.put(MediaStore.Images.Media.DISPLAY_NAME, "dodge_score_" + System.currentTimeMillis() + ".png")
            values.put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/DodgeTheWalls")
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                saveMsg = "SAVED TO GALLERY"
            } else saveMsg = "SAVE FAILED"
        } catch (e: Exception) {
            saveMsg = "SAVE FAILED"
        }
        saveMsgUntil = now + 2000.0
    }

    private fun drawOver(c: Canvas) {
        if (shareOpen) {
            drawShareCard(c)
            val bw = cw * 0.6f
            saveBtn.set(cx - bw / 2f, chh * 0.79f, cx + bw / 2f, chh * 0.79f + 54f * dp)
            fill.color = 0xFF0E1630.toInt()
            c.drawRoundRect(saveBtn, 16f * dp, 16f * dp, fill)
            txt.textAlign = Paint.Align.CENTER
            txt.textSize = 18f * sp
            txt.color = 0xFFFFD23F.toInt()
            c.drawText("SAVE", cx, saveBtn.centerY() + 6f * sp, txt)
            drawTopBack(c, backBtn)
            if (now < saveMsgUntil) {
                txt.textSize = 14f * sp
                txt.color = 0xFF0E1630.toInt()
                c.drawText(saveMsg, cx, chh * 0.985f, txt)
            }
            return
        }

        fill.color = 0xCC010805.toInt()
        c.drawRect(0f, 0f, cw, chh, fill)

        txt.textAlign = Paint.Align.CENTER
        if (endless) {
            drawShareCard(c)

            val t = playTime.toInt()
            val timeStr = (t / 60).toString() + ":" + (t % 60).toString().padStart(2, '0')
            txt.textSize = 12f * sp
            txt.color = 0xFF0E1630.toInt()
            c.drawText(
                "best " + maxOf(endlessBestScore, score) + "  -  walls " + dodged + "  -  combo " + bestStreak + "  -  " + timeStr,
                cx, chh * 0.755f, txt
            )

            val bw = 230f * dp
            if (recOn) {
                val bw2 = (bw - 10f * dp) / 2f
                saveBtn.set(cx - bw / 2f, chh * 0.79f, cx - bw / 2f + bw2, chh * 0.79f + 52f * dp)
                saveVideoBtn.set(cx + bw / 2f - bw2, chh * 0.79f, cx + bw / 2f, chh * 0.79f + 52f * dp)
                fill.color = 0xFF0E1630.toInt()
                c.drawRoundRect(saveBtn, 16f * dp, 16f * dp, fill)
                c.drawRoundRect(saveVideoBtn, 16f * dp, 16f * dp, fill)
                txt.textSize = 15f * sp
                txt.color = 0xFFFFD23F.toInt()
                c.drawText("SAVE", saveBtn.centerX(), saveBtn.centerY() + 6f * sp, txt)
                c.drawText(videoBtnLabel(), saveVideoBtn.centerX(), saveVideoBtn.centerY() + 6f * sp, txt)
            } else {
                saveBtn.set(cx - bw / 2f, chh * 0.79f, cx + bw / 2f, chh * 0.79f + 52f * dp)
                fill.color = 0xFF0E1630.toInt()
                c.drawRoundRect(saveBtn, 16f * dp, 16f * dp, fill)
                txt.textSize = 18f * sp
                txt.color = 0xFFFFD23F.toInt()
                c.drawText("SAVE", cx, saveBtn.centerY() + 6f * sp, txt)
            }

            val half = 110f * dp
            againBtn.set(cx - half - 6f * dp, chh * 0.79f + 62f * dp, cx - 6f * dp, chh * 0.79f + 110f * dp)
            homeBtn.set(cx + 6f * dp, chh * 0.79f + 62f * dp, cx + half + 6f * dp, chh * 0.79f + 110f * dp)
            fill.color = 0xFF0E1630.toInt()
            c.drawRoundRect(againBtn, 14f * dp, 14f * dp, fill)
            c.drawRoundRect(homeBtn, 14f * dp, 14f * dp, fill)
            txt.textSize = 15f * sp
            txt.color = 0xFFFFD23F.toInt()
            c.drawText("PLAY AGAIN", againBtn.centerX(), againBtn.centerY() + 5f * sp, txt)
            c.drawText("HOME", homeBtn.centerX(), homeBtn.centerY() + 5f * sp, txt)

            if (now < saveMsgUntil) {
                txt.textSize = 14f * sp
                txt.color = 0xFF0E1630.toInt()
                c.drawText(saveMsg, cx, chh * 0.985f, txt)
            }
            return
        }

        // ---- level result screen (Won / Lost) ----
        uiBg(c)

        label(c, "LEVEL " + (levelIndex + 1), cx, chh * 0.10f, 10.5f, UI_MUTED)
        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 40f * sp
        txt.color = if (levelWon) UI_TEXT else 0xFFFF7A95.toInt()
        c.drawText(if (levelWon) "CLEARED" else "CRASHED", cx, chh * 0.10f + 46f * dp, txt)

        val stars = when {
            hits == 0 -> 3
            hits <= max(1, maxHits / 2) -> 2
            else -> 1
        }
        if (levelWon) {
            for (k in 0 until 3) {
                drawStar(c, cx + (k - 1) * 40f * dp, chh * 0.10f + 86f * dp, 16f * dp, if (k < stars) UI_GOLD else 0x33FFFFFF, k < stars)
            }
        } else {
            val pctDone = if (totalWalls > 0) dodged * 100 / totalWalls else 0
            label(c, "You made it " + pctDone + "% of the way", cx, chh * 0.10f + 84f * dp, 15f, UI_TEXT)
            val bw2 = cw - 40f * dp
            val bx = cx - bw2 / 2f
            val byy = chh * 0.10f + 104f * dp
            fill.shader = null
            fill.color = 0x24FFFFFF
            rect.set(bx, byy, bx + bw2, byy + 8f * dp)
            c.drawRoundRect(rect, 4f * dp, 4f * dp, fill)
            fill.color = 0xFFFF4D7D.toInt()
            rect.set(bx, byy, bx + bw2 * (pctDone / 100f), byy + 8f * dp)
            c.drawRoundRect(rect, 4f * dp, 4f * dp, fill)
        }

        // stat cards: SCORE | WALLS | HITS
        val stTop = chh * 0.10f + 128f * dp
        val stH = 84f * dp
        val gapSt = 10f * dp
        val stW = (cw - 40f * dp - gapSt * 2f) / 3f
        val stVals = arrayOf(score.toString(), dodged.toString() + "/" + totalWalls, hits.toString())
        val stNames = arrayOf("SCORE", "WALLS", "HITS")
        for (i in 0..2) {
            val r = RectF(20f * dp + i * (stW + gapSt), stTop, 20f * dp + i * (stW + gapSt) + stW, stTop + stH)
            glassCard(c, r, 18f * dp)
            label(c, stVals[i], r.centerX(), r.centerY() - 2f * dp, 20f, UI_TEXT)
            label(c, stNames[i], r.centerX(), r.centerY() + 20f * dp, 9f, UI_DIM)
        }

        // best streak + new best
        var infoY = stTop + stH + 26f * dp
        if (levelWon && newBest) {
            label(c, "NEW BEST!", cx, infoY, 13f, UI_GOLD)
            infoY += 22f * dp
        }
        label(c, "BEST STREAK " + bestStreak, cx, infoY, 11f, UI_MUTED)

        // up next card
        val upTop = infoY + 14f * dp
        rect.set(20f * dp, upTop, cw - 20f * dp, upTop + 46f * dp)
        glassCard(c, rect, 16f * dp)
        if (levelWon && levelIndex < LEVEL_COUNT - 1) {
            label(c, "UP NEXT", rect.left + 16f * dp, rect.centerY() + 4f * dp, 9.5f, UI_DIM, Paint.Align.LEFT)
            label(c, "LEVEL " + (levelIndex + 2) + "  -  " + LEVELS[levelIndex + 1].walls + " WALLS",
                rect.right - 16f * dp, rect.centerY() + 4f * dp, 11.5f, 0xFFC9D4EE.toInt(), Paint.Align.RIGHT)
        } else {
            label(c, if (levelWon) "ALL LEVELS DONE" else "WALLS TO GO", rect.left + 16f * dp, rect.centerY() + 4f * dp, 9.5f, UI_DIM, Paint.Align.LEFT)
            label(c, if (levelWon) LEVEL_COUNT.toString() + " / " + LEVEL_COUNT else max(0, totalWalls - dodged).toString(),
                rect.right - 16f * dp, rect.centerY() + 4f * dp, 11.5f, 0xFFC9D4EE.toInt(), Paint.Align.RIGHT)
        }

        // big button
        val bw = cw - 40f * dp
        val bh = 62f * dp
        val bigY = chh - 176f * dp
        if (levelWon && levelIndex < LEVEL_COUNT - 1) {
            nextBtn.set(20f * dp, bigY, cw - 20f * dp, bigY + bh)
            goldBtn(c, nextBtn, 20f * dp)
            label(c, "NEXT LEVEL", cx, nextBtn.centerY() + 7f * sp, 19f, 0xFF1B1200.toInt())
        } else {
            againBtn.set(20f * dp, bigY, cw - 20f * dp, bigY + bh)
            goldBtn(c, againBtn, 20f * dp)
            label(c, if (levelWon) "REPLAY" else "TRY AGAIN", cx, againBtn.centerY() + 7f * sp, 19f, 0xFF1B1200.toInt())
        }

        // small row: HOME | REPLAY/LEVELS | SHARE
        val smallY = bigY + bh + 10f * dp
        val gapSm = 10f * dp
        val sw = (bw - gapSm * 2f) / 3f
        val sh = 46f * dp
        homeBtn.set(20f * dp, smallY, 20f * dp + sw, smallY + sh)
        levelsBtn.set(20f * dp + sw + gapSm, smallY, 20f * dp + sw * 2f + gapSm, smallY + sh)
        shareBtn.set(20f * dp + (sw + gapSm) * 2f, smallY, cw - 20f * dp, smallY + sh)

        glassCard(c, homeBtn, 14f * dp)
        glassCard(c, levelsBtn, 14f * dp)
        glassCard(c, shareBtn, 14f * dp)
        label(c, "HOME", homeBtn.centerX(), homeBtn.centerY() + 4.5f * sp, 12f, UI_TEXT)
        label(c, if (levelWon) "REPLAY" else "LEVELS", levelsBtn.centerX(), levelsBtn.centerY() + 4.5f * sp, 12f, UI_TEXT)
        label(c, "SHARE", shareBtn.centerX(), shareBtn.centerY() + 4.5f * sp, 12f, UI_TEXT)

        drawSaveVideoButton(c, smallY + sh + 12f * dp)
    }

    // ---- mode select (Levels / Limitless) ---------------------------------

    private fun drawMode(c: Canvas) {
        screenBg(c)

        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 28f * sp
        txt.color = Color.WHITE
        c.drawText("CHOOSE MODE", cx, chh * 0.13f, txt)

        // LEVELS card
        val cw2 = 300f * dp
        val ch2 = 210f * dp
        val x0 = cx - cw2 / 2f
        val y1 = chh * 0.22f
        levelsCard.set(x0, y1, x0 + cw2, y1 + ch2)
        fill.color = 0x1A5EEAD4
        c.drawRoundRect(levelsCard, 22f * dp, 22f * dp, fill)
        stroke.color = 0xFF5EEAD4.toInt()
        stroke.strokeWidth = 2f * dp
        c.drawRoundRect(levelsCard, 22f * dp, 22f * dp, stroke)

        drawIcon(c, "icons/levels.gif", cx, y1 + 44f * dp, 56f * dp)

        txt.textSize = 36f * sp
        txt.color = 0xFF5EEAD4.toInt()
        c.drawText("LEVELS", cx, y1 + 128f * dp, txt)
        txt.textSize = 13f * sp
        txt.color = 0xFFB8D6C8.toInt()
        c.drawText("50 levels  -  a new challenge every level", cx, y1 + 158f * dp, txt)
        txt.textSize = 13f * sp
        txt.color = 0xFF9FE8D2.toInt()
        c.drawText("current: level " + (currentLevelIndex() + 1), cx, y1 + 182f * dp, txt)

        // ENDLESS card
        val y2 = chh * 0.50f
        soonCard.set(x0, y2, x0 + cw2, y2 + ch2)
        fill.color = 0x1AFFD23F
        c.drawRoundRect(soonCard, 22f * dp, 22f * dp, fill)
        stroke.color = 0xFFFFD23F.toInt()
        stroke.strokeWidth = 2f * dp
        c.drawRoundRect(soonCard, 22f * dp, 22f * dp, stroke)

        drawIcon(c, "icons/play.gif", cx, y2 + 44f * dp, 56f * dp)

        txt.textSize = 34f * sp
        txt.color = 0xFFFFD23F.toInt()
        c.drawText("ENDLESS", cx, y2 + 128f * dp, txt)
        txt.textSize = 13f * sp
        txt.color = 0xFFB8D6C8.toInt()
        c.drawText("endless walls  -  no limit", cx, y2 + 158f * dp, txt)
        txt.textSize = 13f * sp
        txt.color = 0xFF9FE8D2.toInt()
        c.drawText("best: " + (if (endlessBestScore >= 0) endlessBestScore.toString() else "--"), cx, y2 + 182f * dp, txt)

        drawTopBack(c, backBtn)
    }

    // ---- level grid --------------------------------------------------------

    private var levelPage = 0
    private val PER_PAGE = 12
    private val prevBtn = RectF()
    private val nextPageBtn = RectF()
    private val LEVEL_PAGES = (LEVEL_COUNT + PER_PAGE - 1) / PER_PAGE

    // slot = 0..11 on the current page (3 columns x 4 rows)
    private fun levelCellRect(slot: Int): RectF {
        val cols = 3
        val rows = 4
        val pad = 20f * dp
        val gap = 12f * dp
        val gridTop = chh * 0.30f
        val gridBottom = chh * 0.86f
        val cellH = (gridBottom - gridTop - gap * (rows - 1)) / rows
        val cellW = min((cw - pad * 2 - gap * (cols - 1)) / cols, cellH)
        val col = slot % cols
        val row = slot / cols
        val x = pad + col * (cellW + gap)
        val y = gridTop + row * (cellH + gap)
        return RectF(x, y, x + cellW, y + cellH)
    }

    // top-left back button (rounded square with a "<" arrow)
    private val iconCache = HashMap<String, Drawable>()

    private fun icon(name: String): Drawable? {
        iconCache[name]?.let { return it }
        return try {
            val src = ImageDecoder.createSource(context.assets, "ui/$name")
            val d = ImageDecoder.decodeDrawable(src)
            if (d is AnimatedImageDrawable) {
                d.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                d.start()
            }
            iconCache[name] = d
            d
        } catch (e: Exception) { null }
    }

    private fun powerIconName(kind: Int): String = when (kind) {
        PWR_SHIELD -> "powers/shield.webp"
        PWR_SCORE2 -> "powers/score_2x.webp"
        PWR_SLOW -> "powers/slow_motion.webp"
        PWR_AUTO -> "powers/auto_dodge.webp"
        else -> "powers/rush.webp"
    }

    private fun drawIcon(c: Canvas, name: String, cx0: Float, cy0: Float, size: Float) {
        val d = icon(name) ?: return
        val half = size / 2f
        d.setBounds((cx0 - half).toInt(), (cy0 - half).toInt(), (cx0 + half).toInt(), (cy0 + half).toInt())
        d.draw(c)
    }

    private fun drawTopBack(c: Canvas, r: RectF) {
        r.set(16f * dp, 30f * dp, 58f * dp, 72f * dp)
        glassCard(c, r, 14f * dp)
        drawIcon(c, "icons/back.gif", r.centerX(), r.centerY(), 30f * dp)
    }

    private fun drawTopBackOld(c: Canvas, r: RectF) {
        r.set(16f * dp, 16f * dp, 64f * dp, 64f * dp)
        fill.color = 0x22FFFFFF
        c.drawRoundRect(r, 14f * dp, 14f * dp, fill)
        stroke.color = 0xFFE6FFF4.toInt()
        stroke.strokeWidth = 2.4f * dp
        val mx = r.centerX()
        val my = r.centerY()
        path.reset()
        path.moveTo(mx + 6f * dp, my - 10f * dp)
        path.lineTo(mx - 6f * dp, my)
        path.lineTo(mx + 6f * dp, my + 10f * dp)
        c.drawPath(path, stroke)
    }

    private fun drawStars(c: Canvas, cx0: Float, cy0: Float, r: Float, stars: Int) {
        for (k in 0 until 3) {
            val sx = cx0 + (k - 1) * r * 2.6f
            drawStar(c, sx, cy0, r, if (k < stars) 0xFFFFD23F.toInt() else 0x33FFFFFF, k < stars)
        }
    }

    private fun drawLevels(c: Canvas) {
        uiBg(c)
        drawTopBack(c, backBtn)
        label(c, "LEVELS", cx, 60f * dp, 15f, UI_TEXT)

        val from = levelPage * PER_PAGE
        val to = min(LEVEL_COUNT, from + PER_PAGE)
        var starTotal = 0
        for (i in from until to) starTotal += prefs.getInt("lvl_stars_" + i, 0)

        // star chip (top-right)
        rect.set(cw - 20f * dp - 74f * dp, 30f * dp, cw - 20f * dp, 62f * dp)
        fill.shader = LinearGradient(rect.left, rect.top, rect.left, rect.bottom, 0x33FFD23F, 0x14FFD23F, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, 12f * dp, 12f * dp, fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = 0x55FFD23F
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(rect, 12f * dp, 12f * dp, stroke)
        label(c, "\u2605 " + starTotal, rect.centerX(), rect.centerY() + 4.5f * sp, 12f, UI_GOLD)

        // world card
        val wc = RectF(20f * dp, 88f * dp, cw - 20f * dp, 88f * dp + 96f * dp)
        fill.shader = LinearGradient(wc.left, wc.top, wc.right, wc.bottom, 0x8C604AB4.toInt(), 0xBF141E3A.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(wc, 22f * dp, 22f * dp, fill)
        fill.shader = null
        stroke.shader = null
        stroke.color = 0x47A78BFA
        stroke.strokeWidth = 1f * dp
        c.drawRoundRect(wc, 22f * dp, 22f * dp, stroke)

        label(c, "WORLD " + (levelPage + 1), wc.left + 18f * dp, wc.top + 30f * dp, 10f, 0xFFC2B4FF.toInt(), Paint.Align.LEFT)
        label(c, "Levels " + (from + 1) + " - " + to, wc.left + 18f * dp, wc.top + 50f * dp, 11f, 0xFFA9B6D6.toInt(), Paint.Align.LEFT)
        label(c, starTotal.toString() + " / " + ((to - from) * 3) + " \u2605", wc.right - 18f * dp, wc.top + 30f * dp, 10f, 0xFFA9B6D6.toInt(), Paint.Align.RIGHT)

        val pbx = wc.left + 18f * dp
        val pbw = wc.width() - 36f * dp
        val pby = wc.top + 64f * dp
        fill.color = 0x1FFFFFFF
        rect.set(pbx, pby, pbx + pbw, pby + 5f * dp)
        c.drawRoundRect(rect, 5f * dp, 5f * dp, fill)
        val frac = if (to > from) starTotal.toFloat() / ((to - from) * 3) else 0f
        fill.shader = LinearGradient(pbx, pby, pbx + pbw, pby, 0xFFA78BFA.toInt(), UI_GOLD, Shader.TileMode.CLAMP)
        rect.set(pbx, pby, pbx + pbw * frac, pby + 5f * dp)
        c.drawRoundRect(rect, 5f * dp, 5f * dp, fill)
        fill.shader = null
        label(c, starTotal.toString() + " of " + ((to - from) * 3) + " stars", pbx, pby + 22f * dp, 10.5f, 0xFFA9B6D6.toInt(), Paint.Align.LEFT)

        val cur = currentLevelIndex()
        for (slot in 0 until PER_PAGE) {
            val i = from + slot
            if (i >= LEVEL_COUNT) break
            val r = levelCellRect(slot)
            val done = prefs.getBoolean("lvl_done_" + i, false)
            val isCur = i == cur
            val stars = prefs.getInt("lvl_stars_" + i, 0)

            if (isCur) {
                fill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0xFF2E5BE0.toInt(), 0xFF1A3A9E.toInt(), Shader.TileMode.CLAMP)
                c.drawRoundRect(r, 18f * dp, 18f * dp, fill)
                fill.shader = null
                stroke.color = UI_GOLD
                stroke.strokeWidth = 2f * dp
                c.drawRoundRect(r, 18f * dp, 18f * dp, stroke)
            } else if (done) {
                fill.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0x3D4F8BFF, 0x1F2A4696, Shader.TileMode.CLAMP)
                c.drawRoundRect(r, 18f * dp, 18f * dp, fill)
                fill.shader = null
                stroke.color = 0x576EA8FF
                stroke.strokeWidth = 1f * dp
                c.drawRoundRect(r, 18f * dp, 18f * dp, stroke)
            } else {
                fill.shader = null
                fill.color = 0x0EFFFFFF
                c.drawRoundRect(r, 18f * dp, 18f * dp, fill)
                stroke.color = 0x12FFFFFF
                stroke.strokeWidth = 1f * dp
                c.drawRoundRect(r, 18f * dp, 18f * dp, stroke)
            }

            txt.textAlign = Paint.Align.CENTER
            txt.textSize = 21f * sp
            txt.color = when {
                isCur || done -> Color.WHITE
                else -> 0xFF4E5B79.toInt()
            }
            c.drawText((i + 1).toString(), r.centerX(), r.centerY() - 2f * dp, txt)
            if (isCur) {
                txt.textSize = 9f * sp
                txt.color = UI_GOLD
                c.drawText("PLAY", r.centerX(), r.centerY() + 16f * dp, txt)
            } else if (done) {
                for (k in 0 until 3) {
                    drawStar(c, r.centerX() + (k - 1) * 11f * dp, r.centerY() + 16f * dp, 4f * dp, if (k < stars) UI_GOLD else 0x33FFFFFF, k < stars)
                }
            }
        }

        // page arrows + "1 / 5"
        val by = chh * 0.87f
        val bw = 76f * dp
        val bh = 46f * dp
        prevBtn.set(20f * dp, by, 20f * dp + bw, by + bh)
        nextPageBtn.set(cw - 20f * dp - bw, by, cw - 20f * dp, by + bh)

        glassCard(c, prevBtn, 15f * dp)
        glassCard(c, nextPageBtn, 15f * dp)
        label(c, "\u2190", prevBtn.centerX(), prevBtn.centerY() + 7f * sp, 20f, if (levelPage > 0) UI_TEXT else 0x44FFFFFF)
        label(c, "\u2192", nextPageBtn.centerX(), nextPageBtn.centerY() + 7f * sp, 20f, if (levelPage < LEVEL_PAGES - 1) UI_TEXT else 0x44FFFFFF)
        label(c, (levelPage + 1).toString() + " / " + LEVEL_PAGES, cx, by + bh * 0.62f, 12f, UI_MUTED)
    }

    private fun drawSoon(c: Canvas) {
        screenBg(c)

        txt.textAlign = Paint.Align.CENTER
        txt.textSize = 40f * sp
        txt.color = Color.WHITE
        c.drawText("ENDLESS", cx, chh * 0.36f, txt)
        txt.textSize = 26f * sp
        txt.color = 0xFFFFD23F.toInt()
        c.drawText("COMING SOON", cx, chh * 0.36f + 44f * sp, txt)

        txt.textSize = 14f * sp
        txt.color = 0xFFB8D6C8.toInt()
        c.drawText("endless walls, no limit", cx, chh * 0.36f + 86f * sp, txt)

        drawTopBack(c, backBtn)
    }

    // ---- touch -------------------------------------------------------------

    private var downX = 0f
    private var downY = 0f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            downX = event.x
            downY = event.y
            if (phase != PHASE_SETTINGS) return true
        }
        if (phase == PHASE_SETTINGS && (event.action == MotionEvent.ACTION_DOWN || event.action == MotionEvent.ACTION_MOVE)) {
            if (event.y > volBar.top - 24f * dp && event.y < volBar.bottom + 24f * dp && volBar.width() > 0f) {
                volume = ((event.x - volBar.left) / volBar.width()).coerceIn(0f, 1f)
                sfx.volume = volume
                prefs.edit().putFloat("volume", volume).apply()
                return true
            }
            if (event.y > volBar2.top - 24f * dp && event.y < volBar2.bottom + 24f * dp && volBar2.width() > 0f) {
                musicVol = ((event.x - volBar2.left) / volBar2.width()).coerceIn(0f, 1f)
                sfx.musicVolume = musicVol
                prefs.edit().putFloat("musicvol", musicVol).apply()
                return true
            }
        }
        if (event.action == MotionEvent.ACTION_UP) {
            // tap = finger uthne par, aur tabhi jab finger zyada na hila ho
            if (abs(event.x - downX) > 36f * dp || abs(event.y - downY) > 36f * dp) return true
            val x = event.x
            val y = event.y
            when (phase) {
                PHASE_HOME -> {
                    if (playBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_MODE); return true }
                    if (levelsHomeBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_LEVELS); return true }
                    if (howBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOWTO); return true }
                    if (powersBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_POWERS); return true }
                    if (settingsBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_SETTINGS); return true }
                    if (styleHomeBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_STYLE); return true }
                }
                PHASE_STYLE -> {
                    for (i in 0..3) {
                        if (styleCardBtn[i].contains(x, y)) {
                            styleIndex = i
                            prefs.edit().putInt("style", i).apply()
                            applyStyle()
                            sfx.tick()
                            return true
                        }
                    }
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
                PHASE_SETTINGS -> {
                    if (liveCamBtn.contains(x, y)) { toggleLiveCam(); sfx.tick(); return true }
                    if (soundBtn2.contains(x, y)) { toggleSound(); sfx.tick(); return true }
                    if (vibBtn.contains(x, y)) {
                        vibrateOn = !vibrateOn
                        prefs.edit().putBoolean("vibrate", vibrateOn).apply()
                        sfx.tick(); return true
                    }
                    if (videoBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_VIDEO); return true }
                    if (dataBtn.contains(x, y)) {
                        dataOn = !dataOn
                        prefs.edit().putBoolean("data", dataOn).apply()
                        sfx.tick(); return true
                    }
                    if (confirmKind != 0) {
                        if (confirmYes.contains(x, y)) {
                            confirmKind = 0; sfx.tick(); clearRunData(); return true
                        }
                        if (confirmNo.contains(x, y)) { confirmKind = 0; sfx.tick(); return true }
                        return true
                    }
                    if (exportBtn.contains(x, y)) { sfx.tick(); onExportData?.invoke(); return true }
                    if (clearBtn.contains(x, y)) { sfx.tick(); confirmKind = 3; return true }
                    if (sensLow.contains(x, y)) { sensLevel = 0; prefs.edit().putInt("sens", 0).apply(); sfx.tick(); return true }
                    if (sensMed.contains(x, y)) { sensLevel = 1; prefs.edit().putInt("sens", 1).apply(); sfx.tick(); return true }
                    if (sensHigh.contains(x, y)) { sensLevel = 2; prefs.edit().putInt("sens", 2).apply(); sfx.tick(); return true }
                    if (settingsBackBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
                PHASE_CALIB -> {
                    if (calibBackBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
                PHASE_HOWTO -> {
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
                PHASE_POWERS -> {
                    for (i in 0..4) {
                        if (powerCardBtn[i].contains(x, y)) {
                            powerChoice = i
                            prefs.edit().putInt("powerchoice", i).apply()
                            sfx.tick()
                            return true
                        }
                    }
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
                PHASE_VIDEO -> {
                    if (recConfirm) {
                        if (confirmYes.contains(x, y)) {
                            recConfirm = false
                            recOn = true
                            prefs.edit().putBoolean("record", true).apply()
                            sfx.tick()
                            return true
                        }
                        if (confirmNo.contains(x, y)) { recConfirm = false; sfx.tick(); return true }
                        return true
                    }
                    if (recBtn.contains(x, y)) {
                        sfx.tick()
                        if (recOn) {
                            recOn = false
                            prefs.edit().putBoolean("record", false).apply()
                            recorder?.cancel()
                            sfx.tapStop()
                        } else {
                            recConfirm = true
                        }
                        return true
                    }
                    if (micBtn.contains(x, y)) {
                        micOn = !micOn
                        prefs.edit().putBoolean("mic", micOn).apply()
                        if (micOn) onRequestMic?.invoke()
                        sfx.tick()
                        return true
                    }
                    if (fullBtn.contains(x, y)) {
                        recFullEndless = !recFullEndless
                        prefs.edit().putBoolean("fullendless", recFullEndless).apply()
                        sfx.tick(); return true
                    }
                    if (win30Btn.contains(x, y)) {
                        recWindow = 30
                        prefs.edit().putInt("window", 30).apply()
                        sfx.tick(); return true
                    }
                    if (win60Btn.contains(x, y)) {
                        recWindow = 60
                        prefs.edit().putInt("window", 60).apply()
                        sfx.tick(); return true
                    }
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_SETTINGS); return true }
                }

                PHASE_MODE -> {
                    if (levelsCard.contains(x, y)) { sfx.tick(); setPhase(PHASE_LEVELS); return true }
                    if (soonCard.contains(x, y)) {
                        sfx.tick()
                        sfx.startMusic()
                        startEndless()
                        onStart?.invoke()
                        return true
                    }
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
                PHASE_LEVELS -> {
                    for (slot in 0 until PER_PAGE) {
                        val i = levelPage * PER_PAGE + slot
                        if (i >= LEVEL_COUNT) break
                        if (levelCellRect(slot).contains(x, y)) {
                            sfx.tick()
                            sfx.startMusic()
                            startLevel(i)
                            onStart?.invoke()
                            return true
                        }
                    }
                    if (prevBtn.contains(x, y) && levelPage > 0) { sfx.tick(); levelPage--; screenAnim = 0f; return true }
                    if (nextPageBtn.contains(x, y) && levelPage < LEVEL_PAGES - 1) { sfx.tick(); levelPage++; screenAnim = 0f; return true }
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_MODE); return true }
                }
                PHASE_SOON -> {
                    if (backBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_MODE); return true }
                }
                PHASE_PLAY -> {
                    if (pauseBtn.contains(x, y)) { sfx.tick(); sfx.pauseMusic(); setPhase(PHASE_PAUSE); return true }
                    if (endless && power < 0 && powerMeter >= 1f) {
                        if (now - lastTapAt < 320.0) {
                            lastTapAt = 0.0
                            powerMeter = 0f
                            activatePower(powerChoice)
                        } else lastTapAt = now
                    }
                }
                PHASE_PAUSE -> {
                    if (confirmKind != 0) {
                        if (confirmYes.contains(x, y)) {
                            val k = confirmKind; confirmKind = 0; sfx.tick()
                            when (k) {
                                1 -> { sfx.resumeMusic(); startLevel(levelIndex) }
                                2 -> { sfx.resumeMusic(); setPhase(PHASE_HOME) }
                                else -> finishEndless()
                            }
                            return true
                        }
                        if (confirmNo.contains(x, y)) { confirmKind = 0; sfx.tick(); return true }
                        return true
                    }
                    if (resumeBtn.contains(x, y)) {
                        sfx.tick()
                        if (breakMode) {
                            if (now - breakAt < 3000.0) return true     // 3 second wait
                            breakMode = false
                            playTime = 0.0
                            sfx.resumeMusic()
                            beginScan(1)
                            return true
                        }
                        sfx.resumeMusic(); autoPaused = false; lastFaceAt = now
                        beginScan(1); return true
                    }
                    if (recalBtn.contains(x, y)) {
                        sfx.tick()
                        sfx.resumeMusic()
                        beginScan(1)
                        onStart?.invoke()
                        return true
                    }
                    if (endless && endRunBtn.contains(x, y)) { sfx.tick(); confirmKind = 4; return true }
                    if (!endless && restartBtn.contains(x, y)) { sfx.tick(); confirmKind = 1; return true }
                    if (homeBtn.contains(x, y)) { sfx.tick(); confirmKind = 2; return true }
                }
                PHASE_OVER -> {
                    if (shareOpen) {
                        if (saveBtn.contains(x, y)) { sfx.tick(); saveShareCard(); return true }
                        if (backBtn.contains(x, y)) { sfx.tick(); shareOpen = false; return true }
                        return true
                    }
                    if (recOn && saveVideoBtn.contains(x, y)) { sfx.tick(); saveVideoNow(); return true }
                    if (endless) {
                        if (photoBox.contains(x, y)) { sfx.tick(); onPickPhoto?.invoke(); return true }
                        if (saveBtn.contains(x, y)) { sfx.tick(); saveShareCard(); return true }
                        if (againBtn.contains(x, y)) { sfx.tick(); startEndless(); return true }
                        if (homeBtn.contains(x, y)) { sfx.tick(); endless = false; setPhase(PHASE_HOME); return true }
                        return true
                    }
                    if (levelWon && levelIndex < LEVEL_COUNT - 1 && nextBtn.contains(x, y)) {
                        sfx.tick(); startLevel(levelIndex + 1); return true
                    }
                    if (againBtn.contains(x, y)) { sfx.tick(); startLevel(levelIndex); return true }
                    if (levelsBtn.contains(x, y)) {
                        sfx.tick()
                        if (levelWon) startLevel(levelIndex) else setPhase(PHASE_LEVELS)
                        return true
                    }
                    if (shareBtn.contains(x, y)) { sfx.tick(); shareOpen = true; return true }
                    if (homeBtn.contains(x, y)) { sfx.tick(); setPhase(PHASE_HOME); return true }
                }
            }
        }
        return true
    }

    fun isRunning() = phase == PHASE_PLAY || phase == PHASE_OVER || phase == PHASE_COUNT || phase == PHASE_CALIB || phase == PHASE_SCAN

    fun onPauseGame() { sfx.pauseMusic() }

    fun onAppPaused() {
        if (phase == PHASE_PLAY) {
            autoPaused = false
            setPhase(PHASE_PAUSE)
        }
    }

    /** Android back button: returns true if the game handled it */
    fun handleBack(): Boolean {
        when (phase) {
            PHASE_HOME, PHASE_SPLASH -> return false
            PHASE_HOWTO, PHASE_SETTINGS, PHASE_SOON, PHASE_MODE, PHASE_STYLE -> { setPhase(PHASE_HOME); return true }
            PHASE_VIDEO -> { setPhase(PHASE_SETTINGS); return true }
            PHASE_POWERS -> { setPhase(PHASE_HOME); return true }
            PHASE_LEVELS -> { setPhase(PHASE_HOME); return true }
            PHASE_CALIB, PHASE_SCAN -> { setPhase(PHASE_HOME); return true }
            PHASE_PLAY -> { sfx.pauseMusic(); setPhase(PHASE_PAUSE); return true }
            PHASE_PAUSE -> { sfx.resumeMusic(); lastFaceAt = now; beginScan(1); return true }
            PHASE_OVER -> { setPhase(PHASE_LEVELS); return true }
            PHASE_COUNT -> { setPhase(PHASE_PAUSE); return true }
        }
        return false
    }

    fun onResumeGame() { if (phase != PHASE_HOME) sfx.resumeMusic() }
}
