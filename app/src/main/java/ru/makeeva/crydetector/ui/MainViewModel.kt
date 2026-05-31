package ru.makeeva.crydetector.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import ru.makeeva.crydetector.analysis.CryingStateDetector
import ru.makeeva.crydetector.model.AppPhase
import ru.makeeva.crydetector.model.CalibrationBaseline
import ru.makeeva.crydetector.model.CryingState
import ru.makeeva.crydetector.model.FacialMetrics
import ru.makeeva.crydetector.model.UiState

class MainViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    private val detector = CryingStateDetector(windowMs = 3_000L, sobbingWindowMs = 4_000L)

    // ── Калибровка ───────────────────────────────────────────────────────────

    private val CALIBRATION_DURATION_MS = 3_000L

    private var appPhase = AppPhase.CALIBRATING
    private val calibrationBuffer = mutableListOf<FacialMetrics>()
    private var calibrationStartMs = 0L

    // ── FPS ──────────────────────────────────────────────────────────────────

    private var frameCount = 0L
    private var fpsWindowStart = System.currentTimeMillis()
    private var displayedFps = 0f

    // ── Публичный API ────────────────────────────────────────────────────────

    fun onFacialMetrics(metrics: FacialMetrics?) {
        viewModelScope.launch {
            tickFps()
            when (appPhase) {
                AppPhase.CALIBRATING -> calibrate(metrics)
                AppPhase.DETECTING   -> detect(metrics)
            }
        }
    }

    /** Перезапустить калибровку вручную (кнопка «Повторить»). */
    fun recalibrate() {
        appPhase = AppPhase.CALIBRATING
        calibrationBuffer.clear()
        calibrationStartMs = 0L
        detector.reset()
        _uiState.update { it.copy(appPhase = AppPhase.CALIBRATING, calibrationProgress = 0f) }
    }

    // ── Калибровка ───────────────────────────────────────────────────────────

    private fun calibrate(metrics: FacialMetrics?) {
        if (metrics == null) {
            calibrationStartMs = 0L
            calibrationBuffer.clear()
            _uiState.update { it.copy(isFaceDetected = false, calibrationProgress = 0f, calibrationHasFace = false) }
            return
        }

        val now = System.currentTimeMillis()
        if (calibrationStartMs == 0L) calibrationStartMs = now

        calibrationBuffer.add(metrics)
        val elapsed  = now - calibrationStartMs
        val progress = (elapsed.toFloat() / CALIBRATION_DURATION_MS).coerceIn(0f, 1f)

        _uiState.update { it.copy(calibrationProgress = progress, calibrationHasFace = true, isFaceDetected = true, fps = displayedFps) }

        if (elapsed >= CALIBRATION_DURATION_MS) finishCalibration()
    }

    private fun finishCalibration() {
        if (calibrationBuffer.isEmpty()) return

        val baseline = CalibrationBaseline(
            neutralBrowDist = calibrationBuffer.map { it.normalizedBrowDistance }.average().toFloat(),
            neutralEAR      = calibrationBuffer.map { it.avgEAR }.average().toFloat(),
            neutralLipDep   = calibrationBuffer.map { it.lipCornerDepression }.average().toFloat(),
        )

        detector.setBaseline(baseline)
        calibrationBuffer.clear()
        appPhase = AppPhase.DETECTING

        _uiState.update { it.copy(appPhase = AppPhase.DETECTING, calibrationProgress = 1f, baseline = baseline) }
    }

    // ── Детекция ─────────────────────────────────────────────────────────────

    private fun detect(metrics: FacialMetrics?) {
        if (metrics == null) {
            detector.reset()
            _uiState.update { it.copy(isFaceDetected = false, cryingState = CryingState.CALM, metrics = null, fps = displayedFps) }
            return
        }

        val state = detector.update(metrics)
        _uiState.update {
            it.copy(
                isFaceDetected = true,
                cryingState    = state,
                metrics        = metrics,
                fps            = displayedFps,
                inferenceMs    = metrics.inferenceMs,
            )
        }
    }

    // ── FPS ──────────────────────────────────────────────────────────────────

    private fun tickFps() {
        frameCount++
        val now     = System.currentTimeMillis()
        val elapsed = now - fpsWindowStart
        if (elapsed >= 1_000L) {
            displayedFps   = frameCount * 1_000f / elapsed
            frameCount     = 0
            fpsWindowStart = now
        }
    }

    override fun onCleared() {
        super.onCleared()
        detector.reset()
    }
}
