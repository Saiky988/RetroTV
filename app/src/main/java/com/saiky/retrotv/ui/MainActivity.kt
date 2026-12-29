package com.saiky.retrotv.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.hardware.input.InputManager
import android.os.Bundle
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
import com.saiky.retrotv.BuildConfig
import com.saiky.retrotv.R
import com.saiky.retrotv.data.ConsoleSystem
import com.saiky.retrotv.data.GameItem
import com.saiky.retrotv.data.GameRepository
import com.saiky.retrotv.data.TabGroup
import com.saiky.retrotv.databinding.ActivityMainBinding
import com.saiky.retrotv.databinding.DialogWifiUploadBinding
import com.saiky.retrotv.net.WifiUploadServer

class MainActivity : AppCompatActivity(), InputManager.InputDeviceListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var repository: GameRepository
    private lateinit var adapter: GameCardAdapter
    private lateinit var inputManager: InputManager

    private var allGames: List<GameItem> = emptyList()
    private var selectedTab: TabGroup = TabGroup.ALL
    private val tabViews = mutableMapOf<TabGroup, TextView>()
    private var activeWifiServer: WifiUploadServer? = null

    private val pickRomLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val result = repository.importRomFromUri(uri)
        result.onSuccess { file ->
            Toast.makeText(this, "Đã thêm: ${file.name}", Toast.LENGTH_LONG).show()
            reloadLibrary(focusTab = TabGroup.USER)
        }.onFailure { err ->
            showPickSystemFallback(uri, err.message ?: "Không tự nhận diện được hệ máy")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = GameRepository(this)
        inputManager = getSystemService(INPUT_SERVICE) as InputManager

        setupTabs()
        setupGrid()
        binding.btnAddRom.setOnClickListener { openRomManagerDialog() }

        updateGamepadBanner()
        reloadLibrary()
    }

    override fun onResume() {
        super.onResume()
        inputManager.registerInputDeviceListener(this, null)
        updateGamepadBanner()
        reloadLibrary()
    }

    override fun onPause() {
        super.onPause()
        inputManager.unregisterInputDeviceListener(this)
    }

    override fun onDestroy() {
        activeWifiServer?.stop()
        activeWifiServer = null
        super.onDestroy()
    }

    override fun onInputDeviceAdded(deviceId: Int) = updateGamepadBanner()

    override fun onInputDeviceRemoved(deviceId: Int) = updateGamepadBanner()

    override fun onInputDeviceChanged(deviceId: Int) = updateGamepadBanner()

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

    private fun setupTabs() {
        binding.tabContainer.removeAllViews()
        TabGroup.entries.forEach { tab ->
            val tv = TextView(this).apply {
                text = tab.label
                textSize = 15f
                isFocusable = true
                isClickable = true
                setPadding(30, 14, 30, 14)
                background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_tab_pill)
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginEnd = 12
                }
                layoutParams = params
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

    private fun setupGrid() {
        adapter = GameCardAdapter(
            onPlayClick = { game -> launchGame(game) },
            onLongPress = { game -> showGameOptionsDialog(game) },
        )
        binding.rvGames.layoutManager = GridLayoutManager(this, 4)
        binding.rvGames.adapter = adapter
        binding.rvGames.setHasFixedSize(false)
    }

    private fun reloadLibrary(focusTab: TabGroup? = null) {
        allGames = repository.loadAllGames()
        if (focusTab != null) {
            selectedTab = focusTab
        }
        val bundledMb = repository.getBundledTotalBytes() / (1024f * 1024f)
        binding.tvStats.text = String.format(
            "v%s  •  %d game  •  ROM tích hợp %.1f MB",
            BuildConfig.VERSION_NAME,
            allGames.size,
            bundledMb,
        )
        applyFilter()
        refreshTabStyles()
    }

    private fun selectTab(tab: TabGroup) {
        if (selectedTab == tab) return
        selectedTab = tab
        refreshTabStyles()
        applyFilter()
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
                if (active) Color.parseColor("#0B1120") else Color.parseColor("#D1D5DB"),
            )
        }
    }

    private fun applyFilter() {
        val filtered = when (selectedTab) {
            TabGroup.ALL -> allGames
            TabGroup.RECENT -> allGames.filter { it.lastPlayedAt > 0L }
                .sortedByDescending { it.lastPlayedAt }
            TabGroup.USER -> allGames.filter { it.isUserAdded }
            else -> allGames.filter { it.system.tabGroup == selectedTab }
        }
        adapter.submitList(filtered)
        binding.emptyState.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        binding.tvEmptyText.text = when (selectedTab) {
            TabGroup.RECENT -> "Chưa có game nào chơi gần đây."
            TabGroup.USER -> "Chưa có game tự thêm. Nhấn nút [Y] hoặc 'Thêm ROM' để gửi qua Wi-Fi / USB."
            else -> "Chưa có game nào trong mục này."
        }
        if (filtered.isNotEmpty() && currentFocus == null) {
            binding.rvGames.post {
                binding.rvGames.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        }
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
            add("Thông tin game")
            if (game.isUserAdded) add("Xóa game này")
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle(game.title)
            .setItems(actions) { _, which ->
                when (actions[which]) {
                    "Chơi ngay" -> launchGame(game)
                    "Thông tin game" -> showGameDetails(game)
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
            if (game.author.isNotBlank()) appendLine("Tác giả: ${game.author}")
            if (game.license.isNotBlank()) appendLine("Giấy phép: ${game.license}")
            if (game.description.isNotBlank()) appendLine("\n${game.description}")
        }
        AlertDialog.Builder(this)
            .setTitle(game.title)
            .setMessage(details)
            .setPositiveButton("Chơi") { _, _ -> launchGame(game) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun openRomManagerDialog() {
        val dialogBinding = DialogWifiUploadBinding.inflate(layoutInflater)
        activeWifiServer?.stop()
        val server = WifiUploadServer(repository) { fileName, system ->
            runOnUiThread {
                dialogBinding.tvWifiStatus.text = "Đã nhận: $fileName [${system.shortLabel}]"
                reloadLibrary()
            }
        }
        val url = server.start()
        activeWifiServer = server

        dialogBinding.tvWifiUrl.text = url ?: "Chưa có kết nối Wi-Fi/LAN"
        dialogBinding.tvWifiStatus.text = if (url != null) {
            "Mở địa chỉ trên bằng điện thoại/máy tính cùng Wi-Fi để gửi ROM."
        } else {
            "Hãy kết nối TV vào Wi-Fi hoặc chọn file từ USB."
        }

        val dialog = AlertDialog.Builder(this)
            .setView(dialogBinding.root)
            .setOnDismissListener {
                activeWifiServer?.stop()
                activeWifiServer = null
            }
            .create()

        dialogBinding.btnPickFile.setOnClickListener {
            dialog.dismiss()
            pickRomLauncher.launch(arrayOf("*/*"))
        }
        dialogBinding.btnCloseWifi.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun showPickSystemFallback(uri: android.net.Uri, reason: String) {
        val systems = ConsoleSystem.entries
        val labels = systems.map { it.displayName }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Chọn hệ máy ($reason)")
            .setItems(labels) { _, idx ->
                repository.importRomFromUri(uri, systems[idx])
                    .onSuccess { file ->
                        Toast.makeText(this, "Đã thêm: ${file.name}", Toast.LENGTH_LONG).show()
                        reloadLibrary(focusTab = TabGroup.USER)
                    }
                    .onFailure { err ->
                        Toast.makeText(this, err.message ?: "Lỗi thêm ROM", Toast.LENGTH_LONG).show()
                    }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun updateGamepadBanner() {
        val pads = InputDevice.getDeviceIds()
            .toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { dev ->
                val s = dev.sources
                ((s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
                    (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK) &&
                    !dev.name.contains("Virtual", ignoreCase = true)
            }
        binding.tvGamepadBanner.text = if (pads.isEmpty()) {
            "Tay cầm: Chưa kết nối (hỗ trợ Xbox / Flydigi Dune Fox qua BT hoặc 2.4GHz)"
        } else {
            val names = pads.take(2).mapIndexed { i, d -> "P${i + 1}: ${d.name.take(26)}" }
            "Tay cầm sẵn sàng  •  ${names.joinToString("  |  ")}"
        }
    }
}
