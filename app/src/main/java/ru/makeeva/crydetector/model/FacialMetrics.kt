package ru.makeeva.crydetector.model

data class FacialMetrics(
    val normalizedBrowDistance: Float,
    val leftEAR: Float,
    val rightEAR: Float,
    val avgEAR: Float,
    val lipCornerDepression: Float,
    val mouthAsymmetry: Float,
    val noseTipY: Float,
    val cryScore: Float,
    val timestamp: Long,
    val inferenceMs: Long,
)

/** Индивидуальный базис нейтрального лица — снимается при калибровке. */
data class CalibrationBaseline(
    val neutralBrowDist: Float = 0.45f,
    val neutralEAR: Float = 0.30f,
    val neutralLipDep: Float = 0.00f,
)

enum class AppPhase { CALIBRATING, DETECTING }

enum class CryingState(val label: String, val colorHex: String) {
    CALM("СПОКОЕН", "#4CAF50"),
    DISTRESS("СТРЕСС", "#FF9800"),
    CRYING("ПЛАЧЕТ", "#F44336"),
    SOBBING("РЫДАЕТ", "#9C27B0"),
}

data class UiState(
    val appPhase: AppPhase = AppPhase.CALIBRATING,
    val calibrationProgress: Float = 0f,   // 0.0 – 1.0
    val calibrationHasFace: Boolean = false,
    val isFaceDetected: Boolean = false,
    val cryingState: CryingState = CryingState.CALM,
    val metrics: FacialMetrics? = null,
    val baseline: CalibrationBaseline = CalibrationBaseline(),
    val fps: Float = 0f,
    val inferenceMs: Long = 0L,
)
