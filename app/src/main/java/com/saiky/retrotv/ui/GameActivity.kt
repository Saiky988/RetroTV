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
import com.saiky.retrotv.data.GameItem
import com.saiky.retrotv.data.GameRepository
import com.saiky.retrotv.databinding.ActivityGameBinding
import com.saiky.retrotv.input.GamepadControllerManager
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGameBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableFullscreen()

        repository = GameRepository(this)
        inputManager = getSystemService(INPUT_SERVICE) as InputManager

        val savedShader = repository.getPreferredShader()
        currentShaderIndex = shaderModes.indexOfFirst { it.id == savedShader }.coerceAtLeast(0)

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

        setupPauseMenu()
        setupBackBehavior()

        val gameId = intent.getStringExtra(EXTRA_GAME_ID)
        val game = repository.loadAllGames().firstOrNull { it.id == gameId }
        if (game == null) {
            showError("Không tìm thấy game đã chọn.")
            return
        }
        currentGame = game
        binding.tvPauseGameTitle.text = game.title
        binding.tvLoadingText.text = "Đang khởi động ${game.title}..."

        lifecycleScope.launch {
            val prepared = withContext(Dispatchers.IO) {
                runCatching { repository.preparePlayableRomFile(game) }
            }
            prepared.onSuccess { romFile ->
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

        val data = GLRetroViewData(this).apply {
            coreFilePath = resolvedCorePath
            gameFilePath = romFile.absolutePath
            systemDirectory = repository.systemDir.absolutePath
            savesDirectory = repository.savesDir.absolutePath
            saveRAMState = initialSram
            shader = shaderModes[currentShaderIndex].config
            rumbleEventsEnabled = true
            preferLowLatencyAudio = true
        }

        val view = GLRetroView(this, data)
        retroView = view
        lifecycle.addObserver(view)

        binding.retroContainer.removeAllViews()
        binding.retroContainer.addView(
            view,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ).apply { gravity = Gravity.CENTER },
        )

        lifecycleScope.launch {
            view.getGLRetroEvents()
                .flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                .collect { event ->
                    if (event is GLRetroView.GLRetroEvents.FrameRendered && !emulationReady) {
                        emulationReady = true
                        binding.loadingOverlay.visibility = View.GONE
                        showToast("Nhấn Select + Start để mở menu")
                    }
                }
        }

        lifecycleScope.launch {
            view.getGLRetroErrors()
                .flowWithLifecycle(lifecycle, Lifecycle.State.CREATED)
                .collect { errorCode ->
                    val detail = when (errorCode) {
                        GLRetroView.ERROR_LOAD_LIBRARY -> "Không nạp được core ${game.system.coreBaseName}"
                        GLRetroView.ERROR_LOAD_GAME -> "Core không đọc được file ROM"
                        GLRetroView.ERROR_GL_NOT_COMPATIBLE -> "TV không hỗ trợ OpenGL ES yêu cầu"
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

    private fun setupPauseMenu() {
        refreshPauseLabels()
        binding.btnErrorExit.setOnClickListener { finish() }
        binding.btnResume.setOnClickListener { hidePauseOverlay() }
        binding.btnQuickSave.setOnClickListener {
            saveStateSlot()
            hidePauseOverlay()
        }
        binding.btnQuickLoad.setOnClickListener {
            loadStateSlot()
            hidePauseOverlay()
        }
        binding.btnShader.setOnClickListener {
            currentShaderIndex = (currentShaderIndex + 1) % shaderModes.size
            val mode = shaderModes[currentShaderIndex]
            retroView?.shader = mode.config
            repository.setPreferredShader(mode.id)
            refreshPauseLabels()
            showToast("Hình ảnh: ${mode.label}")
        }
        binding.btnTurbo.setOnClickListener {
            val next = !gamepadManager.turboEnabled
            gamepadManager.turboEnabled = next
            repository.setTurboEnabled(next)
            refreshPauseLabels()
            showToast(if (next) "Bắn liên thanh (Turbo): BẬT" else "Bắn liên thanh (Turbo): TẮT")
        }
        binding.btnSwapPorts.setOnClickListener {
            gamepadManager.swapPorts()
            binding.tvPauseControllers.text = gamepadManager.getPlayerSummary()
        }
        binding.btnReset.setOnClickListener {
            retroView?.reset()
            hidePauseOverlay()
            showToast("Đã khởi động lại game")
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

    private fun refreshPauseLabels() {
        binding.btnShader.text = "Hình ảnh: ${shaderModes[currentShaderIndex].label}"
        binding.btnTurbo.text = if (gamepadManager.turboEnabled) {
            "Turbo bắn liên thanh: BẬT"
        } else {
            "Turbo bắn liên thanh: TẮT"
        }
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
        refreshPauseLabels()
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

    private fun saveStateSlot() {
        val game = currentGame ?: return
        val view = retroView ?: return
        runCatching {
            val stateBytes = view.serializeState()
            if (stateBytes.isNotEmpty()) {
                repository.stateFile(game, 1).writeBytes(stateBytes)
                showToast("Đã lưu nhanh (Slot 1)")
            } else {
                showToast("Core chưa hỗ trợ lưu nhanh")
            }
        }.onFailure {
            showToast("Không lưu được trạng thái game")
        }
    }

    private fun loadStateSlot() {
        val game = currentGame ?: return
        val view = retroView ?: return
        val file = repository.stateFile(game, 1)
        if (!file.exists()) {
            showToast("Chưa có bản lưu nhanh nào")
            return
        }
        runCatching {
            val ok = view.unserializeState(file.readBytes())
            showToast(if (ok) "Đã tải bản lưu Slot 1" else "Bản lưu không tương thích")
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

    private data class ShaderMode(
        val id: String,
        val label: String,
        val config: ShaderConfig,
    )

    companion object {
        const val EXTRA_GAME_ID = "extra_game_id"
    }
}
