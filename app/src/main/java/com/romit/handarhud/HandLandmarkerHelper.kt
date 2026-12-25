package com.romit.handarhud

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult

data class HandLandmarkPoint(
    val x: Float,
    val y: Float,
    val z: Float
)

data class HandTrackingResult(
    val landmarks: List<HandLandmarkPoint>,
    val inferenceTimeMs: Long,
    val inputImageWidth: Int,
    val inputImageHeight: Int,
    val isMirrored: Boolean,
    val timestampMs: Long
)

class HandLandmarkerHelper(
    private val context: Context,
    private val listener: LandmarkerListener,
    private val minHandDetectionConfidence: Float = DEFAULT_CONFIDENCE,
    private val minHandPresenceConfidence: Float = DEFAULT_CONFIDENCE,
    private val minTrackingConfidence: Float = DEFAULT_CONFIDENCE,
    private val delegate: Delegate = Delegate.CPU
) {
    interface LandmarkerListener {
        fun onResults(result: HandTrackingResult)
        fun onError(errorMessage: String)
    }

    private val stateLock = Any()

    @Volatile
    private var isClosed = false

    private var handLandmarker: HandLandmarker? = null
    private var lastFrameTimestampMs = 0L

    // Reusable buffers to keep GC churn low during live streaming.
    private var rawBufferBitmap: Bitmap? = null
    private var packedRowBuffer: ByteBuffer? = null
    private var rowCopyArray: ByteArray? = null
    private val rotatedBitmaps = arrayOfNulls<Bitmap>(2)
    private var rotatedSlotIndex = 0
    private val transformMatrix = Matrix()

    @Volatile
    private var lastInputMirrored = true

    fun setup(): Boolean {
        synchronized(stateLock) {
            if (isClosed) return false
            if (handLandmarker != null) return true

            return try {
                val baseOptions = BaseOptions.builder()
                    .setModelAssetPath(MODEL_FILE_NAME)
                    .setDelegate(delegate)
                    .build()

                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(baseOptions)
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(minHandDetectionConfidence)
                    .setMinHandPresenceConfidence(minHandPresenceConfidence)
                    .setMinTrackingConfidence(minTrackingConfidence)
                    .setResultListener(this::returnLivestreamResult)
                    .setErrorListener(this::returnLivestreamError)
                    .build()

                handLandmarker = HandLandmarker.createFromOptions(context, options)
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to initialize HandLandmarker", e)
                listener.onError(e.message ?: "Failed to initialize HandLandmarker")
                false
            }
        }
    }

    /**
     * Converts a CameraX RGBA_8888 [ImageProxy] to an upright (and optionally front-camera
     * horizontally mirrored) Bitmap, submits it to MediaPipe LIVE_STREAM asynchronously,
     * and always closes [imageProxy].
     */
    fun detectLiveStream(imageProxy: ImageProxy, isFrontCamera: Boolean) {
        val frameBitmap: Bitmap?
        val frameTime: Long

        try {
            if (isClosed) return
            frameBitmap = imageProxyToTransformedBitmap(imageProxy, isFrontCamera)
            if (frameBitmap == null) return

            synchronized(stateLock) {
                if (isClosed) return
                val landmarker = handLandmarker ?: return
                val now = SystemClock.uptimeMillis()
                frameTime = if (now <= lastFrameTimestampMs) lastFrameTimestampMs + 1L else now
                lastFrameTimestampMs = frameTime
                lastInputMirrored = isFrontCamera

                val mpImage = BitmapImageBuilder(frameBitmap).build()
                landmarker.detectAsync(mpImage, frameTime)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during live stream detection", e)
            if (!isClosed) {
                listener.onError(e.message ?: "Frame detection failed")
            }
        } finally {
            imageProxy.close()
        }
    }

    private fun imageProxyToTransformedBitmap(
        imageProxy: ImageProxy,
        isFrontCamera: Boolean
    ): Bitmap? {
        val plane = imageProxy.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val width = imageProxy.width
        val height = imageProxy.height
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        if (width <= 0 || height <= 0 || pixelStride <= 0) return null

        val expectedTightBytes = width * height * pixelStride
        val rawBitmap = if (rowStride == width * pixelStride && buffer.capacity() >= expectedTightBytes) {
            ensureRawBitmap(width, height).also { bmp ->
                buffer.rewind()
                bmp.copyPixelsFromBuffer(buffer)
            }
        } else {
            // Safely strip per-row hardware stride padding (and handle unpadded final row).
            val tightBytes = width * height * pixelStride
            val packed = packedRowBuffer?.takeIf { it.capacity() == tightBytes }
                ?: ByteBuffer.allocateDirect(tightBytes).also { packedRowBuffer = it }
            val rowLength = width * pixelStride
            val rowTmp = rowCopyArray?.takeIf { it.size == rowLength }
                ?: ByteArray(rowLength).also { rowCopyArray = it }

            packed.clear()
            buffer.rewind()
            for (row in 0 until height) {
                val rowStart = row * rowStride
                val available = (buffer.capacity() - rowStart).coerceAtLeast(0)
                val toRead = minOf(rowLength, available)
                if (toRead > 0) {
                    buffer.position(rowStart)
                    buffer.get(rowTmp, 0, toRead)
                    packed.put(rowTmp, 0, toRead)
                }
                if (toRead < rowLength) {
                    packed.put(ByteArray(rowLength - toRead))
                }
            }
            packed.rewind()
            ensureRawBitmap(width, height).also { bmp ->
                bmp.copyPixelsFromBuffer(packed)
            }
        }

        val rotationDegrees = imageProxy.imageInfo.rotationDegrees
        val isRotated90or270 = rotationDegrees == 90 || rotationDegrees == 270
        val targetWidth = if (isRotated90or270) height else width
        val targetHeight = if (isRotated90or270) width else height

        val outputBitmap = ensureRotatedBitmap(rotatedSlotIndex, targetWidth, targetHeight)
        rotatedSlotIndex = (rotatedSlotIndex + 1) % rotatedBitmaps.size

        transformMatrix.reset()
        transformMatrix.postTranslate(-width / 2f, -height / 2f)
        if (rotationDegrees != 0) {
            transformMatrix.postRotate(rotationDegrees.toFloat())
        }
        if (isFrontCamera) {
            transformMatrix.postScale(-1f, 1f)
        }
        transformMatrix.postTranslate(targetWidth / 2f, targetHeight / 2f)

        val canvas = Canvas(outputBitmap)
        canvas.drawBitmap(rawBitmap, transformMatrix, null)
        return outputBitmap
    }

    private fun ensureRawBitmap(width: Int, height: Int): Bitmap {
        val current = rawBufferBitmap
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        current?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            rawBufferBitmap = it
        }
    }

    private fun ensureRotatedBitmap(slot: Int, width: Int, height: Int): Bitmap {
        val current = rotatedBitmaps[slot]
        if (current != null && !current.isRecycled && current.width == width && current.height == height) {
            return current
        }
        current?.recycle()
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
            rotatedBitmaps[slot] = it
        }
    }

    private fun returnLivestreamResult(result: HandLandmarkerResult, input: MPImage) {
        if (isClosed) return

        val now = SystemClock.uptimeMillis()
        val inferenceTimeMs = (now - result.timestampMs()).coerceAtLeast(0L)
        val firstHand = result.landmarks().firstOrNull()

        val points = if (firstHand != null && firstHand.size == LANDMARK_COUNT) {
            ArrayList<HandLandmarkPoint>(LANDMARK_COUNT).apply {
                for (i in 0 until LANDMARK_COUNT) {
                    val lm = firstHand[i]
                    add(HandLandmarkPoint(lm.x(), lm.y(), lm.z()))
                }
            }
        } else {
            emptyList()
        }

        listener.onResults(
            HandTrackingResult(
                landmarks = points,
                inferenceTimeMs = inferenceTimeMs,
                inputImageWidth = input.width,
                inputImageHeight = input.height,
                isMirrored = lastInputMirrored,
                timestampMs = now
            )
        )
    }

    private fun returnLivestreamError(error: RuntimeException) {
        if (isClosed) return
        Log.e(TAG, "MediaPipe HandLandmarker error", error)
        listener.onError(error.message ?: "Unknown MediaPipe runtime error")
    }

    fun close() {
        synchronized(stateLock) {
            if (isClosed) return
            isClosed = true
            try {
                handLandmarker?.close()
            } catch (e: Exception) {
                Log.w(TAG, "Error closing HandLandmarker", e)
            } finally {
                handLandmarker = null
            }
            rawBufferBitmap?.recycle()
            rawBufferBitmap = null
            for (i in rotatedBitmaps.indices) {
                rotatedBitmaps[i]?.recycle()
                rotatedBitmaps[i] = null
            }
        }
    }

    companion object {
        private const val TAG = "HandLandmarkerHelper"
        const val MODEL_FILE_NAME = "hand_landmarker.task"
        const val LANDMARK_COUNT = 21
        const val DEFAULT_CONFIDENCE = 0.55f
    }
}
