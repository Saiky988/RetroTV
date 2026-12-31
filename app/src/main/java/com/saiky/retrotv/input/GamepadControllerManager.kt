package com.saiky.retrotv.input

import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.swordfish.libretrodroid.GLRetroView
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/**
 * Handles Xbox-layout controllers (Flydigi Dune Fox over Bluetooth / 2.4GHz / USB-C)
 * with dynamic 2-player assignment, RetroPad mapping, radial Left-Stick -> D-Pad mirroring
 * (fixes joystick movement in 2D NES/SNES/Genesis/GB/GBA games like Contra & Mario Bros),
 * N64 analog + right-stick C-button passthrough, optional NDS stylus pointer, and 12 Hz Turbo.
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
    private val lastMirroredDpad = mutableMapOf<Int, Pair<Float, Float>>()

    // Mirror Left Analog Stick -> D-Pad for 2D systems (NES/SNES/GBA/Genesis/etc.)
    var analogToDpad: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                if (!value) {
                    lastMirroredDpad.keys.toList().forEach { port ->
                        onSendMotion(GLRetroView.MOTION_SOURCE_DPAD, 0f, 0f, port)
                    }
                    lastMirroredDpad.clear()
                }
            }
        }

    // Optional right-stick touch stylus control for Nintendo DS
    var rightStickAsStylus: Boolean = false
    private var pointerX = 0.5f
    private var pointerY = 0.72f
    private var stylusTouchHeld = false

    // Turbo / Autofire (~12 Hz toggle)
    var turboEnabled: Boolean = false
        set(value) {
            field = value
            if (!value) stopTurbo()
        }

    private val handler = Handler(Looper.getMainLooper())
    private val turboHeldKeys = mutableSetOf<Pair<Int, Int>>()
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
        onControllerStatus(if (swapped) "Đã đổi tay cầm: P1 ⇄ P2" else "Đã đặt lại tay cầm mặc định")
    }

    fun getPlayerSummary(): String {
        if (assignedDevices.isEmpty()) return "Chưa nhận tay cầm — dùng D-Pad / remote TV"
        return assignedDevices.take(2).mapIndexed { index, deviceId ->
            val port = logicalPortForIndex(index) + 1
            val name = InputDevice.getDevice(deviceId)?.name?.take(24) ?: "Tay cầm"
            "P$port: $name"
        }.joinToString("   •   ")
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false

        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
            keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            return false
        }

        if (keyCode == KeyEvent.KEYCODE_MENU && action == KeyEvent.ACTION_DOWN) {
            onPauseCombo()
            return true
        }

        if (keyCode !in HANDLED_KEYS) return false

        val port = resolvePort(event.device)

        // NDS stylus click with R3
        if (rightStickAsStylus && keyCode == KeyEvent.KEYCODE_BUTTON_THUMBR) {
            stylusTouchHeld = action == KeyEvent.ACTION_DOWN
            emitStylus(port)
            return true
        }

        // Pause combo (Select + Start OR L1 + R1 + Start)
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_START -> updateSet(pressedStart, port, action)
            KeyEvent.KEYCODE_BUTTON_SELECT -> updateSet(pressedSelect, port, action)
            KeyEvent.KEYCODE_BUTTON_L1 -> updateSet(pressedL1, port, action)
            KeyEvent.KEYCODE_BUTTON_R1 -> updateSet(pressedR1, port, action)
        }
        if (checkPauseCombo(port)) {
            if (!pauseLatch) {
                pauseLatch = true
                onSendKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_START, port)
                onSendKey(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BUTTON_SELECT, port)
                onPauseCombo()
            }
            return true
        } else if (port !in pressedStart && port !in pressedSelect) {
            pauseLatch = false
        }

        val retroKey = mapToRetroPad(keyCode)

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

        val hatX = applyAxisDeadzone(event.getAxisValue(MotionEvent.AXIS_HAT_X), HAT_DEADZONE)
        val hatY = applyAxisDeadzone(event.getAxisValue(MotionEvent.AXIS_HAT_Y), HAT_DEADZONE)

        val rawStickX = event.getAxisValue(MotionEvent.AXIS_X)
        val rawStickY = event.getAxisValue(MotionEvent.AXIS_Y)
        val (stickX, stickY) = applyRadialDeadzone(rawStickX, rawStickY, ANALOG_DEADZONE)

        // Always feed true analog values so N64 / PS1 DualShock work at full precision
        onSendMotion(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, stickX, stickY, port)

        // Combine physical D-Pad HAT + Left Analog Stick into MOTION_SOURCE_DPAD for 2D cores.
        // LibretroDroid's Input::getInputState only reads dpadXAxis/dpadYAxis for RETRO_DEVICE_JOYPAD.
        val outDpadX: Float
        val outDpadY: Float
        if (hatX != 0f || hatY != 0f) {
            outDpadX = sign(hatX)
            outDpadY = sign(hatY)
        } else if (analogToDpad) {
            val prev = lastMirroredDpad[port] ?: (0f to 0f)
            val stickMag = hypot(rawStickX, rawStickY)
            val enterThreshold = if (prev.first != 0f || prev.second != 0f) {
                STICK_DPAD_RELEASE_THRESHOLD
            } else {
                STICK_DPAD_PRESS_THRESHOLD
            }
            if (stickMag >= enterThreshold) {
                outDpadX = if (abs(rawStickX) >= STICK_AXIS_MIN) sign(rawStickX) else 0f
                outDpadY = if (abs(rawStickY) >= STICK_AXIS_MIN) sign(rawStickY) else 0f
            } else {
                outDpadX = 0f
                outDpadY = 0f
            }
        } else {
            outDpadX = 0f
            outDpadY = 0f
        }

        val currentDpad = outDpadX to outDpadY
        if (lastMirroredDpad[port] != currentDpad) {
            lastMirroredDpad[port] = currentDpad
            onSendMotion(GLRetroView.MOTION_SOURCE_DPAD, outDpadX, outDpadY, port)
        }

        // Right Stick: N64 C-buttons / PS1 right analog / NDS stylus pointer
        val rawRightX = event.getAxisValue(MotionEvent.AXIS_Z)
        val rawRightY = event.getAxisValue(MotionEvent.AXIS_RZ)
        val (rightX, rightY) = applyRadialDeadzone(rawRightX, rawRightY, ANALOG_DEADZONE)
        if (rightStickAsStylus) {
            if (rightX != 0f || rightY != 0f) {
                pointerX = (pointerX + rightX * 0.03f).coerceIn(0f, 1f)
                pointerY = (pointerY + rightY * 0.03f).coerceIn(0.5f, 1f)
                emitStylus(port)
            }
        } else {
            onSendMotion(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, rightX, rightY, port)
        }

        // Hall-effect analog triggers (Flydigi Dune Fox / Xbox) -> digital L2/R2 (Z on N64)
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
        lastMirroredDpad.clear()
        stylusTouchHeld = false
        pauseLatch = false
    }

    fun onDeviceDisconnected(deviceId: Int) {
        if (assignedDevices.remove(deviceId)) {
            onControllerStatus("Một tay cầm đã ngắt kết nối")
        }
    }

    private fun emitStylus(port: Int) {
        if (stylusTouchHeld) {
            onSendMotion(GLRetroView.MOTION_SOURCE_POINTER, pointerX, pointerY, port)
        } else {
            onSendMotion(GLRetroView.MOTION_SOURCE_POINTER, -1f, -1f, port)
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
            // Xbox/Flydigi bottom=A, right=B, left=X, top=Y -> RetroPad bottom=B, right=A, left=Y, top=X
            // Also natural for N64: Xbox A (bottom) = N64 A (Jump), Xbox X (left) = N64 B (Attack)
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

    private fun applyAxisDeadzone(value: Float, deadzone: Float): Float {
        return if (abs(value) < deadzone) 0f else value
    }

    private fun applyRadialDeadzone(x: Float, y: Float, deadzone: Float): Pair<Float, Float> {
        val mag = hypot(x, y)
        if (mag < deadzone) return 0f to 0f
        val scale = ((mag - deadzone) / (1f - deadzone)).coerceIn(0f, 1f) / mag
        return (x * scale).coerceIn(-1f, 1f) to (y * scale).coerceIn(-1f, 1f)
    }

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
        private const val HAT_DEADZONE = 0.25f
        private const val ANALOG_DEADZONE = 0.14f
        // Hysteresis prevents direction jitter right at the stick boundary
        private const val STICK_DPAD_PRESS_THRESHOLD = 0.35f
        private const val STICK_DPAD_RELEASE_THRESHOLD = 0.26f
        // ~22 deg diagonal cone so 8-way Contra aiming feels crisp and deliberate
        private const val STICK_AXIS_MIN = 0.24f
        private const val TRIGGER_THRESHOLD = 0.5f
        private const val TURBO_INTERVAL_MS = 42L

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
