package dev.cameronpak.muser1

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/** Routes the side button globally. It never reads window content or Muse credentials. */
class SideButtonService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val gesture = SideButtonGesture()
    private val multiPress = SideButtonMultiPress()
    private val volumeKeys = mutableMapOf<Int, Long>()
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val vibrator by lazy { getSystemService(Vibrator::class.java) }
    private var acceptAfter = 0L
    private var pressedActivity: MainActivity? = null
    private var pressedAt: Long = 0
    private var recordingActivity: MainActivity? = null
    private val locked get() = keyguard.isKeyguardLocked || keyguard.isDeviceLocked
    private fun doubleTapAction() = getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).getString("side_button_double_tap", "call") ?: "call"
    private val doubleTapEnabled get() = doubleTapAction() != "none" && power.isInteractive && !locked
    private val commitLock = Runnable {
        if (multiPress.onTimeout(SystemClock.uptimeMillis())) executeLockTap()
    }
    private val hold = Runnable {
        handle(gesture.hold(SystemClock.uptimeMillis(), power.isInteractive && !locked), SystemClock.uptimeMillis())
    }
    private val screenChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Reject the rest of a wake/unlock press, including repeated downs and orphaned ups.
            acceptAfter = SystemClock.uptimeMillis()
            cancelGesture()
        }
    }

    override fun onCreate() {
        super.onCreate()
        registerReceiver(screenChanges, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    override fun onServiceConnected() {
        acceptAfter = SystemClock.uptimeMillis()
        instance = this
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val camera = CameraActivity.foreground
        if (camera != null && event.keyCode in intArrayOf(KeyEvent.KEYCODE_PAIRING, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) {
            cancelGesture()
            if (power.isInteractive && !locked && camera.hasWindowFocus()) camera.cameraKey(event)
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP || event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
            // Consume before ViewRootImpl can leave touch mode or focus a background control.
            if (event.action == KeyEvent.ACTION_DOWN && onWheel(
                    if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) 1 else -1)) {
                volumeKeys[event.keyCode] = event.downTime
                return true
            }
            if (volumeKeys[event.keyCode] == event.downTime) {
                if (event.action == KeyEvent.ACTION_UP) volumeKeys.remove(event.keyCode)
                return true
            }
            val home = MainActivity.foreground
            if (power.isInteractive && !locked && home?.conversationWheel(event) == true) return true
            return false
        }
        if (event.keyCode != KeyEvent.KEYCODE_PAIRING) return false
        // The setup check probes this to tell a working key map from a missing one.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) lastPairingKeyAt = SystemClock.uptimeMillis()
        if (!power.isInteractive) { cancelGesture(); return true }
        when (event.action) {
            KeyEvent.ACTION_DOWN -> if (event.repeatCount == 0 && event.downTime > acceptAfter) {
                handler.removeCallbacks(commitLock)
                if (multiPress.onDown(event.downTime, doubleTapEnabled)) executeLockTap()
                val activity = MainActivity.foreground
                handle(gesture.down(event.downTime, !locked, activity?.hasPlayback == true), event.downTime)
                pressedActivity = activity
                pressedAt = event.downTime
                handler.removeCallbacks(hold)
                handler.postAtTime(hold, event.downTime + SideButtonGesture.HOLD_MS)
            }
            KeyEvent.ACTION_UP -> if (gesture.downTime == event.downTime) {
                handle(gesture.up(event.downTime, event.eventTime, event.isCanceled), event.eventTime)
                handler.removeCallbacks(hold)
                pressedActivity = null
            }
        }
        return true
    }

    private fun onWheel(direction: Int): Boolean {
        val activity = pressedActivity ?: return false
        if (!gesture.canAdjustVolume || MainActivity.foreground !== activity ||
            !activity.hasWindowFocus() || !power.isInteractive || locked) return false
        handler.removeCallbacks(hold)
        handle(gesture.wheel(), SystemClock.uptimeMillis())
        activity.adjustMediaVolume(direction)
        return true
    }

    private fun handle(action: SideButtonGesture.Action, atTime: Long) {
        when (action) {
            SideButtonGesture.Action.INTERRUPT -> {
                multiPress.reset()
                handler.removeCallbacks(commitLock)
                MainActivity.foreground?.stopReplySpeech()
            }
            SideButtonGesture.Action.LOCK -> {
                // During a call one press hangs up.
                if (MainActivity.foreground?.sideButtonEndsCall() == true) return
                when (multiPress.onAction(action, atTime, doubleTapEnabled)) {
                SideButtonMultiPress.Outcome.RUN_NOW -> executeLockTap()
                SideButtonMultiPress.Outcome.DELAY_LOCK -> {
                    handler.removeCallbacks(commitLock)
                    handler.postAtTime(commitLock, atTime + SideButtonMultiPress.DOUBLE_TAP_MS)
                }
                SideButtonMultiPress.Outcome.DOUBLE_TAP -> executeDoubleTap()
                    SideButtonMultiPress.Outcome.IGNORE -> Unit
                }
            }
            SideButtonGesture.Action.HOLD -> {
                multiPress.onAction(action, atTime, doubleTapEnabled)
                val activity = pressedActivity
                if (activity != null && MainActivity.foreground === activity) {
                    if (activity.beginSideButtonRecording(pressedAt)) { recordingActivity = activity; buzzOnRecordStart() }
                } else {
                    // Returning Home never opens the microphone on this same press.
                    startActivity(Intent(this, MainActivity::class.java).apply {
                        this.action = Intent.ACTION_MAIN
                        addCategory(Intent.CATEGORY_HOME)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    })
                }
            }
            SideButtonGesture.Action.FINISH, SideButtonGesture.Action.CANCEL -> {
                multiPress.onAction(action, atTime, doubleTapEnabled)
                val activity = recordingActivity
                recordingActivity = null
                activity?.finishSideButtonRecording(action == SideButtonGesture.Action.FINISH &&
                    power.isInteractive && !locked && MainActivity.foreground === activity)
            }
            SideButtonGesture.Action.NONE -> { multiPress.onAction(action, atTime, doubleTapEnabled) }
        }
    }

    private fun executeLockTap() {
        // During a call one press hangs up.
        if (MainActivity.foreground?.sideButtonEndsCall() == true) return
        // Settings can give the tap another job: rest/lock, back outside the app, camera.
        when (getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).getString("side_button_tap", "lock")) {
            "camera" -> if (power.isInteractive && !locked) {
                cancelGesture()
                MainActivity.cameraFromService = true // keep the link alive across the camera, as in-app entries do
                startActivity(Intent(this, CameraActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            "back" -> {
                if (MainActivity.foreground?.handleBack() == true) return
                if (MainActivity.foreground == null && !locked && performGlobalAction(GLOBAL_ACTION_BACK)) return
            }
        }
        // In simple mode a tap rests or wakes the screen and keeps the connection.
        if (MainActivity.foreground?.toggleRest() == true) return
        // The r1 has no Back key, so outside this app a tap goes back.
        if (MainActivity.foreground == null && !locked && performGlobalAction(GLOBAL_ACTION_BACK)) return
        MainActivity.foreground?.prepareForLock()
        if (!performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN))
            MainActivity.foreground?.sideButtonNotice("Couldn't lock Android. Check Side button controls in accessibility settings.")
    }

    private fun executeDoubleTap() {
        if (!power.isInteractive || locked) return
        when (doubleTapAction()) {
            "call" -> MainActivity.foreground?.sideButtonCall()
            "camera" -> {
                MainActivity.cameraFromService = true
                startActivity(Intent(this, CameraActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "quiet" -> MainActivity.foreground?.toggleMuteFromService()
            "notes" -> openHomeWithShortcut("notes")
            "tray" -> openHomeWithShortcut("tray")
        }
    }

    /** One short buzz when a hold starts recording, so the start registers in the hand, not only on screen. */
    private fun buzzOnRecordStart() {
        if (!getSharedPreferences("gadget_ui", MODE_PRIVATE).getBoolean("buzz_on_hold", false)) return
        val v = vibrator ?: return
        if (v.hasVibrator()) v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 100L, 100L, 100L), -1))
    }

    private fun openHomeWithShortcut(shortcut: String) {
        val home = MainActivity.foreground
        if (home != null) { home.runShortcut(shortcut); return }
        MainActivity.pendingShortcut = shortcut
        startActivity(Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    internal fun activityPaused(activity: MainActivity) {
        if (pressedActivity === activity || recordingActivity === activity) cancelGesture()
    }

    /** Global actions need no additional accessibility capability or shutdown permission. */
    internal fun screenOff(): Boolean = performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
    internal fun openPowerMenu(): Boolean = performGlobalAction(GLOBAL_ACTION_POWER_DIALOG)

    private fun cancelGesture() {
        handler.removeCallbacks(hold)
        handler.removeCallbacks(commitLock)
        multiPress.reset()
        handle(gesture.cancel(), SystemClock.uptimeMillis())
        pressedActivity = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { cancelGesture() }
    override fun onUnbind(intent: Intent?): Boolean {
        cancelGesture()
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }
    override fun onDestroy() {
        cancelGesture()
        handler.removeCallbacksAndMessages(null)
        if (instance === this) instance = null
        unregisterReceiver(screenChanges)
        super.onDestroy()
    }

    companion object {
        internal var instance: SideButtonService? = null
            private set

        /** Uptime of the last side-button press this service saw, or 0 for none. */
        internal var lastPairingKeyAt: Long = 0
            private set

        internal fun powerMenuService(context: Context): SideButtonService? {
            val bound = instance ?: return null
            val manager = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
            val enabled = manager.getEnabledAccessibilityServiceList(
                android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
            ).any {
                val info = it.resolveInfo.serviceInfo
                info.packageName == context.packageName && info.name == SideButtonService::class.java.name
            }
            return bound.takeIf { enabled }
        }
    }
}
