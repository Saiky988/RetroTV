package com.saiky.retrotv.ui

import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.saiky.retrotv.data.ConsoleSystem
import com.saiky.retrotv.data.GameItem
import com.saiky.retrotv.data.GameRepository
import com.saiky.retrotv.databinding.ActivityGameBinding
import com.saiky.retrotv.input.GamepadControllerManager
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import com.swordfish.libretrodroid.ViewportAlignment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class GameActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    private lateinit var binding: ActivityGameBinding
    private lateinit var repository: GameRepository
    private lateinit var inputManager: InputManager
    private lateinit var gamepadManager: GamepadControllerManager

    private var retroView: GLRetroView? = null
    private var currentGame: GameItem? = null
    private var isPausedOverlayVisible = false
    private var emulationReady = false
    private var lastBackPressMs = 0L
    private var currentSlot = 1

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideToastRunnable = Runnable {
        binding.tvStatusToast.visibility = View.GONE
    }

    private var currentShaderIndex = 0
    private val shaderModes = listOf(
        ShaderMode("SHARP", "Sắc nét", ShaderConfig.Sharp),
        ShaderMode("CRT", "CRT cổ điển", ShaderConfig.CRT),
        ShaderMode("LCD", "Lưới LCD", ShaderConfig.LCD),
        ShaderMode("DEFAULT", "Mượt", ShaderConfig.Default),
    )

    private var currentAspectIndex = 0
    private val aspectModes = listOf(
        AspectMode("CORE", "Chuẩn máy gốc"),
        AspectMode("FOUR_THREE", "4:3 Căn giữa"),
        AspectMode("TOP_ALIGN", "Căn trên (NDS)"),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGameBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableFullscreen()

        repository = GameRepository(this)
        inputManager = getSystemService(INPUT_SERVICE) as InputManager

        val savedShader = repository.getPreferredShader()
        currentShaderIndex = shaderModes.indexOfFirst { it.id == savedShader }.coerceAtLeast(0)

        val savedAspect = repository.getAspectMode()
        currentAspectIndex = aspectModes.indexOfFirst { it.id == savedAspect }.coerceAtLeast(0)

        gamepadManager = GamepadControllerManager(
            onSendKey = { action, retroKey, port ->
                retroView?.sendKeyEvent(action, retroKey, port)
            },
            onSendMotion = { source, x, y, port ->
                retroView?.sendMotionEvent(source, x, y, port)
            },
            onPauseCombo = { togglePauseOverlay() },
            onControllerStatus = { msg -> showToast(msg) },
        ).apply {
            turboEnabled = repository.isTurboEnabled()
        }

        setupQuickPanel()
        setupBackBehavior()

        val gameId = intent.getStringExtra(EXTRA_GAME_ID)
        val game = repository.loadAllGames().firstOrNull { it.id == gameId }
        if (game == null) {
            showError("Không tìm thấy game đã chọn.")
            return
        }
        currentGame = game
        gamepadManager.analogToDpad = repository.isStickToDpadEnabled(game)
        gamepadManager.rightStickAsStylus = game.system.supportsStylus && repository.isNdsStylusEnabled(game.id)

        binding.tvPauseGameTitle.text = game.title
        binding.tvPauseSystemLabel.text = game.system.manufacturer
        binding.tvLoadingText.text = game.title
        binding.tvLoadingHint.text = when (game.system) {
            ConsoleSystem.N64 -> "Cần trái: di chuyển 3D  ·  Cần phải: nút C  ·  LT: Z  ·  Select+Start: Menu"
            ConsoleSystem.PSX -> "Select + Start: Bảng điều khiển nhanh (có bật/tắt DualShock)"
            ConsoleSystem.NDS -> "Cần phải: stylus  ·  R3: chạm  ·  Select + Start: Menu"
            else -> "Hỗ trợ cả D-Pad & cần trái 8 hướng  ·  Select + Start: Menu"
        }

        binding.btnDualShock.visibility = if (game.system.supportsDualShock) View.VISIBLE else View.GONE
        binding.btnN64Res.visibility = if (game.system == ConsoleSystem.N64) View.VISIBLE else View.GONE

        lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching {
                    repository.preparePlayableRomFile(game) { status ->
                        uiHandler.post {
                            binding.tvLoadingText.text = status
                        }
                    }
                }
            }
            prepared.onSuccess { romFile ->
                binding.tvLoadingText.text = game.title
                startEmulator(game, romFile)
            }.onFailure { err ->
                showError(err.message ?: "Lỗi giải nén ROM.")
            }
        }
    }

    private fun startEmulator(game: GameItem, romFile: File) {
        val coreCandidate = File(applicationInfo.nativeLibraryDir, game.system.coreLibName)
        val resolvedCorePath = if (coreCandidate.exists()) {
            coreCandidate.absolutePath
        } else {
            game.system.coreLibName
        }

        val sramFile = repository.sramFile(game)
        val initialSram = if (sramFile.exists()) runCatching { sramFile.readBytes() }.getOrNull() else null

        val coreVars = buildCoreVariables(game)

        val data = GLRetroViewData(this).apply {
            coreFilePath = resolvedCorePath
            gameFilePath = romFile.absolutePath
            systemDirectory = repository.systemDir.absolutePath
            savesDirectory = repository.savesDir.absolutePath
            variables = coreVars
            saveRAMState = initialSram
            shader = shaderModes[currentShaderIndex].config
            viewportAlignment = if (aspectModes[currentAspectIndex].id == "TOP_ALIGN") {
                ViewportAlignment.TOP
            } else {
                ViewportAlignment.CENTER
            }
            rumbleEventsEnabled = true
            preferLowLatencyAudio = true
        }

        val view = GLRetroView(this, data)
        retroView = view
        lifecycle.addObserver(view)

        binding.retroContainer.removeAllViews()
        binding.retroContainer.addView(view, buildAspectLayoutParams(aspectModes[currentAspectIndex].id))

        lifecycleScope.launch {
            view.getGLRetroEvents()
                .flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                .collect { event ->
                    if (event is GLRetroView.GLRetroEvents.FrameRendered && !emulationReady) {
                        emulationReady = true
                        binding.loadingOverlay.visibility = View.GONE
                        applyDualShockModeIfSupported(game, view)
                        showToast("Select + Start để mở bảng điều khiển nhanh")
                    }
                }
        }

        lifecycleScope.launch {
            view.getGLRetroErrors()
                .flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                .collect { errorCode ->
                    val detail = when (errorCode) {
                        GLRetroView.ERROR_LOAD_LIBRARY -> "Không nạp được core ${game.system.coreBaseName}"
                        GLRetroView.ERROR_LOAD_GAME -> "Core ${game.system.shortLabel} không đọc được file ROM này"
                        GLRetroView.ERROR_GL_NOT_COMPATIBLE -> "TV không hỗ trợ OpenGL ES yêu cầu (N64 cần GLES 3)"
                        else -> "Mã lỗi giả lập: $errorCode"
                    }
                    showError(detail)
                }
        }

        lifecycleScope.launch {
            view.getRumbleEvents()
                .flowWithLifecycle(lifecycle, Lifecycle.State.RESUMED)
                .collect { rumble ->
                    if (rumble.strengthStrong > 0.25f) {
                        triggerLightVibrate(rumble.strengthStrong)
                    }
                }
        }
    }

    private fun buildCoreVariables(game: GameItem): Array<Variable> {
        if (game.system != ConsoleSystem.N64) return game.system.defaultVariables
        val res = if (repository.isN64HighResEnabled(game.id)) "640x480" else "320x240"
        return game.system.defaultVariables.map { v ->
            if (v.key == "mupen64plus-43screensize") Variable(v.key, res) else v
        }.toTypedArray()
    }

    private fun applyDualShockModeIfSupported(game: GameItem, view: GLRetroView) {
        if (!game.system.supportsDualShock) return
        val wantDualShock = repository.isDualShockEnabled(game.id)
        runCatching {
            val controllers = view.getControllers()
            for (port in 0 until minOf(2, controllers.size)) {
                val options = controllers[port]
                val targetId = if (wantDualShock) {
                    options.firstOrNull {
                        it.description?.contains("dualshock", ignoreCase = true) == true
                    }?.id ?: 1
                } else {
                    1 // Standard RetroPad
                }
                view.setControllerType(port, targetId)
            }
        }
    }

    private fun buildAspectLayoutParams(modeId: String): FrameLayout.LayoutParams {
        val parentW = binding.retroContainer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val parentH = binding.retroContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        return when (modeId) {
            "FOUR_THREE" -> {
                val targetW = minOf(parentW, (parentH * 4f / 3f).toInt())
                FrameLayout.LayoutParams(targetW, parentH).apply { gravity = Gravity.CENTER }
            }
            else -> FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply { gravity = Gravity.CENTER }
        }
    }

    private fun applyAspectMode() {
        val mode = aspectModes[currentAspectIndex]
        val view = retroView ?: return
        view.layoutParams = buildAspectLayoutParams(mode.id)
        view.viewportAlignment = if (mode.id == "TOP_ALIGN") {
            ViewportAlignment.TOP
        } else {
            ViewportAlignment.CENTER
        }
    }

    private fun setupQuickPanel() {
        refreshQuickPanelLabels()
        binding.btnErrorExit.setOnClickListener { finish() }
        binding.btnResume.setOnClickListener { hidePauseOverlay() }
        binding.btnQuickSave.setOnClickListener {
            saveStateSlot(currentSlot)
            hidePauseOverlay()
        }
        binding.btnQuickLoad.setOnClickListener {
            loadStateSlot(currentSlot)
            hidePauseOverlay()
        }
        binding.btnSlotCycle.setOnClickListener {
            currentSlot = (currentSlot % 3) + 1
            refreshQuickPanelLabels()
            showToast("Đang chọn Slot lưu $currentSlot")
        }
        binding.btnReset.setOnClickListener {
            retroView?.reset()
            hidePauseOverlay()
            showToast("Đã khởi động lại game")
        }
        binding.btnStickDpad.setOnClickListener {
            val game = currentGame ?: return@setOnClickListener
            val next = !gamepadManager.analogToDpad
            gamepadManager.analogToDpad = next
            repository.setStickToDpadEnabled(game.id, next)
            refreshQuickPanelLabels()
            showToast(if (next) "Cần trái → D-Pad: BẬT" else "Cần trái: Analog thuần")
        }
        binding.btnTurbo.setOnClickListener {
            val next = !gamepadManager.turboEnabled
            gamepadManager.turboEnabled = next
            repository.setTurboEnabled(next)
            refreshQuickPanelLabels()
            showToast(if (next) "Turbo bắn liên thanh: BẬT" else "Turbo bắn liên thanh: TẮT")
        }
        binding.btnDualShock.setOnClickListener {
            val game = currentGame ?: return@setOnClickListener
            val next = !repository.isDualShockEnabled(game.id)
            repository.setDualShockEnabled(game.id, next)
            retroView?.let { applyDualShockModeIfSupported(game, it) }
            refreshQuickPanelLabels()
            showToast(if (next) "PS1 DualShock: BẬT" else "PS1 Tay cầm tiêu chuẩn")
        }
        binding.btnSwapPorts.setOnClickListener {
            gamepadManager.swapPorts()
            binding.tvPauseControllers.text = gamepadManager.getPlayerSummary()
        }
        binding.btnAspect.setOnClickListener {
            currentAspectIndex = (currentAspectIndex + 1) % aspectModes.size
            val mode = aspectModes[currentAspectIndex]
            repository.setAspectMode(mode.id)
            applyAspectMode()
            refreshQuickPanelLabels()
            showToast("Tỉ lệ: ${mode.label}")
        }
        binding.btnShader.setOnClickListener {
            currentShaderIndex = (currentShaderIndex + 1) % shaderModes.size
            val mode = shaderModes[currentShaderIndex]
            retroView?.shader = mode.config
            repository.setPreferredShader(mode.id)
            refreshQuickPanelLabels()
            showToast("Bộ lọc: ${mode.label}")
        }
        binding.btnN64Res.setOnClickListener {
            val game = currentGame ?: return@setOnClickListener
            val next = !repository.isN64HighResEnabled(game.id)
            repository.setN64HighResEnabled(game.id, next)
            val res = if (next) "640x480" else "320x240"
            retroView?.updateVariables(Variable("mupen64plus-43screensize", res))
            refreshQuickPanelLabels()
            showToast("N64 $res (khởi động lại game để áp dụng rõ nhất)")
        }
        binding.btnExit.setOnClickListener {
            saveSramSafely()
            finish()
        }
    }

    private fun setupBackBehavior() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isPausedOverlayVisible) {
                    hidePauseOverlay()
                    return
                }
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 1500L) {
                    saveSramSafely()
                    finish()
                } else {
                    lastBackPressMs = now
                    showPauseOverlay()
                }
            }
        })
    }

    private fun refreshQuickPanelLabels() {
        val game = currentGame
        binding.btnQuickSave.text = "Lưu nhanh  ·  Slot $currentSlot"
        binding.btnQuickLoad.text = "Tải nhanh  ·  Slot $currentSlot"
        binding.btnSlotCycle.text = "Đổi slot lưu: Slot $currentSlot / 3"
        binding.btnStickDpad.text = if (gamepadManager.analogToDpad) {
            "Cần trái → D-Pad: BẬT"
        } else {
            "Cần trái → D-Pad: TẮT (Analog)"
        }
        binding.btnTurbo.text = if (gamepadManager.turboEnabled) {
            "Bắn liên thanh (Turbo): BẬT"
        } else {
            "Bắn liên thanh (Turbo): TẮT"
        }
        if (game != null && game.system.supportsDualShock) {
            binding.btnDualShock.text = if (repository.isDualShockEnabled(game.id)) {
                "PS1 DualShock: BẬT"
            } else {
                "PS1 DualShock: TẮT (Standard)"
            }
        }
        if (game != null && game.system == ConsoleSystem.N64) {
            binding.btnN64Res.text = if (repository.isN64HighResEnabled(game.id)) {
                "Độ phân giải N64: 640×480"
            } else {
                "Độ phân giải N64: 320×240"
            }
        }
        binding.btnAspect.text = "Tỉ lệ: ${aspectModes[currentAspectIndex].label}"
        binding.btnShader.text = "Bộ lọc: ${shaderModes[currentShaderIndex].label}"
        binding.tvPauseControllers.text = gamepadManager.getPlayerSummary()
    }

    private fun togglePauseOverlay() {
        if (isPausedOverlayVisible) hidePauseOverlay() else showPauseOverlay()
    }

    private fun showPauseOverlay() {
        if (binding.errorOverlay.visibility == View.VISIBLE) return
        saveSramSafely()
        gamepadManager.releaseAll()
        isPausedOverlayVisible = true
        retroView?.audioEnabled = false
        retroView?.frameSpeed = 0
        refreshQuickPanelLabels()
        binding.pauseOverlay.visibility = View.VISIBLE
        binding.btnResume.requestFocus()
    }

    private fun hidePauseOverlay() {
        isPausedOverlayVisible = false
        binding.pauseOverlay.visibility = View.GONE
        retroView?.frameSpeed = 1
        retroView?.audioEnabled = true
        retroView?.requestFocus()
    }

    private fun saveStateSlot(slot: Int) {
        val game = currentGame ?: return
        val view = retroView ?: return
        runCatching {
            val stateBytes = view.serializeState()
            if (stateBytes.isNotEmpty()) {
                repository.stateFile(game, slot).writeBytes(stateBytes)
                showToast("Đã lưu nhanh · Slot $slot")
            } else {
                showToast("Core này chưa hỗ trợ lưu nhanh")
            }
        }.onFailure {
            showToast("Không lưu được trạng thái game")
        }
    }

    private fun loadStateSlot(slot: Int) {
        val game = currentGame ?: return
        val view = retroView ?: return
        val file = repository.stateFile(game, slot)
        if (!file.exists()) {
            showToast("Slot $slot chưa có bản lưu")
            return
        }
        runCatching {
            val ok = view.unserializeState(file.readBytes())
            showToast(if (ok) "Đã tải Slot $slot" else "Bản lưu không tương thích")
        }.onFailure {
            showToast("Lỗi khi tải bản lưu")
        }
    }

    private fun saveSramSafely() {
        val game = currentGame ?: return
        val view = retroView ?: return
        if (!emulationReady) return
        runCatching {
            val sram = view.serializeSRAM()
            if (sram.isNotEmpty()) {
                repository.sramFile(game).writeBytes(sram)
            }
        }
    }

    private fun showError(message: String) {
        binding.loadingOverlay.visibility = View.GONE
        binding.pauseOverlay.visibility = View.GONE
        binding.errorOverlay.visibility = View.VISIBLE
        binding.tvErrorText.text = message
        binding.btnErrorExit.requestFocus()
    }

    private fun showToast(message: String) {
        uiHandler.removeCallbacks(hideToastRunnable)
        binding.tvStatusToast.text = message
        binding.tvStatusToast.visibility = View.VISIBLE
        uiHandler.postDelayed(hideToastRunnable, 2400L)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (binding.errorOverlay.visibility == View.VISIBLE) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_B && event.action == KeyEvent.ACTION_UP) {
                finish()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (isPausedOverlayVisible) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_B && event.action == KeyEvent.ACTION_UP) {
                hidePauseOverlay()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            return super.dispatchKeyEvent(event)
        }
        if (emulationReady && gamepadManager.handleKeyEvent(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!isPausedOverlayVisible && emulationReady && gamepadManager.handleMotionEvent(event)) {
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(this, null)
        enableFullscreen()
    }

    override fun onPause() {
        saveSramSafely()
        gamepadManager.releaseAll()
        inputManager.unregisterInputDeviceListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideToastRunnable)
        super.onDestroy()
    }

    override fun onInputDeviceAdded(deviceId: Int) = Unit

    override fun onInputDeviceRemoved(deviceId: Int) {
        gamepadManager.onDeviceDisconnected(deviceId)
    }

    override fun onInputDeviceChanged(deviceId: Int) = Unit

    @Suppress("DEPRECATION")
    private fun triggerLightVibrate(strength: Float) {
        val vibrator = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
        if (!vibrator.hasVibrator()) return
        val amp = (strength * 200).toInt().coerceIn(40, 220)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(45L, amp))
        } else {
            vibrator.vibrate(45L)
        }
    }

    @Suppress("DEPRECATION")
    private fun enableFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                )
        }
    }

    private data class ShaderMode(val id: String, val label: String, val config: ShaderConfig)
    private data class AspectMode(val id: String, val label: String)

    companion object {
        const val EXTRA_GAME_ID = "extra_game_id"
    }
}
