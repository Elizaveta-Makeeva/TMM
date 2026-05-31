package ru.makeeva.crydetector.analysis

/**
 * Canonical indices into the MediaPipe FaceLandmarker 468-point mesh.
 * Reference: https://developers.google.com/mediapipe/solutions/vision/face_landmarker
 */
object LandmarkIndices {

    // ── Eyebrows ────────────────────────────────────────────────────────────
    // Inner corners — closest to nose bridge (AU4: Brow Lowerer / Corrugator)
    const val LEFT_BROW_INNER = 107
    const val RIGHT_BROW_INNER = 336

    // ── Left eye (EAR: Eye Aspect Ratio) ────────────────────────────────────
    // Horizontal axis
    const val L_EYE_OUTER = 33
    const val L_EYE_INNER = 133
    // Vertical axis — two pairs for robustness
    const val L_EYE_TOP_A = 160  // upper-outer
    const val L_EYE_TOP_B = 158  // upper-inner
    const val L_EYE_BOT_A = 144  // lower-outer
    const val L_EYE_BOT_B = 153  // lower-inner

    // ── Right eye (EAR) ─────────────────────────────────────────────────────
    const val R_EYE_OUTER = 263
    const val R_EYE_INNER = 362
    const val R_EYE_TOP_A = 385
    const val R_EYE_TOP_B = 387
    const val R_EYE_BOT_A = 380
    const val R_EYE_BOT_B = 373

    // ── Mouth ────────────────────────────────────────────────────────────────
    const val MOUTH_LEFT_CORNER = 61
    const val MOUTH_RIGHT_CORNER = 291
    const val MOUTH_UPPER_CENTER = 13   // upper lip midpoint
    const val MOUTH_LOWER_CENTER = 14   // lower lip midpoint

    // ── Nose ────────────────────────────────────────────────────────────────
    const val NOSE_TIP = 1   // tracks head Y for sobbing oscillation
}
