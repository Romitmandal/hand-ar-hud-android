package com.romit.handarhud

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import android.widget.Toast

data class TargetApp(
    val label: String,
    val packageName: String
)

data class ActionResult(
    val executed: Boolean,
    val commandLabel: String,
    val message: String? = null
)

class ActionController(private val context: Context) {

    private val audioManager: AudioManager =
        context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun volumeUp(): ActionResult {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_RAISE,
            AudioManager.FLAG_SHOW_UI
        )
        return ActionResult(executed = true, commandLabel = "VOL +")
    }

    fun volumeDown(): ActionResult {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            AudioManager.ADJUST_LOWER,
            AudioManager.FLAG_SHOW_UI
        )
        return ActionResult(executed = true, commandLabel = "VOL -")
    }

    fun togglePlayPause(): ActionResult {
        val eventTime = SystemClock.uptimeMillis()
        val downEvent = KeyEvent(
            eventTime,
            eventTime,
            KeyEvent.ACTION_DOWN,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            0
        )
        val upEvent = KeyEvent(
            eventTime,
            eventTime,
            KeyEvent.ACTION_UP,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            0
        )
        audioManager.dispatchMediaKeyEvent(downEvent)
        audioManager.dispatchMediaKeyEvent(upEvent)
        return ActionResult(executed = true, commandLabel = "PLAY / PAUSE")
    }

    fun launchApp(target: TargetApp): ActionResult {
        val pm = context.packageManager
        val preferredIntent = pm.getLaunchIntentForPackage(target.packageName)
        if (preferredIntent != null && safeStartActivity(preferredIntent)) {
            return ActionResult(
                executed = true,
                commandLabel = "OPEN ${target.label.uppercase()}"
            )
        }

        // Graceful fallback to Chrome when preferred app is unavailable.
        if (target.packageName != FALLBACK_APP.packageName) {
            val fallbackIntent = pm.getLaunchIntentForPackage(FALLBACK_APP.packageName)
            if (fallbackIntent != null && safeStartActivity(fallbackIntent)) {
                val msg = "${target.label} not found — opening ${FALLBACK_APP.label}"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                return ActionResult(
                    executed = true,
                    commandLabel = "OPEN ${FALLBACK_APP.label.uppercase()}",
                    message = msg
                )
            }
        }

        val msg = "${target.label} is not installed"
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        return ActionResult(
            executed = false,
            commandLabel = "APP MISSING",
            message = msg
        )
    }

    private fun safeStartActivity(intent: Intent): Boolean {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        val DEFAULT_APP = TargetApp("YouTube", "com.google.android.youtube")
        val FALLBACK_APP = TargetApp("Chrome", "com.android.chrome")

        val SUPPORTED_APPS: List<TargetApp> = listOf(
            DEFAULT_APP,
            FALLBACK_APP,
            TargetApp("Spotify", "com.spotify.music"),
            TargetApp("YT Music", "com.google.android.apps.youtube.music"),
            TargetApp("Maps", "com.google.android.apps.maps"),
            TargetApp("WhatsApp", "com.whatsapp"),
            TargetApp("Instagram", "com.instagram.android"),
            TargetApp("Settings", "com.android.settings")
        )
    }
}
