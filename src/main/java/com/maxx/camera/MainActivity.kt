package com.maxx.camera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import android.animation.ValueAnimator
import android.view.animation.DecelerateInterpolator
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.Date

class MainActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private lateinit var captureButton: TextView
    private lateinit var modeButton: TextView
    private lateinit var flashButton: TextView
    private lateinit var zoomRow: LinearLayout

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: androidx.camera.video.Recording? = null
    private var isVideoMode = false
    private var flashOn = false
    private var currentZoom = 1f
    private var pinchStartDistance = 0f
    private var pinchStartZoom = 1f

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPermissions()) startCamera() else {
                Toast.makeText(this, "Camera permission is required.", Toast.LENGTH_LONG).show()
                finish()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        buildInterface()
        if (hasPermissions()) startCamera() else permissionLauncher.launch(
            arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        )
    }

    private fun hasPermissions(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun buildInterface() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        previewView = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
        root.addView(previewView, FrameLayout.LayoutParams(-1, -1))

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(10))
        }
        val brand = label("MAXX CAMERA", 17f, Color.WHITE, true)
        top.addView(brand, LinearLayout.LayoutParams(0, dp(44), 1f))
        flashButton = pill("FLASH OFF").apply { setOnClickListener { toggleFlash() } }
        top.addView(flashButton)
        root.addView(top, FrameLayout.LayoutParams(-1, dp(68), Gravity.TOP))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(22))
            setBackgroundColor(0xB8000000.toInt())
        }

        zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        listOf(0.6f, 1f, 2f, 3f).forEach { z ->
            val text = if (z == 0.6f) "0.6x" else "${z.toInt()}x"
            val b = pill(text)
            b.setOnClickListener { animateZoom(z) }
            zoomRow.addView(b, LinearLayout.LayoutParams(dp(62), dp(42)).apply {
                setMargins(dp(5), dp(5), dp(5), dp(12))
            })
        }
        bottom.addView(zoomRow)

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val gallery = label("GALLERY", 12f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                    setDataAndType(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "image/*")
                    addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching { startActivity(intent) }
            }
        }
        controls.addView(gallery, LinearLayout.LayoutParams(0, dp(58), 1f))

        captureButton = TextView(this).apply {
            text = "●"
            textSize = 36f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setBackgroundResource(android.R.drawable.btn_default)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            setOnClickListener { if (isVideoMode) toggleRecording() else takePhoto() }
        }
        controls.addView(captureButton, LinearLayout.LayoutParams(dp(76), dp(76)))

        modeButton = label("PHOTO  ▾", 13f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setOnClickListener {
                isVideoMode = !isVideoMode
                text = if (isVideoMode) "VIDEO  ▾" else "PHOTO  ▾"
                captureButton.text = if (isVideoMode) "●" else "●"
                bindUseCases()
            }
        }
        controls.addView(modeButton, LinearLayout.LayoutParams(0, dp(58), 1f))
        bottom.addView(controls)
        root.addView(bottom, FrameLayout.LayoutParams(-1, dp(180), Gravity.BOTTOM))

        previewView.setOnTouchListener { _, event -> handlePinch(event) }
        setContentView(root)
    }

    private fun handlePinch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount >= 2) {
                    pinchStartDistance = distance(event)
                    pinchStartZoom = currentZoom
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount >= 2 && pinchStartDistance > 0f) {
                    val scale = distance(event) / pinchStartDistance
                    val max = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8f
                    val min = camera?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1f
                    val target = (pinchStartZoom * scale).coerceIn(min, max)
                    setZoom(target)
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pinchStartDistance = 0f
            }
        }
        return true
    }

    private fun distance(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setJpegQuality(95)
                .build()
            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(Quality.FHD))
                .build()
            videoCapture = VideoCapture.withOutput(recorder)
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this, CameraSelector.DEFAULT_BACK_CAMERA,
                    preview, imageCapture, videoCapture
                )
                currentZoom = 1f
                camera?.cameraControl?.setZoomRatio(1f)
                updateZoomButtons()
            } catch (e: Exception) {
                Toast.makeText(this, "Camera could not start: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindUseCases() {
        // Both photo and video use cases stay bound together for quick mode switching.
        camera?.cameraControl?.enableTorch(false)
        flashOn = false
        flashButton.text = "FLASH OFF"
    }

    private fun animateZoom(requested: Float) {
        val info = camera?.cameraInfo?.zoomState?.value ?: return
        val target = requested.coerceIn(info.minZoomRatio, info.maxZoomRatio)
        val start = currentZoom
        ValueAnimator.ofFloat(start, target).apply {
            duration = 260
            interpolator = DecelerateInterpolator()
            addUpdateListener { setZoom(it.animatedValue as Float) }
            start()
        }
    }

    private fun setZoom(value: Float) {
        val info = camera?.cameraInfo?.zoomState?.value ?: return
        currentZoom = value.coerceIn(info.minZoomRatio, info.maxZoomRatio)
        camera?.cameraControl?.setZoomRatio(currentZoom)
        updateZoomButtons()
    }

    private fun updateZoomButtons() {
        if (!::zoomRow.isInitialized) return
        val max = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 1f
        for (i in 0 until zoomRow.childCount) {
            val button = zoomRow.getChildAt(i) as TextView
            val requested = listOf(0.6f, 1f, 2f, 3f)[i]
            button.alpha = if (requested > max) 0.35f else 1f
        }
    }

    private fun toggleFlash() {
        flashOn = !flashOn
        camera?.cameraControl?.enableTorch(flashOn)
        flashButton.text = if (flashOn) "FLASH ON" else "FLASH OFF"
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = "MAXX_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.jpg"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MAXX Camera")
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(result: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@MainActivity, "Photo saved", Toast.LENGTH_SHORT).show()
                }
                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "Photo failed: ${exception.message}", Toast.LENGTH_LONG).show()
                }
            })
    }

    private fun toggleRecording() {
        val vc = videoCapture ?: return
        if (recording != null) {
            recording?.stop()
            recording = null
            captureButton.text = "●"
            return
        }
        val name = "MAXX_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MAXX Camera")
        }
        val output = MediaStoreOutputOptions.Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values).build()
        recording = vc.output.prepareRecording(this, output)
            .withAudioEnabled()
            .start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> captureButton.text = "■"
                    is VideoRecordEvent.Finalize -> {
                        recording = null
                        captureButton.text = "●"
                        if (!event.hasError()) Toast.makeText(this, "Video saved", Toast.LENGTH_SHORT).show()
                        else Toast.makeText(this, "Video failed", Toast.LENGTH_LONG).show()
                    }
                }
            }
    }

    private fun pill(textValue: String): TextView = label(textValue, 12f, Color.WHITE, true).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), 0, dp(8), 0)
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(0x66000000)
            cornerRadius = dp(22).toFloat()
            setStroke(dp(1), 0x66FFFFFF)
        }
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
