package com.tw.dodgewalls

import android.Manifest
import android.content.Intent
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "DodgeWalls"
    }

    private lateinit var gameView: GameView
    private lateinit var previewView: PreviewView

    private var landmarker: FaceLandmarker? = null
    private val executor = Executors.newSingleThreadExecutor()
    private var cameraStarted = false
    private var reuseBitmap: Bitmap? = null     // padded camera frame
    @Volatile private var uprightBitmap: Bitmap? = null   // same frame, rotated upright
    private var lastDetect = 0L
    private var lastLoadTry = 0L
    private var loadTries = 0

    private val photoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            try {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) gameView.setSharePhoto(bmp)
            } catch (e: Exception) {
                Log.w(TAG, "photo load failed", e)
            }
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else {
            Log.w(TAG, "camera permission denied")
            gameView.onCameraDenied()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val density = resources.displayMetrics.density

        gameView = GameView(this)
        previewView = PreviewView(this)
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        // COMPATIBLE (TextureView) handles show / hide much better than SurfaceView
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.isClickable = false
        previewView.isFocusable = false

        val root = FrameLayout(this)

        // ---- 3D scene (Filament) behind the game view -------------------------
        val sceneView = TextureView(this)
        root.addView(sceneView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        sceneView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                try {
                    val surf = Surface(st)
                    sceneSurface = surf
                    val s3 = Scene3D(this@MainActivity)
                    if (s3.init(surf, w, h)) {
                        scene3D = s3
                        gameView.scene3D = s3
                    } else {
                        scene3D = null
                        gameView.scene3D = null
                        Log.w(TAG, "3D init failed: " + Scene3D.lastError)
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "3D scene init failed", t)
                    gameView.scene3D = null
                }
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                scene3D?.resize(w, h)
            }
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                try { scene3D?.release() } catch (t: Throwable) { }
                scene3D = null
                gameView.scene3D = null
                try { sceneSurface?.release() } catch (t: Throwable) { }
                sceneSurface = null
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) { }
        }

        root.addView(
            gameView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val pw = (64 * density).toInt()
        val lp = FrameLayout.LayoutParams(pw, (pw * 16f / 9f).toInt(), Gravity.BOTTOM or Gravity.END)   // 9:16 player cam
        lp.setMargins(0, 0, (8 * density).toInt(), (44 * density).toInt())
        root.addView(previewView, lp)

        setContentView(root)

        setupBack()
        gameView.onStart = { ensureCamera() }
        gameView.onPickPhoto = { try { photoLauncher.launch("image/*") } catch (e: Exception) { Log.w(TAG, "picker failed", e) } }
        gameView.onExportData = { exportData() }
        gameView.camProvider = { uprightBitmap }
        gameView.micProvider = { micLast30() }
        gameView.onRequestMic = { requestMic() }
        gameView.onScanMode = { big -> setPreviewBig(big) }
        // mini preview: invisible (alpha 0) outside the game, never GONE, so the camera surface stays alive
        gameView.onLiveCam = { show ->
            previewView.alpha = if (show) 1f else 0f
            if (show) {
                if (!cameraStarted) ensureCamera()
            } else if (cameraStarted) {
                // menus / result screens: camera band karo (battery + heat)
                try { cameraProvider?.unbindAll() } catch (e: Exception) { }
                cameraStarted = false
            }
        }
        previewView.alpha = if (gameView.isPreviewVisible()) 1f else 0f

        // load the face model on a background thread so the first tap is instant
        executor.execute { loadLandmarker() }
    }

    // ---- mic capture (only when the MIC toggle is on) -----------------------

    private var micThread: Thread? = null
    @Volatile private var micOn = false
    private val micBuf = ShortArray(22050 * 32)
    private var micWrite = 0
    private var micTotal = 0L

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startMicCapture()
    }

    fun requestMic() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startMicCapture()
        } else {
            try { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) } catch (e: Exception) { }
        }
    }

    private fun startMicCapture() {
        if (micThread != null) return
        micOn = true
        micThread = Thread {
            var rec: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(22050, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                rec = AudioRecord(
                    MediaRecorder.AudioSource.MIC, 22050,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(min, 4096)
                )
                rec.startRecording()
                val tmp = ShortArray(2048)
                while (micOn) {
                    val n = rec.read(tmp, 0, tmp.size)
                    if (n > 0) {
                        synchronized(micBuf) {
                            for (i in 0 until n) {
                                micBuf[micWrite] = tmp[i]
                                micWrite = (micWrite + 1) % micBuf.size
                                micTotal++
                            }
                        }
                    }
                }
            } catch (e: Exception) { }
            try { rec?.stop(); rec?.release() } catch (e: Exception) { }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun stopMicCapture() {
        micOn = false
        micThread = null
    }

    private fun micLast30(): ShortArray? {
        synchronized(micBuf) {
            val want = minOf(micTotal, 22050L * 30).toInt()
            if (want <= 0) return null
            val out = ShortArray(want)
            var idx = ((micWrite - want) % micBuf.size + micBuf.size) % micBuf.size
            for (i in 0 until want) {
                out[i] = micBuf[idx]
                idx = (idx + 1) % micBuf.size
            }
            return out
        }
    }

    /** saare run JSONs ko ek file me jodkar share sheet se bhej do */
    private fun exportData() {
        Thread {
            try {
                val dir = java.io.File(filesDir, "data/runs")
                val files = dir.listFiles()?.sortedBy { it.name } ?: emptyList()
                if (files.isEmpty()) return@Thread
                val sb = StringBuilder("[\n")
                files.forEachIndexed { i, f ->
                    sb.append(f.readText())
                    if (i < files.size - 1) sb.append(",\n") else sb.append("\n")
                }
                sb.append("]")
                val out = java.io.File(cacheDir, "dodge_data.json")
                out.writeText(sb.toString())
                val uri = FileProvider.getUriForFile(this, packageName + ".fileprovider", out)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "application/json"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Dodge the Walls data")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runOnUiThread {
                    try { startActivity(Intent.createChooser(intent, "Export data")) } catch (e: Exception) { }
                }
            } catch (e: Exception) {
                Log.w(TAG, "export failed", e)
            }
        }.start()
    }

    private fun setPreviewBig(big: Boolean) {
        try {
            val density = resources.displayMetrics.density
            val lp = previewView.layoutParams as FrameLayout.LayoutParams
            if (big) {
                val pw = (190 * density).toInt()
                lp.width = pw
                lp.height = (pw * 16f / 9f).toInt()
                lp.gravity = Gravity.CENTER
                lp.setMargins(0, 0, 0, 0)
            } else {
                val pw = (64 * density).toInt()
                lp.width = pw
                lp.height = (pw * 16f / 9f).toInt()
                lp.gravity = Gravity.BOTTOM or Gravity.END
                lp.setMargins(0, 0, (8 * density).toInt(), (44 * density).toInt())
            }
            previewView.layoutParams = lp
        } catch (e: Exception) { }
    }

    private fun ensureCamera() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun loadLandmarker() {
        try {
            val base = BaseOptions.builder()
                .setModelAssetPath("face_landmarker.task")
                .build()
            val opts = FaceLandmarker.FaceLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumFaces(1)
                .setMinFaceDetectionConfidence(0.5f)
                .setMinTrackingConfidence(0.5f)
                .build()
            landmarker = FaceLandmarker.createFromOptions(this, opts)
        } catch (e: Exception) {
            Log.e(TAG, "landmarker load failed", e)
        }
    }

    private var scene3D: Scene3D? = null
    private var sceneSurface: Surface? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var previewUseCase: Preview? = null
    private var analysisUseCase: ImageAnalysis? = null

    private fun bindCamera() {
        try {
            val provider = cameraProvider ?: return
            val preview = previewUseCase ?: return
            val analysis = analysisUseCase ?: return
            provider.unbindAll()
            provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
            cameraStarted = true
        } catch (e: Exception) {
            cameraStarted = false
            Log.e(TAG, "camera bind failed", e)
        }
    }

    private fun startCamera() {
        if (cameraStarted) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider

                if (previewUseCase == null) {
                    val preview = Preview.Builder().build()
                    preview.setSurfaceProvider(previewView.surfaceProvider)
                    previewUseCase = preview
                }
                if (analysisUseCase == null) {
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setTargetResolution(android.util.Size(320, 240))
                        .build()
                    analysis.setAnalyzer(executor) { image -> analyze(image) }
                    analysisUseCase = analysis
                }
                bindCamera()
            } catch (e: Exception) {
                cameraStarted = false
                Log.e(TAG, "camera start failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** One camera frame -> MediaPipe -> head position (synchronous, reliable). */
    private fun analyze(image: ImageProxy) {
        val t = SystemClock.uptimeMillis()
        val lm = landmarker
        if (lm == null) {
            // model not ready yet (or a load failed): try again now and then
            if (t - lastLoadTry > 1500 && loadTries < 8) {
                lastLoadTry = t
                loadTries++
                loadLandmarker()
            }
            image.close()
            return
        }
        if (t - lastDetect < 12) {   // as fast as detection allows, backpressure drops the rest
            image.close()
            return
        }
        lastDetect = t
        try {
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val w = image.width
            val h = image.height
            val rowPadding = rowStride - pixelStride * w
            val paddedWidth = w + rowPadding / pixelStride

            var bmp = reuseBitmap
            if (bmp == null || bmp.width != paddedWidth || bmp.height != h) {
                bmp = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
                reuseBitmap = bmp
            }
            bmp.copyPixelsFromBuffer(plane.buffer)

            // The camera frame comes sideways: rotate it upright ourselves
            // (same as the web version). MediaPipe's rotation option is skipped
            // here because it did not rotate the frame for the face detector.
            val deg = ((image.imageInfo.rotationDegrees % 360) + 360) % 360
            val frame: Bitmap = if (deg == 0) {
                bmp
            } else {
                val uw = if (deg == 90 || deg == 270) h else paddedWidth
                val uh = if (deg == 90 || deg == 270) paddedWidth else h
                var up = uprightBitmap
                if (up == null || up.width != uw || up.height != uh) {
                    up = Bitmap.createBitmap(uw, uh, Bitmap.Config.ARGB_8888)
                    uprightBitmap = up
                }
                val cv = Canvas(up)
                cv.save()
                when (deg) {
                    90 -> { cv.translate(h.toFloat(), 0f); cv.rotate(90f) }
                    180 -> { cv.translate(paddedWidth.toFloat(), h.toFloat()); cv.rotate(180f) }
                    270 -> { cv.translate(0f, paddedWidth.toFloat()); cv.rotate(270f) }
                }
                cv.drawBitmap(bmp, 0f, 0f, null)
                cv.restore()
                up
            }

            val mpImage = BitmapImageBuilder(frame).build()
            val result = lm.detectForVideo(mpImage, t)
            val faces = result.faceLandmarks()
            if (faces.isNotEmpty() && faces[0].size > 168) {
                val f = faces[0]
                val x = f[1].x()
                val y = (f[1].y() + f[168].y() + f[152].y()) / 3f
                val fw = kotlin.math.abs(f[454].x() - f[234].x())
                val noseY = f[1].y()
                val faceH = kotlin.math.abs(f[152].y() - f[10].y()).coerceAtLeast(0.03f)
                gameView.setFaceData(x, y, fw, noseY, faceH)
            } else {
                gameView.setNoFaceNow()
            }
        } catch (e: Exception) {
            Log.w(TAG, "analyze failed", e)
        } finally {
            image.close()
        }
    }

    override fun onPause() {
        super.onPause()
        gameView.onAppPaused()
        gameView.onPauseGame()
        stopMicCapture()
    }

    private fun setupBack() {
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!gameView.handleBack()) finish()
            }
        })
    }

    override fun onResume() {
        super.onResume()
        val p = getSharedPreferences("dodgewalls", MODE_PRIVATE)
        if (p.getBoolean("record", false) && p.getBoolean("mic", false) &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startMicCapture()
        }
        gameView.onResumeGame()
        if (gameView.isPreviewVisible()) ensureCamera()
    }

    override fun onDestroy() {
        super.onDestroy()
        try { scene3D?.release() } catch (t: Throwable) { }
        scene3D = null
        try { landmarker?.close() } catch (e: Exception) { /* ignore */ }
        executor.shutdown()
    }
}
