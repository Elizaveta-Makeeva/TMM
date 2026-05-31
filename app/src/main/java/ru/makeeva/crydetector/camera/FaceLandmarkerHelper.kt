package ru.makeeva.crydetector.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarkerResult
import ru.makeeva.crydetector.analysis.FacialExpressionAnalyzer
import ru.makeeva.crydetector.model.FacialMetrics
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class FaceLandmarkerHelper(
    private val context: Context,
    val onResult: (FacialMetrics?) -> Unit,
    val onError: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    companion object {
        private const val TAG = "FaceLandmarkerHelper"
        private const val MODEL_ASSET = "face_landmarker.task"
        private const val FRAME_INTERVAL_MS = 33L
    }

    private var landmarker: FaceLandmarker? = null
    private val ready = AtomicBoolean(false)
    private val lastFrameMs = AtomicLong(0L)
    private val sendTimestampMs = AtomicLong(0L)

    init { setup() }

    // ── Initialisation ───────────────────────────────────────────────────────

    private fun setup() {
        // 1. Verify the model file exists before even trying to load
        if (!modelFileExists()) {
            val msg = "Model file '$MODEL_ASSET' not found in assets/. " +
                    "Download it from: https://storage.googleapis.com/mediapipe-models/" +
                    "face_landmarker/face_landmarker/float16/1/face_landmarker.task"
            Log.e(TAG, msg)
            onError(msg)
            return
        }

        // 2. Try GPU first (Samsung NPU is exposed as GPU delegate), fall back to CPU
        for (delegate in listOf(Delegate.GPU, Delegate.CPU)) {
            try {
                Log.d(TAG, "Trying delegate: $delegate")

                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath(MODEL_ASSET)
                    .setDelegate(delegate)
                    .build()

                val options = FaceLandmarker.FaceLandmarkerOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumFaces(1)
                    .setMinFaceDetectionConfidence(0.5f)
                    .setMinFacePresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .setOutputFaceBlendshapes(false)
                    .setOutputFacialTransformationMatrixes(false)
                    .setResultListener(::handleResult)
                    .setErrorListener { err: RuntimeException ->
                        Log.e(TAG, "Runtime error: ${err.message}", err)
                        onError(err.message ?: "MediaPipe runtime error")
                    }
                    .build()

                landmarker = FaceLandmarker.createFromOptions(context, options)
                ready.set(true)
                Log.i(TAG, "FaceLandmarker ready with delegate: $delegate")
                break

            } catch (e: Exception) {
                Log.w(TAG, "Delegate $delegate failed: ${e.message}")
                if (delegate == Delegate.CPU) {
                    val msg = "FaceLandmarker failed on all delegates: ${e.message}"
                    Log.e(TAG, msg, e)
                    onError(msg)
                }
            }
        }
    }

    private fun modelFileExists(): Boolean = try {
        context.assets.open(MODEL_ASSET).close()
        true
    } catch (e: Exception) {
        false
    }

    // ── ImageAnalysis.Analyzer ───────────────────────────────────────────────

    override fun analyze(imageProxy: ImageProxy) {
        if (!ready.get()) {
            imageProxy.close()
            return
        }

        val now = SystemClock.uptimeMillis()
        if (now - lastFrameMs.get() < FRAME_INTERVAL_MS) {
            imageProxy.close()
            return
        }
        lastFrameMs.set(now)

        val bitmap = imageProxy.toPortraitBitmap()
        imageProxy.close()

        if (bitmap == null) {
            Log.w(TAG, "Bitmap conversion returned null — check image format")
            return
        }

        val mpImage = BitmapImageBuilder(bitmap).build()
        sendTimestampMs.set(now)
        landmarker?.detectAsync(mpImage, now)
    }

    // ── Result handler ───────────────────────────────────────────────────────

    private fun handleResult(result: FaceLandmarkerResult, @Suppress("UNUSED_PARAMETER") unused: MPImage) {
        val inferenceMs = SystemClock.uptimeMillis() - sendTimestampMs.get()
        val faces = result.faceLandmarks()

        if (faces.isNullOrEmpty()) {
            onResult(null)
            return
        }

        val metrics = FacialExpressionAnalyzer.analyze(
            landmarks = faces[0],
            timestamp = SystemClock.uptimeMillis(),
            inferenceMs = inferenceMs,
        )
        onResult(metrics)
    }

    // ── Resource management ──────────────────────────────────────────────────

    fun close() {
        ready.set(false)
        landmarker?.close()
        landmarker = null
    }

    // ── Bitmap conversion ────────────────────────────────────────────────────

    private fun ImageProxy.toPortraitBitmap(): Bitmap? {
        return try {
            val plane = planes[0]
            val rowStride   = plane.rowStride
            val pixelStride = plane.pixelStride     // 4 for RGBA_8888
            val paddedWidth = rowStride / pixelStride

            val raw = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888)
            raw.copyPixelsFromBuffer(plane.buffer)

            val cropped = if (paddedWidth != width) {
                Bitmap.createBitmap(raw, 0, 0, width, height).also { raw.recycle() }
            } else raw

            val rotationDeg = imageInfo.rotationDegrees.toFloat()
            if (rotationDeg == 0f) return cropped

            val matrix = Matrix().apply { postRotate(rotationDeg) }
            Bitmap.createBitmap(cropped, 0, 0, cropped.width, cropped.height, matrix, true)
                .also { cropped.recycle() }
        } catch (e: Exception) {
            Log.e(TAG, "Bitmap conversion failed: ${e.message}", e)
            null
        }
    }
}
