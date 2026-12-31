package com.saiky.retrotv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.saiky.retrotv.R
import com.saiky.retrotv.data.ConsoleSystem
import com.saiky.retrotv.data.GameItem
import com.saiky.retrotv.data.GameRepository
import com.saiky.retrotv.data.TabGroup
import com.saiky.retrotv.databinding.ActivityMainBinding
import com.saiky.retrotv.databinding.DialogWifiUploadBinding
import com.saiky.retrotv.net.WifiUploadServer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: GameRepository
    private lateinit var dockAdapter: GameDockAdapter
    private lateinit var gridAdapter: GameGridAdapter
    private lateinit var inputManager: InputManager

    private var allGames: List<GameItem> = emptyList()
    private var selectedTab: TabGroup = TabGroup.HOME
    private var focusedGame: GameItem? = null
    private val tabViews = mutableMapOf<TabGroup, TextView>()
    private var activeWifiServer: WifiUploadServer? = null

    private val clockHandler = Handler(Looper.getMainLooper())
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val clockRunnable = object : Runnable {
        override fun run() {
            binding.tvClock.text = clockFormat.format(Date())
            clockHandler.postDelayed(this, 15_000L)
        }
    }

    private val pickRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val result = repository.importRomFromUri(uri)
        result.onSuccess { file ->
            Toast.makeText(this, "Đã thêm: ${file.name}", Toast.LENGTH_LONG).show()
            reloadLibrary()
        }.onFailure { err ->
            showPickSystemFallback(uri, err.message ?: "Chọn hệ máy thủ công")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = GameRepository(this)
        inputManager = getSystemService(INPUT_SERVICE) as InputManager

        setupTopTabs()
        setupLists()
        setupActions()

        updateGamepadStatus()
        reloadLibrary(focusFirstCard = true)
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(this, null)
        clockHandler.post(clockRunnable)
        updateGamepadStatus()
        reloadLibrary(focusFirstCard = false)
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(this)
        clockHandler.removeCallbacks(clockRunnable)
    }

    override fun onDestroy() {
        activeWifiServer?.stop()
        activeWifiServer = null
        clockHandler.removeCallbacks(clockRunnable)
        super.onDestroy()
    }

    override fun onInputDeviceAdded(deviceId: Int) = updateGamepadStatus()

    override fun onInputDeviceRemoved(deviceId: Int) = updateGamepadStatus()

    override fun onInputDeviceChanged(deviceId: Int) = updateGamepadStatus()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_L1 -> {
                switchTabByOffset(-1)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_R1 -> {
                switchTabByOffset(+1)
                return true
            }
            KeyEvent.KEYCODE_BUTTON_Y -> {
                openRomManagerDialog()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupTopTabs() {
        binding.tabContainer.removeAllViews()
        TabGroup.entries.forEach { tab ->
            val tv = TextView(this).apply {
                text = tab.label
                textSize = 14f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                isFocusable = true
                isClickable = true
                gravity = Gravity.CENTER
                setPadding(18, 0, 18, 4)
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_top_tab)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT,
                ).apply {
                    marginEnd = 10
                }
                setOnClickListener { selectTab(tab) }
                setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) selectTab(tab)
                }
            }
            tabViews[tab] = tv
            binding.tabContainer.addView(tv)
        }
        refreshTabStyles()
    }

    private fun setupLists() {
        dockAdapter = GameDockAdapter(
            repository = repository,
            onFocusGame = { game -> updateHero(game) },
            onPlayClick = { game -> launchGame(game) },
            onLongPress = { game -> showGameOptionsDialog(game) },
        )
        binding.rvDock.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvDock.adapter = dockAdapter

        gridAdapter = GameGridAdapter(
            repository = repository,
            onFocusGame = { game -> binding.heroBackdrop.transitionToColor(game.system.ambientColorHex.toInt()) },
            onPlayClick = { game -> launchGame(game) },
            onLongPress = { game -> showGameOptionsDialog(game) },
        )
        binding.rvGrid.layoutManager = GridLayoutManager(this, 5)
        binding.rvGrid.adapter = gridAdapter
    }

    private fun setupActions() {
        binding.btnAddRom.setOnClickListener { openRomManagerDialog() }
        binding.btnEmptyUpload.setOnClickListener { openRomManagerDialog() }
        binding.btnHeroPlay.setOnClickListener {
            focusedGame?.let(::launchGame) ?: openRomManagerDialog()
        }
        binding.btnHeroFavorite.setOnClickListener {
            val game = focusedGame ?: return@setOnClickListener
            val next = !game.isFavorite
            repository.setFavorite(game.id, next)
            Toast.makeText(
                this,
                if (next) "Đã thêm vào Yêu thích" else "Đã bỏ khỏi Yêu thích",
                Toast.LENGTH_SHORT,
            ).show()
            reloadLibrary(focusFirstCard = false)
        }
        binding.btnHeroInfo.setOnClickListener {
            focusedGame?.let(::showGameOptionsDialog)
        }
    }

    private fun reloadLibrary(focusFirstCard: Boolean = false) {
        allGames = repository.loadAllGames()
        renderCurrentTab(focusFirstCard)
        refreshTabStyles()
    }

    private fun selectTab(tab: TabGroup) {
        if (selectedTab == tab) return
        selectedTab = tab
        refreshTabStyles()
        renderCurrentTab(focusFirstCard = false)
    }

    private fun switchTabByOffset(offset: Int) {
        val entries = TabGroup.entries
        val nextIndex = (entries.indexOf(selectedTab) + offset + entries.size) % entries.size
        val nextTab = entries[nextIndex]
        selectTab(nextTab)
        tabViews[nextTab]?.requestFocus()
    }

    private fun refreshTabStyles() {
        tabViews.forEach { (tab, view) ->
            val active = tab == selectedTab
            view.isSelected = active
            view.setTextColor(
                if (active) Color.parseColor("#F5F6F8") else Color.parseColor("#8C93A0"),
            )
        }
    }

    private fun renderCurrentTab(focusFirstCard: Boolean) {
        if (selectedTab == TabGroup.HOME) {
            binding.homeStage.visibility = View.VISIBLE
            binding.gridStage.visibility = View.GONE
            dockAdapter.submitList(allGames)
            val heroTarget = allGames.firstOrNull { it.id == focusedGame?.id } ?: allGames.firstOrNull()
            if (heroTarget != null) {
                updateHero(heroTarget)
                binding.tvDockLabel.text = if (heroTarget.lastPlayedAt > 0L) {
                    "TIẾP TỤC CHƠI  ·  ${allGames.size} GAME"
                } else {
                    "THƯ VIỆN NỔI BẬT  ·  ${allGames.size} GAME"
                }
            } else {
                showEmptyHero()
            }
            if (focusFirstCard && allGames.isNotEmpty()) {
                binding.rvDock.post {
                    binding.rvDock.findViewHolderForAdapterPosition(0)?.itemView
                        ?.findViewById<View>(R.id.cardRoot)?.requestFocus()
                }
            }
        } else {
            binding.homeStage.visibility = View.GONE
            binding.gridStage.visibility = View.VISIBLE
            val filtered = when (selectedTab) {
                TabGroup.ALL -> allGames
                else -> allGames.filter { it.system.tabGroup == selectedTab }
            }
            gridAdapter.submitList(filtered)
            binding.tvGridHeading.text = selectedTab.label
            binding.tvGridSub.text = "${filtered.size} game"

            val isEmpty = filtered.isEmpty()
            binding.emptyState.visibility = if (isEmpty) View.VISIBLE else View.GONE
            if (isEmpty) {
                val hintExts = when (selectedTab) {
                    TabGroup.N64 -> ".z64, .n64, .v64 hoặc .zip"
                    TabGroup.PSX -> ".chd, .pbp, .iso, .cue"
                    TabGroup.SNES -> ".sfc, .smc hoặc .zip"
                    TabGroup.SEGA -> ".md, .gen, .bin, .sms, .gg"
                    TabGroup.HANDHELD -> ".gb, .gbc, .gba, .nds"
                    TabGroup.OTHER -> ".pce, .a26 hoặc .zip"
                    else -> ".nes, .sfc, .z64, .chd, .md, .gba, .nds"
                }
                binding.tvEmptyTitle.text = "Chưa có game ${selectedTab.label}"
                binding.tvEmptyHint.text = "Nhấn nút Y hoặc mở cổng Wi-Fi để gửi file $hintExts từ điện thoại / máy tính."
                binding.heroBackdrop.transitionToColor(defaultAmbientForTab(selectedTab))
            } else {
                binding.heroBackdrop.transitionToColor(filtered.first().system.ambientColorHex.toInt())
                if (focusFirstCard) {
                    binding.rvGrid.post {
                        binding.rvGrid.findViewHolderForAdapterPosition(0)?.itemView
                            ?.findViewById<View>(R.id.cardRoot)?.requestFocus()
                    }
                }
            }
        }
    }

    private fun updateHero(game: GameItem) {
        focusedGame = game
        binding.heroBackdrop.transitionToColor(game.system.ambientColorHex.toInt())
        binding.tvHeroSystem.text = game.system.manufacturer
        binding.tvHeroTitle.text = game.title
        binding.tvHeroDesc.text = game.shortSubtitle()
        binding.tvHeroPlayers.text = if (game.players >= 2) "1–2 người" else "1 người"
        binding.tvHeroSize.text = game.displaySize()
        binding.tvHeroStatus.text = when {
            game.isFavorite && game.lastPlayedAt > 0L -> "Yêu thích  ·  Chơi gần đây"
            game.isFavorite -> "Yêu thích"
            game.lastPlayedAt > 0L -> "Chơi gần đây"
            game.isUserAdded -> "Thư viện cá nhân"
            else -> game.license.ifBlank { "" }
        }
        binding.btnHeroFavorite.text = if (game.isFavorite) "Đã thích ★" else "Yêu thích"
    }

    private fun showEmptyHero() {
        focusedGame = null
        binding.tvHeroSystem.text = "RETROTV"
        binding.tvHeroTitle.text = "Thư viện trống"
        binding.tvHeroDesc.text = "Mở cổng Wi-Fi (phím Y) để gửi file ROM hoặc ảnh bìa từ điện thoại."
        binding.tvHeroPlayers.text = "9 hệ máy"
        binding.tvHeroSize.text = formatBytes(repository.getAvailableStorageBytes())
        binding.tvHeroStatus.text = "Còn trống trên TV"
    }

    private fun launchGame(game: GameItem) {
        repository.markPlayed(game.id)
        val intent = Intent(this, GameActivity::class.java).apply {
            putExtra(GameActivity.EXTRA_GAME_ID, game.id)
        }
        startActivity(intent)
    }

    private fun showGameOptionsDialog(game: GameItem) {
        val actions = buildList {
            add("Chơi ngay")
            add(if (game.isFavorite) "Bỏ khỏi Yêu thích" else "Thêm vào Yêu thích")
            add("Thông tin chi tiết")
            if (game.isUserAdded) add("Xóa game này")
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(game.title)
            .setItems(actions) { _, which ->
                when (actions[which]) {
                    "Chơi ngay" -> launchGame(game)
                    "Thêm vào Yêu thích" -> {
                        repository.setFavorite(game.id, true)
                        reloadLibrary()
                    }
                    "Bỏ khỏi Yêu thích" -> {
                        repository.setFavorite(game.id, false)
                        reloadLibrary()
                    }
                    "Thông tin chi tiết" -> showGameDetails(game)
                    "Xóa game này" -> {
                        repository.deleteUserGame(game)
                        reloadLibrary()
                    }
                }
            }
            .show()
    }

    private fun showGameDetails(game: GameItem) {
        val details = buildString {
            appendLine("Hệ máy: ${game.system.displayName}")
            appendLine("Dung lượng: ${game.displaySize()}")
            appendLine("Số người chơi: ${if (game.players >= 2) "1–2 người" else "1 người"}")
            appendLine("Core giả lập: ${game.system.coreBaseName}")
            if (game.author.isNotBlank()) appendLine("Tác giả: ${game.author}")
            if (game.license.isNotBlank()) appendLine("Giấy phép: ${game.license}")
            if (game.description.isNotBlank()) appendLine("\n${game.description}")
        }
        AlertDialog.Builder(this)
            .setTitle(game.title)
            .setMessage(details)
            .setPositiveButton("Chơi ngay") { _, _ -> launchGame(game) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun openRomManagerDialog() {
        val dialogBinding = DialogWifiUploadBinding.inflate(layoutInflater)
        activeWifiServer?.stop()
        val server = WifiUploadServer(this, repository) { eventMessage ->
            runOnUiThread {
                dialogBinding.tvWifiStatus.text = eventMessage
                reloadLibrary()
            }
        }
        val url = server.start()
        activeWifiServer = server

        dialogBinding.tvWifiUrl.text = url ?: "Chưa có kết nối Wi-Fi / LAN"
        val freeText = formatBytes(repository.getAvailableStorageBytes())
        val totalText = formatBytes(repository.getTotalStorageBytes())
        dialogBinding.tvWifiStorage.text = "Bộ nhớ TV còn trống: $freeText / $totalText"
        dialogBinding.tvWifiStatus.text = if (url != null) {
            "Cổng truyền sẵn sàng · Đóng hộp thoại sẽ tự tắt server."
        } else {
            "Hãy kết nối TV vào Wi-Fi hoặc dùng nút Chọn từ USB / Bộ nhớ."
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setOnDismissListener {
                activeWifiServer?.stop()
                activeWifiServer = null
            }
            .create()

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialogBinding.btnPickFile.setOnClickListener {
            dialog.dismiss()
            pickRomLauncher.launch(arrayOf("*/*"))
        }
        dialogBinding.btnCloseWifi.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun showPickSystemFallback(uri: Uri, reason: String) {
        val systems = ConsoleSystem.uploadableSystems
        val labels = systems.map { "${it.displayName} (${it.guideHint})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Chọn hệ máy ($reason)")
            .setItems(labels) { _, idx ->
                repository.importRomFromUri(uri, systems[idx])
                    .onSuccess { file ->
                        Toast.makeText(this, "Đã thêm: ${file.name}", Toast.LENGTH_LONG).show()
                        reloadLibrary()
                    }
                    .onFailure { err ->
                        Toast.makeText(this, err.message ?: "Lỗi thêm ROM", Toast.LENGTH_LONG).show()
                    }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun updateGamepadStatus() {
        val pads = InputDevice.getDeviceIds()
            .toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { dev ->
                val s = dev.sources
                ((s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                    (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) &&
                    !dev.name.contains("Virtual", ignoreCase = true)
            }
        binding.tvPadCount.text = pads.size.toString()
        val connected = pads.isNotEmpty()
        binding.ivPadIcon.alpha = if (connected) 1.0f else 0.45f
        binding.tvPadCount.setTextColor(
            ContextCompat.getColor(this, if (connected) R.color.status_connected else R.color.text_muted),
        )
    }

    private fun defaultAmbientForTab(tab: TabGroup): Int = when (tab) {
        TabGroup.N64 -> ConsoleSystem.N64.ambientColorHex.toInt()
        TabGroup.PSX -> ConsoleSystem.PSX.ambientColorHex.toInt()
        TabGroup.NES -> ConsoleSystem.NES.ambientColorHex.toInt()
        TabGroup.SNES -> ConsoleSystem.SNES.ambientColorHex.toInt()
        TabGroup.SEGA -> ConsoleSystem.GENESIS.ambientColorHex.toInt()
        TabGroup.HANDHELD -> ConsoleSystem.GBA.ambientColorHex.toInt()
        TabGroup.OTHER -> ConsoleSystem.PCE.ambientColorHex.toInt()
        else -> Color.parseColor("#242830")
    }

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format("%.1f GB", bytes / (1024f * 1024f * 1024f))
        bytes >= 1024L * 1024L -> String.format("%.0f MB", bytes / (1024f * 1024f))
        else -> "${bytes / 1024L} KB"
    }
}
