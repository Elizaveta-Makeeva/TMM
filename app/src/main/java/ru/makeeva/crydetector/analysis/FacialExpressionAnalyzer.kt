package ru.makeeva.crydetector.analysis

import com.google.mediapipe.tasks.components.containers.NormalizedLandmark
import ru.makeeva.crydetector.analysis.LandmarkIndices as L
import ru.makeeva.crydetector.model.FacialMetrics
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Stateless geometry engine.  All inputs and outputs are pure values — no
 * Android framework dependencies so the math can be unit-tested in isolation.
 *
 * Coordinate system: MediaPipe NormalizedLandmark uses [0,1] with origin at
 * top-left, +X right, +Y down (image space, not world space).
 */
object FacialExpressionAnalyzer {

    // ── Calibration thresholds ───────────────────────────────────────────────
    // These are population averages; true calibration would require a neutral
    // baseline per user session, but these values work well empirically.

    /** Neutral inter-brow distance / IPD.  Decreases when brows furrow (AU4). */
    private const val BROW_NEUTRAL = 0.45f
    /** Score saturates at this brow distance (≈ strong but realistic furrow). */
    private const val BROW_MAX_FURROW = 0.24f

    /** Open-eye EAR baseline.  EAR decreases when eyes squint (AU43/44). */
    private const val EAR_OPEN = 0.32f
    /** Score saturates at this EAR (partial squint, not full closure). */
    private const val EAR_SQUINT_MIN = 0.15f

    /** Lip depression / IPD at which score saturates — lowered for sensitivity. */
    private const val LIP_DEPRESS_MAX = 0.035f

    // ── Public API ───────────────────────────────────────────────────────────

    /**
     * Run the full AU analysis on one frame's landmark list.
     * Returns null if the landmark list is too short or the face is too small.
     */
    fun analyze(
        landmarks: List<NormalizedLandmark>,
        timestamp: Long,
        inferenceMs: Long,
    ): FacialMetrics? {
        if (landmarks.size < 468) return null

        // Inter-pupillary distance (IPD) is the normalization baseline so that
        // all distances are scale-invariant (works at 30 cm or 1.5 m from camera).
        val ipd = interPupillaryDistance(landmarks)
        if (ipd < 0.02f) return null          // face too small / partially off-screen

        val normalizedBrowDist = normalizedBrowDistance(landmarks, ipd)
        val leftEAR = eyeAspectRatio(
            landmarks,
            outer = L.L_EYE_OUTER, inner = L.L_EYE_INNER,
            topA = L.L_EYE_TOP_A, topB = L.L_EYE_TOP_B,
            botA = L.L_EYE_BOT_A, botB = L.L_EYE_BOT_B,
        )
        val rightEAR = eyeAspectRatio(
            landmarks,
            outer = L.R_EYE_OUTER, inner = L.R_EYE_INNER,
            topA = L.R_EYE_TOP_A, topB = L.R_EYE_TOP_B,
            botA = L.R_EYE_BOT_A, botB = L.R_EYE_BOT_B,
        )
        val avgEAR = (leftEAR + rightEAR) / 2f
        val (lipDep, mouthAsym) = lipMetrics(landmarks, ipd)
        val cryScore = compositeCryScore(normalizedBrowDist, avgEAR, lipDep)

        return FacialMetrics(
            normalizedBrowDistance = normalizedBrowDist,
            leftEAR = leftEAR,
            rightEAR = rightEAR,
            avgEAR = avgEAR,
            lipCornerDepression = lipDep,
            mouthAsymmetry = mouthAsym,
            noseTipY = landmarks[L.NOSE_TIP].y(),
            cryScore = cryScore,
            timestamp = timestamp,
            inferenceMs = inferenceMs,
        )
    }

    // ── Metric functions ─────────────────────────────────────────────────────

    /**
     * IPD = distance between the centres of both eyes.
     * Eye centre = midpoint of outer and inner canthus landmarks.
     *
     *   leftCentre  = mid(L_EYE_OUTER, L_EYE_INNER)
     *   rightCentre = mid(R_EYE_OUTER, R_EYE_INNER)
     *   IPD         = ||leftCentre – rightCentre||
     */
    private fun interPupillaryDistance(lm: List<NormalizedLandmark>): Float {
        val lx = (lm[L.L_EYE_OUTER].x() + lm[L.L_EYE_INNER].x()) / 2f
        val ly = (lm[L.L_EYE_OUTER].y() + lm[L.L_EYE_INNER].y()) / 2f
        val rx = (lm[L.R_EYE_OUTER].x() + lm[L.R_EYE_INNER].x()) / 2f
        val ry = (lm[L.R_EYE_OUTER].y() + lm[L.R_EYE_INNER].y()) / 2f
        return dist(lx, ly, rx, ry)
    }

