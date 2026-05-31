package ru.makeeva.crydetector.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import ru.makeeva.crydetector.camera.FaceLandmarkerHelper
import ru.makeeva.crydetector.databinding.ActivityMainBinding
import ru.makeeva.crydetector.model.AppPhase
import ru.makeeva.crydetector.model.CalibrationBaseline
import ru.makeeva.crydetector.model.CryingState
import ru.makeeva.crydetector.model.UiState
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()

    private lateinit var cameraExecutor: ExecutorService
    private var landmarkerHelper: FaceLandmarkerHelper? = null

    companion object {
        private const val TAG = "MainActivity"
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) bindCamera() else finish()
    }

    // ── Lifecycle ────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        cameraExecutor = Executors.newSingleThreadExecutor()
        ensureCameraPermission()
        observeUiState()

        binding.btnRecalibrate.setOnClickListener { viewModel.recalibrate() }
    }

    override fun onDestroy() {
        super.onDestroy()
        landmarkerHelper?.close()
        cameraExecutor.shutdownNow()
    }

    // ── Разрешение камеры ────────────────────────────────────────────────────

    private fun ensureCameraPermission() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA)
            == PackageManager.PERMISSION_GRANTED
        ) {
            bindCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    // ── Инициализация камеры ─────────────────────────────────────────────────

    private fun bindCamera() {
        landmarkerHelper = FaceLandmarkerHelper(
            context = applicationContext,
            onResult = viewModel::onFacialMetrics,
            onError = { message ->
                Log.e(TAG, "FaceLandmarker error: $message")
                runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
            },
        )

        ProcessCameraProvider.getInstance(this).addListener({
            val provider = ProcessCameraProvider.getInstance(this).get()

            val preview = Preview.Builder()
                .build()
                .also { it.surfaceProvider = binding.previewView.surfaceProvider }

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also { it.setAnalyzer(cameraExecutor, landmarkerHelper!!) }

            try {
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, preview, analysis)
                Log.i(TAG, "Camera bound successfully")
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed: ${e.message}", e)
                Toast.makeText(this, "Ошибка камеры: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ── Наблюдение за состоянием ─────────────────────────────────────────────

    private fun observeUiState() {
        lifecycleScope.launch {
            viewModel.uiState.collectLatest { state ->
                when (state.appPhase) {
                    AppPhase.CALIBRATING -> renderCalibration(state)
                    AppPhase.DETECTING   -> {
                        binding.layoutCalibration.visibility = View.GONE
                        renderStatus(state)
                        renderMetrics(state)
                    }
                }
            }
        }
    }

    // ── UI калибровки ────────────────────────────────────────────────────────

    private fun renderCalibration(state: UiState) {
        binding.layoutCalibration.visibility = View.VISIBLE

        binding.pbCalibration.progress = (state.calibrationProgress * 100).toInt()

        binding.tvCalibrationStatus.text = when {
            !state.calibrationHasFace -> "Ожидание лица..."
            state.calibrationProgress < 1f -> {
                val sec = ((1f - state.calibrationProgress) * 3 + 0.5f).toInt()
                "Идёт калибровка... $sec с"
            }
            else -> "Готово!"
        }
    }

    // ── UI детекции ──────────────────────────────────────────────────────────

    private fun renderStatus(state: UiState) {
        binding.tvStatus.text = state.cryingState.label
        binding.tvStatus.backgroundTintList =
            ColorStateList.valueOf(Color.parseColor(state.cryingState.colorHex))

        val faceColor = if (state.isFaceDetected) Color.parseColor("#69F0AE") else Color.parseColor("#FF5252")
        binding.tvFaceStatus.text = if (state.isFaceDetected) "● Лицо найдено" else "● Лицо не найдено"
        binding.tvFaceStatus.setTextColor(faceColor)
    }

    private fun renderMetrics(state: UiState) {
        val m  = state.metrics
        val bl = state.baseline

        // Прогресс-бары показывают ОТКЛОНЕНИЕ от нейтрального базиса (0% = норма, 100% = максимум)
        val browScore = deltaNorm(if (m != null) bl.neutralBrowDist - m.normalizedBrowDistance else 0f, 0.14f)
        binding.pbBrow.progress  = (browScore * 100).toInt()
        binding.tvBrowValue.text = if (m != null) "%.2f".format(m.normalizedBrowDistance) else "--"

        val earScore = deltaNorm(if (m != null) bl.neutralEAR - m.avgEAR else 0f, 0.10f)
        binding.pbEar.progress  = (earScore * 100).toInt()
        binding.tvEarValue.text = if (m != null) "%.2f".format(m.avgEAR) else "--"

        val lipScore = deltaNorm(if (m != null) m.lipCornerDepression - bl.neutralLipDep else 0f, 0.035f)
        binding.pbLip.progress  = (lipScore * 100).toInt()
        binding.tvLipValue.text = if (m != null) "%.3f".format(m.lipCornerDepression) else "--"

        val cryPct = ((browScore * 0.40f + earScore * 0.35f + lipScore * 0.25f) * 100).toInt()
        binding.pbCryScore.progress = cryPct
        binding.tvCryScore.text     = "$cryPct%"

        binding.tvStats.text = "FPS: ${"%.1f".format(state.fps)}  |  Обработка: ${state.inferenceMs} мс"
    }

    /** Нормализует дельту в [0, 1]: 0 — нейтраль, 1 — максимальное отклонение. */
    private fun deltaNorm(delta: Float, maxDelta: Float): Float =
        (delta / maxDelta).coerceIn(0f, 1f)
}
