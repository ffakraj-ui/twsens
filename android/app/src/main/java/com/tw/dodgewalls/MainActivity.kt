package com.tw.dodgewalls

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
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
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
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
    private var reuseBitmap: Bitmap? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else Log.w(TAG, "camera permission denied")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val density = resources.displayMetrics.density

        gameView = GameView(this)
        previewView = PreviewView(this)
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER

        val root = FrameLayout(this)
        root.addView(
            gameView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val pw = (84 * density).toInt()
        val lp = FrameLayout.LayoutParams(pw, (pw * 0.75f).toInt(), Gravity.BOTTOM or Gravity.END)
        lp.setMargins(0, 0, (10 * density).toInt(), (44 * density).toInt())
        root.addView(previewView, lp)

        setContentView(root)

        gameView.onStart = { ensureCamera() }

        // load the face model on a background thread so the first tap is instant
        executor.execute { loadLandmarker() }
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
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setNumFaces(1)
                .setMinFaceDetectionConfidence(0.4f)
                .setMinTrackingConfidence(0.4f)
                .setResultListener { result, _ -> onLandmarks(result) }
                .setErrorListener { e -> Log.w(TAG, "landmarker error: " + e.message) }
                .build()
            landmarker = FaceLandmarker.createFromOptions(this, opts)
        } catch (e: Exception) {
            Log.e(TAG, "landmarker load failed", e)
        }
    }

    /** Called by MediaPipe on its own thread whenever a frame is done. */
    private fun onLandmarks(result: com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult) {
        val faces = result.faceLandmarks()
        if (faces.isNotEmpty() && faces[0].size > 168) {
            val f = faces[0]
            val x = f[1].x()
            val y = (f[1].y() + f[168].y() + f[152].y()) / 3f
            runOnUiThread { gameView.onFace(x, y) }
        } else {
            runOnUiThread { gameView.onNoFace() }
        }
    }

    private fun startCamera() {
        if (cameraStarted) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()

                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)

                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(executor) { image -> analyze(image) }

                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_FRONT_CAMERA,
                    preview,
                    analysis
                )
                cameraStarted = true
            } catch (e: Exception) {
                Log.e(TAG, "camera start failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** One camera frame -> MediaPipe (async, tracking) -> head position. */
    private fun analyze(image: ImageProxy) {
        val lm = landmarker
        if (lm == null) {
            image.close()
            return
        }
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

            val mpImage = BitmapImageBuilder(bmp).build()
            val opts = ImageProcessingOptions.builder()
                .setRotationDegrees(image.imageInfo.rotationDegrees)
                .build()
            lm.detectAsync(mpImage, opts, SystemClock.uptimeMillis())
        } catch (e: Exception) {
            Log.w(TAG, "analyze failed", e)
        } finally {
            image.close()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try { landmarker?.close() } catch (e: Exception) { /* ignore */ }
        executor.shutdown()
    }
}