    /**
     * Normalized inter-brow distance:
     *   browDist_norm = ||BROW_INNER_L – BROW_INNER_R|| / IPD
     *
     * Neutral ≈ 0.40–0.48.  When brows furrow (AU4) → drops toward 0.20.
     */
    private fun normalizedBrowDistance(lm: List<NormalizedLandmark>, ipd: Float): Float {
        val raw = dist(
            lm[L.LEFT_BROW_INNER].x(), lm[L.LEFT_BROW_INNER].y(),
            lm[L.RIGHT_BROW_INNER].x(), lm[L.RIGHT_BROW_INNER].y(),
        )
        return raw / ipd
    }

    /**
     * Eye Aspect Ratio (Soukupová & Čech, 2016):
     *   EAR = (||topA – botA|| + ||topB – botB||) / (2 · ||outer – inner||)
     *
     * Open eye ≈ 0.25–0.35.  Squint (AU43/44) ≈ 0.12–0.22.  Fully closed < 0.10.
     * We use the range [EAR_SQUINT_MIN, EAR_OPEN] to detect the characteristic
     * partial closure of emotional crying (not full closure as in blinking).
     */
    private fun eyeAspectRatio(
        lm: List<NormalizedLandmark>,
        outer: Int, inner: Int,
        topA: Int, topB: Int,
        botA: Int, botB: Int,
    ): Float {
        val v1 = dist(lm[topA].x(), lm[topA].y(), lm[botA].x(), lm[botA].y())
        val v2 = dist(lm[topB].x(), lm[topB].y(), lm[botB].x(), lm[botB].y())
        val h  = dist(lm[outer].x(), lm[outer].y(), lm[inner].x(), lm[inner].y())
        return if (h < 1e-4f) 0f else (v1 + v2) / (2f * h)
    }

    /**
     * Lip corner depression (AU15 — Lip Corner Depressor):
     *   mouthCenterY = (UPPER_CENTER.y + LOWER_CENTER.y) / 2
     *   depressionL  = (LEFT_CORNER.y  – mouthCenterY) / IPD
     *   depressionR  = (RIGHT_CORNER.y – mouthCenterY) / IPD
     *   lipDep       = (depressionL + depressionR) / 2
     *
     * In image space +Y is down, so a positive value means corners are BELOW
     * the mouth centre — i.e., pulled downward as in crying.
     *
     * Also returns mouth asymmetry |cornerL.y – cornerR.y| / IPD which fires
     * during the uneven, trembling mouth shape common in pre-cry distress.
     */
    private fun lipMetrics(lm: List<NormalizedLandmark>, ipd: Float): Pair<Float, Float> {
        val centerY = (lm[L.MOUTH_UPPER_CENTER].y() + lm[L.MOUTH_LOWER_CENTER].y()) / 2f
        val depL = (lm[L.MOUTH_LEFT_CORNER].y()  - centerY) / ipd
        val depR = (lm[L.MOUTH_RIGHT_CORNER].y() - centerY) / ipd
        val depression = (depL + depR) / 2f
        val asymmetry  = abs(lm[L.MOUTH_LEFT_CORNER].y() - lm[L.MOUTH_RIGHT_CORNER].y()) / ipd
        return Pair(depression, asymmetry)
    }

    // ── Composite score ──────────────────────────────────────────────────────

    /**
     * Weighted combination of the three main AU sub-scores → [0.0, 1.0].
     *
     * Each sub-score is a linear ramp from 0 (feature absent) to 1 (feature
     * at maximum expected intensity):
     *
     *   browScore = clamp((NEUTRAL – browDist) / (NEUTRAL – MAX_FURROW), 0, 1)
     *   earScore  = clamp((OPEN – avgEAR)      / (OPEN – SQUINT_MIN),   0, 1)
     *   lipScore  = clamp(lipDep               / LIP_MAX,               0, 1)
     *
     * Weights: brow furrow is the most reliable single predictor (0.40),
     * eye squint second (0.35), lip depression third (0.25).
     */
    fun compositeCryScore(
        normalizedBrowDist: Float,
        avgEAR: Float,
        lipDep: Float,
    ): Float {
        val browScore = ((BROW_NEUTRAL - normalizedBrowDist) / (BROW_NEUTRAL - BROW_MAX_FURROW)).coerceIn(0f, 1f)
        val earScore  = ((EAR_OPEN    - avgEAR)             / (EAR_OPEN     - EAR_SQUINT_MIN)).coerceIn(0f, 1f)
        val lipScore  = (lipDep / LIP_DEPRESS_MAX).coerceIn(0f, 1f)
        return (browScore * 0.40f + earScore * 0.35f + lipScore * 0.25f).coerceIn(0f, 1f)
    }

    // ── Utilities ────────────────────────────────────────────────────────────

    private fun dist(x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1
        return sqrt(dx * dx + dy * dy)
    }
}
