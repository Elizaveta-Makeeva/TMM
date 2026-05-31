package ru.makeeva.crydetector.analysis

import ru.makeeva.crydetector.model.CalibrationBaseline
import ru.makeeva.crydetector.model.CryingState
import ru.makeeva.crydetector.model.FacialMetrics

/**
 * Sliding-window state machine с персональной калибровкой.
 *
 * Все пороги AU — относительные (дельта от нейтрального базиса конкретного человека).
 * Это решает проблему морфологически «грустных» лиц: у людей с маленьким EAR
 * или сближенными бровями от природы — теперь не будет ложных срабатываний.
 */
class CryingStateDetector(
    private val windowMs: Long = 3_000L,
    private val sobbingWindowMs: Long = 4_000L,
) {
    private var baseline = CalibrationBaseline()

    fun setBaseline(b: CalibrationBaseline) {
        baseline = b
        reset()
    }

    // ── Дельта-пороги (не зависят от формы лица) ────────────────────────────

    /** Насколько бровная дистанция должна упасть ниже нейтрали, чтобы AU4 считался активным. */
    private val BROW_DELTA_THR = 0.035f
    /** Насколько EAR должен упасть ниже нейтрали (прищур). */
    private val EAR_DELTA_THR = 0.030f
    /** Насколько опускание губ должно вырасти выше нейтрали. */
    private val LIP_DELTA_THR = 0.006f

    /** Доля кадров в окне, в которых AU должен быть активен, чтобы считаться активным. */
    private val AU_ACTIVE_FRACTION = 0.40f

    private val MIN_DISTRESS_MS = 500L
    private val MIN_CRYING_MS   = 1_000L

    private val SOBBING_MIN_PEAKS     = 4
    private val SOBBING_MIN_AMPLITUDE = 0.007f

    // ── Буферы ──────────────────────────────────────────────────────────────

    private val metricsWindow = ArrayDeque<FacialMetrics>(128)
    private val noseTipWindow  = ArrayDeque<Pair<Long, Float>>(256)

    // ── Публичный API ────────────────────────────────────────────────────────

    fun update(metrics: FacialMetrics): CryingState {
        val now = metrics.timestamp
        metricsWindow.addLast(metrics)
        noseTipWindow.addLast(now to metrics.noseTipY)
        evictOld(now)

        if (metricsWindow.isEmpty()) return CryingState.CALM

        val windowDuration = now - metricsWindow.first().timestamp

        // Дельта-активность: насколько текущий кадр отличается от нейтрального базиса
        val browActive = activeFrameFraction {
            baseline.neutralBrowDist - it.normalizedBrowDistance > BROW_DELTA_THR
        }
        val eyeActive = activeFrameFraction {
            baseline.neutralEAR - it.avgEAR > EAR_DELTA_THR
        }
        val lipActive = activeFrameFraction {
            it.lipCornerDepression - baseline.neutralLipDep > LIP_DELTA_THR
        }
        val activeAuCount = listOf(browActive, eyeActive, lipActive)
            .count { it >= AU_ACTIVE_FRACTION }

        return when {
            activeAuCount >= 2
                    && windowDuration >= MIN_CRYING_MS
                    && detectSobbingOscillation() -> CryingState.SOBBING

            activeAuCount >= 1
                    && windowDuration >= MIN_CRYING_MS -> CryingState.CRYING

            activeAuCount >= 1
                    && windowDuration >= MIN_DISTRESS_MS -> CryingState.DISTRESS

            else -> CryingState.CALM
        }
    }

    fun reset() {
        metricsWindow.clear()
        noseTipWindow.clear()
    }

    // ── Вспомогательные ──────────────────────────────────────────────────────

    private fun evictOld(nowMs: Long) {
        while (metricsWindow.isNotEmpty() && nowMs - metricsWindow.first().timestamp > windowMs)
            metricsWindow.removeFirst()
        while (noseTipWindow.isNotEmpty() && nowMs - noseTipWindow.first().first > sobbingWindowMs)
            noseTipWindow.removeFirst()
    }

    private fun activeFrameFraction(predicate: (FacialMetrics) -> Boolean): Float =
        if (metricsWindow.isEmpty()) 0f
        else metricsWindow.count(predicate).toFloat() / metricsWindow.size

    private fun detectSobbingOscillation(): Boolean {
        if (noseTipWindow.size < 15) return false
        val raw = noseTipWindow.map { it.second }
        if (raw.max() - raw.min() < SOBBING_MIN_AMPLITUDE) return false
        return countAlternatingPeaks(movingAverage(raw, 5)) >= SOBBING_MIN_PEAKS
    }

    private fun movingAverage(values: List<Float>, k: Int): List<Float> {
        val half = k / 2
        return values.indices.map { i ->
            val lo = maxOf(0, i - half)
            val hi = minOf(values.lastIndex, i + half)
            values.subList(lo, hi + 1).average().toFloat()
        }
    }

    private fun countAlternatingPeaks(s: List<Float>): Int {
        if (s.size < 3) return 0
        var peaks = 0; var lastIdx = -4
        for (i in 1 until s.lastIndex) {
            val peak = s[i] > s[i-1] && s[i] > s[i+1]
            val valley = s[i] < s[i-1] && s[i] < s[i+1]
            if ((peak || valley) && i - lastIdx >= 3) { peaks++; lastIdx = i }
        }
        return peaks
    }
}
