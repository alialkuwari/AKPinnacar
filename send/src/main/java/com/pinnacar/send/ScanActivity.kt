package com.pinnacar.send

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Size
import android.widget.Button
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-app QR scanner for `pinnacar://pair#…` (ZXing + CameraX).
 * CameraX owns open/close with the Activity lifecycle — avoids Camera1 stuck-lens bugs.
 */
class ScanActivity : ComponentActivity() {
    private lateinit var previewView: PreviewView
    private val finished = AtomicBoolean(false)
    private val decoding = AtomicBoolean(false)
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private var cameraProvider: ProcessCameraProvider? = null
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true
            )
        )
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) bindCamera()
        else {
            Toast.makeText(this, R.string.scan_camera_denied, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_scan)
        previewView = findViewById(R.id.preview)
        findViewById<Button>(R.id.scanCancel).setOnClickListener {
            finished.set(true)
            finish()
        }
        when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED -> bindCamera()
            else -> permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onDestroy() {
        finished.set(true)
        analysisExecutor.shutdown()
        cameraProvider?.unbindAll()
        super.onDestroy()
    }

    private fun bindCamera() {
        if (finished.get()) return
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (finished.get() || isFinishing) return@addListener
            try {
                val provider = future.get()
                cameraProvider = provider
                provider.unbindAll()

                val preview = Preview.Builder().build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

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
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                    .also { useCase ->
                        useCase.setAnalyzer(analysisExecutor) { proxy ->
                            analyzeFrame(proxy)
                        }
                    }

                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    analysis
                )
            } catch (_: Exception) {
                Toast.makeText(this, R.string.scan_camera_error, Toast.LENGTH_LONG).show()
                finish()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun analyzeFrame(proxy: androidx.camera.core.ImageProxy) {
        if (finished.get()) {
            proxy.close()
            return
        }
        if (!decoding.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        try {
            val plane = proxy.planes.firstOrNull() ?: return
            val buffer = plane.buffer.duplicate()
            buffer.rewind()
            val rowStride = plane.rowStride
            val width = proxy.width
            val height = proxy.height
            val data = ByteArray(width * height)
            // Dense Y copy — rowStride often exceeds width on CameraX frames.
            if (rowStride == width) {
                val n = data.size.coerceAtMost(buffer.remaining())
                buffer.get(data, 0, n)
            } else {
                val row = ByteArray(rowStride)
                var out = 0
                for (y in 0 until height) {
                    val toRead = rowStride.coerceAtMost(buffer.remaining())
                    if (toRead <= 0) break
                    buffer.get(row, 0, toRead)
                    System.arraycopy(row, 0, data, out, width.coerceAtMost(toRead))
                    out += width
                }
            }
            val source = PlanarYUVLuminanceSource(
                data, width, height, 0, 0, width, height, false
            )
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            val result = try {
                reader.decodeWithState(bitmap)
            } catch (_: Exception) {
                null
            } finally {
                reader.reset()
            }
            val text = result?.text?.trim().orEmpty()
            if (text.startsWith("pinnacar://pair") && finished.compareAndSet(false, true)) {
                runOnUiThread {
                    cameraProvider?.unbindAll()
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_PAIR_URI, text))
                    if (!isFinishing) finish()
                }
            }
        } finally {
            decoding.set(false)
            proxy.close()
        }
    }

    companion object {
        const val EXTRA_PAIR_URI = "pair_uri"
    }
}
