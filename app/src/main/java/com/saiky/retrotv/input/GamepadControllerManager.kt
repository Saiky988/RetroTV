package com.saiky.retrotv.input

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.swordfish.libretrodroid.GLRetroView
import kotlin.math.abs

/**
 * Handles Xbox-layout controllers (including Flydigi Dune Fox over Bluetooth / 2.4GHz / USB-C)
 * with dynamic 2-player port assignment, RetroPad button swapping, analog-to-DPad support,
 * L2/R2 trigger normalization, Select+Start pause combo, and optional 12 Hz turbo autofire.
 */
class GamepadControllerManager(
    private val onSendKey: (action: Int, retroKeyCode: Int, port: Int) -> Unit,
    private val onSendMotion: (source: Int, xAxis: Float, yAxis: Float, port: Int) -> Unit,
    private val onPauseCombo: () -> Unit,
    private val onControllerStatus: (message: String) -> Unit,
) {

    private val assignedDevices = mutableListOf<Int>()
    private var swapped = false

    private val pressedStart = mutableSetOf<Int>()
    private val pressedSelect = mutableSetOf<Int>()
    private val pressedL1 = mutableSetOf<Int>()
    private val pressedR1 = mutableSetOf<Int>()
    private var pauseLatch = false

    private val lastL2State = mutableMapOf<Int, Boolean>()
    private val lastR2State = mutableMapOf<Int, Boolean>()

    // Turbo / Autofire (~12 Hz toggle) for Contra-style games
    var turboEnabled: Boolean = false
        set(value) {
            field = value
            if (!value) {
                stopTurbo()
            }
        }

    private val handler = Handler(Looper.getMainLooper())
    private val turboHeldKeys = mutableSetOf<Pair<Int, Int>>() // (port, retroKey)
    private var turboPulseHigh = false
    private var turboScheduled = false

    private val turboRunnable = object : Runnable {
        override fun run() {
            if (!turboEnabled || turboHeldKeys.isEmpty()) {
                turboScheduled = false
                return
            }
            turboPulseHigh = !turboPulseHigh
            val action = if (turboPulseHigh) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
            turboHeldKeys.forEach { (port, retroKey) ->
                onSendKey(action, retroKey, port)
            }
            handler.postDelayed(this, TURBO_INTERVAL_MS)
        }
    }

    fun swapPorts() {
        swapped = !swapped
        val label = if (swapped) "Đã đổi tay cầm: P1 ⇄ P2" else "Đã đặt lại tay cầm: mặc định"
        onControllerStatus(label)
    }

    fun getPlayerSummary(): String {
        if (assignedDevices.isEmpty()) return "Chưa nhận tay cầm (dùng phím mũi tên / remote)"
        return assignedDevices.take(2).mapIndexed { index, deviceId ->
            val port = logicalPortForIndex(index) + 1
            val name = InputDevice.getDevice(deviceId)?.name?.take(22) ?: "Tay cầm"
            "P$port: $name"
        }.joinToString("  •  ")
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false

        // Ignore volume keys so TV remote volume still works normally
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            return false
        }

        // TV remote menu button directly opens Pause overlay
        if (keyCode == KeyEvent.KEYCODE_MENU && action == KeyEvent.ACTION_DOWN) {
            onPauseCombo()
            return true
        }

        val isGamepadKey = keyCode in HANDLED_KEYS
        if (!isGamepadKey) return false

        val port = resolvePort(event.device)

        // Track pause combos (Select + Start, OR L1 + R1 + Start)
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_START -> updateSet(pressedStart, port, action)
            KeyEvent.KEYCODE_BUTTON_SELECT -> updateSet(pressedSelect, port, action)
            KeyEvent.KEYCODE_BUTTON_L1 -> updateSet(pressedL1, port, action)
            KeyEvent.KEYCODE_BUTTON_R1 -> updateSet(pressedR1, port, action)
        }
        if (checkPauseCombo(port)) {
            if (!pauseLatch) {
                pauseLatch = true
                // Release Start/Select inside emulator before pausing
                onSendKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_START, port)
                onSendKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT, port)
                onPauseCombo()
            }
            return true
        } else if (port !in pressedStart && port !in pressedSelect) {
            pauseLatch = false
        }

        // Map Xbox / Flydigi face buttons to RetroPad layout (matches LibretroDroid GamepadsManager)
        val retroKey = mapToRetroPad(keyCode)

        // Handle Turbo A/B autofire (RetroPad A/B = Xbox B/A)
        if (turboEnabled && retroKey in TURBO_CANDIDATE_KEYS) {
            val pair = port to retroKey
            if (action == KeyEvent.ACTION_DOWN) {
                if (turboHeldKeys.add(pair)) {
                    onSendKey(KeyEvent.ACTION_DOWN, retroKey, port)
                    startTurboIfNeeded()
                }
            } else {
                turboHeldKeys.remove(pair)
                onSendKey(KeyEvent.ACTION_UP, retroKey, port)
            }
            return true
        }

        onSendKey(action, retroKey, port)
        return true
    }

    fun handleMotionEvent(event: MotionEvent): Boolean {
        val isJoystick = (event.source and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        val isGamepad = (event.source and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
        if (!isJoystick && !isGamepad) return false

        val port = resolvePort(event.device)

        val hatX = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_HAT_X))
        val hatY = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_HAT_Y))
        onSendMotion(GLRetroView.MOTION_SOURCE_DPAD, hatX, hatY, port)

        val stickX = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_X))
        val stickY = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_Y))
        onSendMotion(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, stickX, stickY, port)

        val rightX = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_Z))
        val rightY = applyDeadzone(event.getAxisValue(MotionEvent.AXIS_RZ))
        onSendMotion(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rightX, rightY, port)

        // Hall-effect analog triggers (Flydigi Dune Fox / Xbox) -> digital L2/R2
        val l2Pressed = maxOf(
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE),
        ) > TRIGGER_THRESHOLD
        if (lastL2State[port] != l2Pressed) {
            lastL2State[port] = l2Pressed
            onSendKey(
                if (l2Pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_BUTTON_L2,
                port,
            )
        }

        val r2Pressed = maxOf(
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_GAS),
        ) > TRIGGER_THRESHOLD
        if (lastR2State[port] != r2Pressed) {
            lastR2State[port] = r2Pressed
            onSendKey(
                if (r2Pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP,
                KeyEvent.KEYCODE_BUTTON_R2,
                port,
            )
        }

        return true
    }

    fun releaseAll() {
        stopTurbo()
        pressedStart.clear()
        pressedSelect.clear()
        pressedL1.clear()
        pressedR1.clear()
        pauseLatch = false
    }

    fun onDeviceDisconnected(deviceId: Int) {
        if (assignedDevices.remove(deviceId)) {
            onControllerStatus("Một tay cầm đã ngắt kết nối")
        }
    }

    private fun resolvePort(device: InputDevice?): Int {
        if (device == null) return 0
        val sources = device.sources
        val isRealPad = (sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (sources and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (!isRealPad) return 0

        val id = device.id
        var idx = assignedDevices.indexOf(id)
        if (idx == -1) {
            // Prune stale disconnected IDs before assigning
            assignedDevices.removeAll { InputDevice.getDevice(it) == null }
            idx = assignedDevices.indexOf(id)
        }
        if (idx == -1) {
            assignedDevices.add(id)
            idx = assignedDevices.lastIndex
            val portLabel = logicalPortForIndex(idx.coerceAtMost(1)) + 1
            onControllerStatus("Tay cầm $portLabel: ${device.name}")
        }
        return logicalPortForIndex(idx.coerceAtMost(1))
    }

    private fun logicalPortForIndex(index: Int): Int {
        return if (!swapped) index else (1 - index).coerceAtLeast(0)
    }

    private fun mapToRetroPad(keyCode: Int): Int {
        return when (keyCode) {
            // Android/Xbox bottom=A, right=B, left=X, top=Y
            // RetroPad/SNES bottom=B, right=A, left=Y, top=X
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> KeyEvent.KEYCODE_BUTTON_START
            else -> keyCode
        }
    }

    private fun updateSet(set: MutableSet<Int>, port: Int, action: Int) {
        if (action == KeyEvent.ACTION_DOWN) set.add(port) else set.remove(port)
    }

    private fun checkPauseCombo(port: Int): Boolean {
        val selectStart = port in pressedStart && port in pressedSelect
        val shoulderStart = port in pressedStart && port in pressedL1 && port in pressedR1
        return selectStart || shoulderStart
    }

    private fun applyDeadzone(value: Float): Float = if (abs(value) < DEADZONE) 0f else value

    private fun startTurboIfNeeded() {
        if (!turboScheduled && turboEnabled) {
            turboScheduled = true
            turboPulseHigh = true
            handler.postDelayed(turboRunnable, TURBO_INTERVAL_MS)
        }
    }

    private fun stopTurbo() {
        handler.removeCallbacks(turboRunnable)
        turboScheduled = false
        turboHeldKeys.forEach { (port, retroKey) ->
            onSendKey(KeyEvent.ACTION_UP, retroKey, port)
        }
        turboHeldKeys.clear()
    }

    companion object {
        private const val DEADZONE = 0.2f
        private const val TRIGGER_THRESHOLD = 0.5f
        private const val TURBO_INTERVAL_MS = 42L // ~12 pulses/sec

        private val TURBO_CANDIDATE_KEYS = setOf(
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B,
        )

        private val HANDLED_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_THUMBL,
            KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_SELECT,
        )
    }
}
