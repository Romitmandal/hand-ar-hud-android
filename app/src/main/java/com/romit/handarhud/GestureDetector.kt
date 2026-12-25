package com.romit.handarhud

import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.hypot

enum class GestureType(val displayLabel: String) {
    NONE("NO HAND"),
    UNKNOWN("TRACKING"),
    OPEN_PALM("READY"),
    PINCH("PINCH"),
    VICTORY("VICTORY"),
    FIST("FIST"),
    MOVE_UP("SWIPE UP"),
    MOVE_DOWN("SWIPE DOWN")
}

enum class GestureCommand(val displayLabel: String) {
    PLAY_PAUSE("PLAY / PAUSE"),
    VOLUME_UP("VOL +"),
    VOLUME_DOWN("VOL -"),
    OPEN_APP("OPEN APP"),
    TOGGLE_LOCK("TOGGLE LOCK")
}

data class FingerStates(
    val thumb: Boolean = false,
    val index: Boolean = false,
    val middle: Boolean = false,
    val ring: Boolean = false,
    val pinky: Boolean = false
)

data class GestureEvaluation(
    val gesture: GestureType,
    val command: GestureCommand?,
    val isLocked: Boolean,
    val pinchDistance: Float,
    val fingerStates: FingerStates
)

/**
 * Plug-in interface for static pose classification.
 * Swap [RuleBasedGestureClassifier] with a future pose-recorder / k-NN or TFLite classifier
 * without modifying [MainActivity] or [HudOverlayView].
 */
interface GestureClassifier {
    fun classifyStaticPose(
        landmarks: List<HandLandmarkPoint>,
        fingerStates: FingerStates,
        pinchDistance: Float
    ): GestureType
}

class RuleBasedGestureClassifier(
    private val pinchThreshold: Float = GestureDetector.DEFAULT_PINCH_THRESHOLD
) : GestureClassifier {

    override fun classifyStaticPose(
        landmarks: List<HandLandmarkPoint>,
        fingerStates: FingerStates,
        pinchDistance: Float
    ): GestureType {
        if (landmarks.size < HAND_LANDMARK_COUNT) return GestureType.NONE

        // Pinch takes priority when thumb tip and index tip come together.
        if (pinchDistance < pinchThreshold) {
            return GestureType.PINCH
        }

        val allFourClosed = !fingerStates.index &&
            !fingerStates.middle &&
            !fingerStates.ring &&
            !fingerStates.pinky

        if (allFourClosed && !fingerStates.thumb) {
            return GestureType.FIST
        }

        if (fingerStates.index &&
            fingerStates.middle &&
            !fingerStates.ring &&
            !fingerStates.pinky &&
            pinchDistance >= pinchThreshold * 1.2f
        ) {
            return GestureType.VICTORY
        }

        if (fingerStates.thumb &&
            fingerStates.index &&
            fingerStates.middle &&
            fingerStates.ring &&
            fingerStates.pinky
        ) {
            return GestureType.OPEN_PALM
        }

        return GestureType.UNKNOWN
    }

    companion object {
        private const val HAND_LANDMARK_COUNT = 21
    }
}

/**
 * Isolated rule-based + dynamic motion gesture engine with per-action cooldown.
 */
