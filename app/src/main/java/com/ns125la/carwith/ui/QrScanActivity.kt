package com.ns125la.carwith.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.ns125la.carwith.databinding.ActivityQrScanBinding
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Offline QR scanner powered by CameraX + bundled ML Kit Barcode Scanning (no GMS required).
 * Designed for high-density / narrow-quiet-zone / backlit motorcycle TFT dashboard QR codes.
 */
class QrScanActivity : AppCompatActivity() {

    private lateinit var binding: ActivityQrScanBinding
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var barcodeScanner: BarcodeScanner

    private var camera: Camera? = null
    private var torchEnabled = false
    private val resultDelivered = AtomicBoolean(false)

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            decodeFromGalleryUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityQrScanBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val prompt = intent.getStringExtra(EXTRA_PROMPT)
        if (!prompt.isNullOrBlank()) {
            binding.tvPrompt.text = prompt
        }

        cameraExecutor = Executors.newSingleThreadExecutor()
        val scannerOptions = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        barcodeScanner = BarcodeScanning.getClient(scannerOptions)

        binding.btnClose.setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }

        binding.btnTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (!cam.cameraInfo.hasFlashUnit()) return@setOnClickListener
            torchEnabled = !torchEnabled
            cam.cameraControl.enableTorch(torchEnabled)
            binding.btnTorch.text = if (torchEnabled) "关闭手电筒" else "手电筒"
        }

        binding.btnPickGallery.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        setupPreviewGestures()
        startCamera()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupPreviewGestures() {
        val scaleDetector = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return false
                    val zoomState = cam.cameraInfo.zoomState.value ?: return false
                    val nextZoom = (zoomState.zoomRatio * detector.scaleFactor)
                        .coerceIn(zoomState.minZoomRatio, zoomState.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(nextZoom)
                    return true
                }
            }
        )

        binding.previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (!scaleDetector.isInProgress && event.action == MotionEvent.ACTION_UP) {
                val cam = camera ?: return@setOnTouchListener true
                val point = binding.previewView.meteringPointFactory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(
                    point,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                )
                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                    .build()
                cam.cameraControl.startFocusAndMetering(action)
            }
            true
        }
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = runCatching { providerFuture.get() }.getOrElse { err ->
                Toast.makeText(this, "无法打开相机：${err.message}", Toast.LENGTH_LONG).show()
                finish()
                return@addListener
            }

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.previewView.surfaceProvider)
            }

            // Prefer 1280x720+ frames so dense 53x53 (170+ char) dashboard QR modules remain crisp
            val resolutionSelector = ResolutionSelector.Builder()
                .setResolutionStrategy(
                    ResolutionStrategy(
                        Size(1280, 720),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                    )
                )
                .build()

            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor, ::analyzeImageProxy)
                }

            try {
                cameraProvider.unbindAll()
                val boundCamera = cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
                camera = boundCamera
                if (!boundCamera.cameraInfo.hasFlashUnit()) {
                    binding.btnTorch.visibility = View.GONE
                }
            } catch (e: Exception) {
                Toast.makeText(this, "相机初始化失败：${e.message}", Toast.LENGTH_LONG).show()
                finish()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun analyzeImageProxy(imageProxy: ImageProxy) {
        if (resultDelivered.get()) {
            imageProxy.close()
            return
        }
        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }
        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        barcodeScanner.process(inputImage)
            .addOnSuccessListener { barcodes ->
                val raw = barcodes.firstNotNullOfOrNull { it.rawValue?.takeIf(String::isNotBlank) }
                if (raw != null) {
                    deliverResult(raw)
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun decodeFromGalleryUri(uri: Uri) {
        val directImage = runCatching { InputImage.fromFilePath(this, uri) }.getOrNull()
        if (directImage == null) {
            Toast.makeText(this, "无法读取所选图片", Toast.LENGTH_SHORT).show()
            return
        }
        barcodeScanner.process(directImage)
            .addOnSuccessListener { barcodes ->
                val raw = barcodes.firstNotNullOfOrNull { it.rawValue?.takeIf(String::isNotBlank) }
                if (raw != null) {
                    deliverResult(raw)
                } else {
                    // Retry with white quiet-zone padding for edge-cropped dashboard screenshots
                    decodeFromGalleryWithPadding(uri)
                }
            }
            .addOnFailureListener {
                decodeFromGalleryWithPadding(uri)
            }
    }

    private fun decodeFromGalleryWithPadding(uri: Uri) {
        val bitmap = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val src = ImageDecoder.createSource(contentResolver, uri)
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } else {
                @Suppress("DEPRECATION")
                MediaStore.Images.Media.getBitmap(contentResolver, uri)
            }
        }.getOrNull()

        if (bitmap == null) {
            Toast.makeText(this, "未在图片中识别到二维码", Toast.LENGTH_SHORT).show()
            return
        }

        val pad = (minOf(bitmap.width, bitmap.height) * 0.12f).toInt().coerceAtLeast(32)
        val padded = Bitmap.createBitmap(
            bitmap.width + pad * 2,
            bitmap.height + pad * 2,
            Bitmap.Config.ARGB_8888
        )
        Canvas(padded).apply {
            drawColor(Color.WHITE)
            drawBitmap(bitmap, pad.toFloat(), pad.toFloat(), null)
        }
        if (padded !== bitmap) {
            bitmap.recycle()
        }

        barcodeScanner.process(InputImage.fromBitmap(padded, 0))
            .addOnSuccessListener { barcodes ->
                val raw = barcodes.firstNotNullOfOrNull { it.rawValue?.takeIf(String::isNotBlank) }
                if (raw != null) {
                    deliverResult(raw)
                } else {
                    Toast.makeText(this, "未在图片中识别到二维码", Toast.LENGTH_SHORT).show()
                }
            }
            .addOnFailureListener {
                Toast.makeText(this, "图片识码失败，请重试", Toast.LENGTH_SHORT).show()
            }
            .addOnCompleteListener {
                padded.recycle()
            }
    }

    private fun deliverResult(raw: String) {
        if (!resultDelivered.compareAndSet(false, true)) return
        runOnUiThread {
            setResult(RESULT_OK, Intent().putExtra(EXTRA_QR_RESULT, raw))
            finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { barcodeScanner.close() }
        cameraExecutor.shutdown()
    }

    companion object {
        const val EXTRA_QR_RESULT = "extra_qr_result"
        const val EXTRA_PROMPT = "extra_prompt"

        fun createIntent(context: Context, prompt: String? = null): Intent {
            return Intent(context, QrScanActivity::class.java).apply {
                if (!prompt.isNullOrBlank()) {
                    putExtra(EXTRA_PROMPT, prompt)
                }
            }
        }
    }
}