class GestureDetector(
    private val classifier: GestureClassifier = RuleBasedGestureClassifier(),
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val dynamicMoveThreshold: Float = DEFAULT_MOVE_THRESHOLD,
    private val motionWindowMs: Long = DEFAULT_MOTION_WINDOW_MS
) {
    private data class PalmSample(val x: Float, val y: Float, val timestampMs: Long)

    private val palmHistory = ArrayDeque<PalmSample>()
    private val lastCommandTimes = mutableMapOf<GestureCommand, Long>()

    @Volatile
    var isLocked: Boolean = false
        private set

    private var lastHandSeenMs: Long = 0L
    private var consecutiveFistFrames: Int = 0
    private var consecutiveVictoryFrames: Int = 0
    private var consecutivePinchFrames: Int = 0

    fun setLocked(locked: Boolean) {
        isLocked = locked
        palmHistory.clear()
    }

    fun reset() {
        palmHistory.clear()
        consecutiveFistFrames = 0
        consecutiveVictoryFrames = 0
        consecutivePinchFrames = 0
        lastHandSeenMs = 0L
    }

    fun evaluate(landmarks: List<HandLandmarkPoint>, timestampMs: Long): GestureEvaluation {
        if (landmarks.size < HAND_LANDMARK_COUNT) {
            if (timestampMs - lastHandSeenMs > HAND_LOST_RESET_MS) {
                palmHistory.clear()
                resetHoldCounters()
            }
            return GestureEvaluation(
                gesture = GestureType.NONE,
                command = null,
                isLocked = isLocked,
                pinchDistance = 1f,
                fingerStates = FingerStates()
            )
        }

        lastHandSeenMs = timestampMs

        val fingerStates = detectFingerStates(landmarks)
        val pinchDistance = distance2D(landmarks[THUMB_TIP], landmarks[INDEX_TIP])
        val staticGesture = classifier.classifyStaticPose(landmarks, fingerStates, pinchDistance)

        // Update hold debounce counters to suppress single-frame flicker.
        consecutiveFistFrames = if (staticGesture == GestureType.FIST) consecutiveFistFrames + 1 else 0
        consecutiveVictoryFrames = if (staticGesture == GestureType.VICTORY) consecutiveVictoryFrames + 1 else 0
        consecutivePinchFrames = if (staticGesture == GestureType.PINCH) consecutivePinchFrames + 1 else 0

        // Fist always remains active so the user can toggle Lock / Unlock reliably.
        if (consecutiveFistFrames >= FIST_HOLD_FRAMES && canTrigger(GestureCommand.TOGGLE_LOCK, timestampMs)) {
            isLocked = !isLocked
            markTriggered(GestureCommand.TOGGLE_LOCK, timestampMs)
            palmHistory.clear()
            return GestureEvaluation(
                gesture = GestureType.FIST,
                command = GestureCommand.TOGGLE_LOCK,
                isLocked = isLocked,
                pinchDistance = pinchDistance,
                fingerStates = fingerStates
            )
        }

        // Ignore action triggers while locked, while still reporting static gesture for the HUD.
        if (isLocked) {
            palmHistory.clear()
            return GestureEvaluation(
                gesture = staticGesture,
                command = null,
                isLocked = true,
                pinchDistance = pinchDistance,
                fingerStates = fingerStates
            )
        }

        // Dynamic vertical palm motion (Volume Up / Down).
        val palmCenter = landmarks[MIDDLE_MCP]
        val dynamicGesture = detectDynamicVerticalMove(palmCenter.x, palmCenter.y, timestampMs)
        if (dynamicGesture != null) {
            val command = if (dynamicGesture == GestureType.MOVE_UP) {
                GestureCommand.VOLUME_UP
            } else {
                GestureCommand.VOLUME_DOWN
            }
            if (canTrigger(command, timestampMs)) {
                markTriggered(command, timestampMs)
                palmHistory.clear()
                return GestureEvaluation(
                    gesture = dynamicGesture,
                    command = command,
                    isLocked = false,
                    pinchDistance = pinchDistance,
                    fingerStates = fingerStates
                )
            }
        }

        // Static command gestures.
        val command = when {
            staticGesture == GestureType.PINCH &&
                consecutivePinchFrames >= ACTION_HOLD_FRAMES &&
                canTrigger(GestureCommand.PLAY_PAUSE, timestampMs) -> {
                markTriggered(GestureCommand.PLAY_PAUSE, timestampMs)
                palmHistory.clear()
                GestureCommand.PLAY_PAUSE
            }

            staticGesture == GestureType.VICTORY &&
                consecutiveVictoryFrames >= VICTORY_HOLD_FRAMES &&
                canTrigger(GestureCommand.OPEN_APP, timestampMs) -> {
                markTriggered(GestureCommand.OPEN_APP, timestampMs)
                palmHistory.clear()
                GestureCommand.OPEN_APP
            }

            else -> null
        }

        return GestureEvaluation(
            gesture = staticGesture,
            command = command,
            isLocked = false,
            pinchDistance = pinchDistance,
            fingerStates = fingerStates
        )
    }

    private fun detectDynamicVerticalMove(x: Float, y: Float, timestampMs: Long): GestureType? {
        palmHistory.addLast(PalmSample(x, y, timestampMs))
        while (palmHistory.isNotEmpty() && timestampMs - palmHistory.first().timestampMs > motionWindowMs) {
            palmHistory.removeFirst()
        }
        if (palmHistory.size < MIN_MOTION_SAMPLES) return null

        val oldest = palmHistory.first()
        val newest = palmHistory.last()
        val dx = newest.x - oldest.x
        val dy = newest.y - oldest.y

        // Require vertical motion to clearly dominate horizontal drift.
        if (abs(dy) < dynamicMoveThreshold) return null
        if (abs(dy) < abs(dx) * VERTICAL_DOMINANCE_RATIO) return null

        // Image Y increases downward: negative dy = moving up, positive dy = moving down.
        return if (dy < 0f) GestureType.MOVE_UP else GestureType.MOVE_DOWN
    }

    /**
     * Orientation-aware finger extension detection using distances from wrist (0) and palm anchors
     * so tilted hands continue to work accurately.
     */
    private fun detectFingerStates(landmarks: List<HandLandmarkPoint>): FingerStates {
        val wrist = landmarks[WRIST]
        val indexMcp = landmarks[INDEX_MCP]
        val pinkyMcp = landmarks[PINKY_MCP]
        val handSize = distance2D(wrist, landmarks[MIDDLE_MCP]).coerceAtLeast(0.05f)

        // Thumb is extended when tip sits clearly farther from pinky MCP than IP joint does,
        // and clears the index MCP side of the palm.
        val thumbTipToPinkyMcp = distance2D(landmarks[THUMB_TIP], pinkyMcp)
        val thumbIpToPinkyMcp = distance2D(landmarks[THUMB_IP], pinkyMcp)
        val thumbTipToIndexMcp = distance2D(landmarks[THUMB_TIP], indexMcp)
        val thumbExtended =
            thumbTipToPinkyMcp > thumbIpToPinkyMcp * THUMB_EXTEND_RATIO &&
                thumbTipToIndexMcp > handSize * THUMB_CLEARANCE_RATIO

        return FingerStates(
            thumb = thumbExtended,
            index = isFingerExtended(landmarks, wrist, INDEX_MCP, INDEX_PIP, INDEX_TIP),
            middle = isFingerExtended(landmarks, wrist, MIDDLE_MCP, MIDDLE_PIP, MIDDLE_TIP),
            ring = isFingerExtended(landmarks, wrist, RING_MCP, RING_PIP, RING_TIP),
            pinky = isFingerExtended(landmarks, wrist, PINKY_MCP, PINKY_PIP, PINKY_TIP)
        )
    }

    private fun isFingerExtended(
        landmarks: List<HandLandmarkPoint>,
        wrist: HandLandmarkPoint,
        mcpIndex: Int,
        pipIndex: Int,
        tipIndex: Int
    ): Boolean {
        val mcpDist = distance2D(wrist, landmarks[mcpIndex])
        val pipDist = distance2D(wrist, landmarks[pipIndex])
        val tipDist = distance2D(wrist, landmarks[tipIndex])
        return tipDist > pipDist * FINGER_TIP_OVER_PIP_RATIO &&
            tipDist > mcpDist * FINGER_TIP_OVER_MCP_RATIO
    }

    private fun canTrigger(command: GestureCommand, timestampMs: Long): Boolean {
        val last = lastCommandTimes[command] ?: return true
        return timestampMs - last >= cooldownMs
    }

    private fun markTriggered(command: GestureCommand, timestampMs: Long) {
        lastCommandTimes[command] = timestampMs
    }

    private fun resetHoldCounters() {
        consecutiveFistFrames = 0
        consecutiveVictoryFrames = 0
        consecutivePinchFrames = 0
    }

    private fun distance2D(a: HandLandmarkPoint, b: HandLandmarkPoint): Float {
        return hypot(a.x - b.x, a.y - b.y)
    }

    companion object {
        const val DEFAULT_PINCH_THRESHOLD = 0.05f
        const val DEFAULT_COOLDOWN_MS = 750L
        const val DEFAULT_MOVE_THRESHOLD = 0.135f
        const val DEFAULT_MOTION_WINDOW_MS = 380L

        private const val HAND_LANDMARK_COUNT = 21
        private const val HAND_LOST_RESET_MS = 250L
        private const val MIN_MOTION_SAMPLES = 4
        private const val VERTICAL_DOMINANCE_RATIO = 1.35f

        private const val FINGER_TIP_OVER_PIP_RATIO = 1.12f
        private const val FINGER_TIP_OVER_MCP_RATIO = 1.25f
        private const val THUMB_EXTEND_RATIO = 1.10f
        private const val THUMB_CLEARANCE_RATIO = 0.36f

        private const val ACTION_HOLD_FRAMES = 2
        private const val VICTORY_HOLD_FRAMES = 3
        private const val FIST_HOLD_FRAMES = 3

        private const val WRIST = 0
        private const val THUMB_IP = 3
        private const val THUMB_TIP = 4
        private const val INDEX_MCP = 5
        private const val INDEX_PIP = 6
        private const val INDEX_TIP = 8
        private const val MIDDLE_MCP = 9
        private const val MIDDLE_PIP = 10
        private const val MIDDLE_TIP = 12
        private const val RING_MCP = 13
        private const val RING_PIP = 14
        private const val RING_TIP = 16
        private const val PINKY_MCP = 17
        private const val PINKY_PIP = 18
        private const val PINKY_TIP = 20
    }
}
