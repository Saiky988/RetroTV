# RetroTV — Console Game Launcher cho Android TV

Launcher giả lập retro chuẩn console (**PS5 / Xbox Series** style) cho **Android TV / Google TV**, tối ưu tay cầm **Xbox / Flydigi Dune Fox**, build hoàn toàn trên **GitHub Actions**.

## Tải trực tiếp trên Browser Android TV
1. Mở trình duyệt (**Browser** / **Downloader**) trên Android TV.
2. Truy cập: **`https://github.com/Saiky988/RetroTV/releases/latest`**
3. Tải file `RetroTV-v*.apk` và bấm **Cài đặt**.

## Hệ máy hỗ trợ (9 core mặc định · `arm64-v8a` & `armeabi-v7a`)
| Hệ máy | Core | Định dạng |
| :--- | :--- | :--- |
| **Nintendo NES** | `fceumm` | `.nes`, `.fds`, `.zip` |
| **Super Nintendo** | `snes9x` | `.sfc`, `.smc`, `.zip` |
| **Nintendo 64** | `mupen64plus_next_gles3` | `.z64`, `.n64`, `.v64`, `.zip` |
| **PlayStation 1** | `pcsx_rearmed` | `.chd`, `.pbp`, `.iso`, `.cue`, `.m3u` |
| **Sega Genesis / SMS / GG** | `genesis_plus_gx` | `.md`, `.gen`, `.bin`, `.sms`, `.gg`, `.zip` |
| **GB / GBC / GBA** | `mgba` | `.gb`, `.gbc`, `.gba`, `.zip` |
| **Nintendo DS** | `melonds` | `.nds`, `.dsi`, `.zip` |
| **PC Engine** | `mednafen_pce_fast` | `.pce`, `.zip` |
| **Atari 2600** | `stella` | `.a26`, `.zip` |

*(Tùy chọn khi chạy workflow thủ công: bật `include_arcade` để thêm **FBNeo Arcade/NeoGeo**, +~35 MB.)*

## Tay cầm Xbox & Flydigi Dune Fox
- **Cần trái (Joystick) hỗ trợ game 2D (*Contra*, *Mario Bros*...)**: bật mặc định cho mọi hệ 2D với radial deadzone & hysteresis 8 hướng; có thể bật/tắt riêng từng game trong Quick Panel (`Select + Start`).
- **Nintendo 64 (*Super Mario 64*...)**: cần trái = Analog 3D • cần phải = 4 nút C • `LT` = `Z` • `LB/RB` = `L/R` • `A` = Nhảy • `X` = Đấm/Hành động.
- **PlayStation 1**: hỗ trợ chuyển đổi `DualShock` / `Standard` và bật/tắt gộp cần trái vào D-Pad.
- **2 người chơi (co-op)**: tự động chia P1 / P2 theo từng tay cầm, có nút đổi chỗ `P1 ⇄ P2`.

## Gửi & quản lý game qua Wi-Fi
Nhấn **`[Y]`** trong app → mở `http://<IP-TV>:8080` bằng trình duyệt điện thoại hoặc máy tính cùng mạng Wi-Fi để:
- Kéo-thả nhiều file ROM (tối đa **1.5 GB/file**) kèm thanh tiến trình `%` & tốc độ MB/s.
- Xem bộ nhớ trống trên TV, tìm kiếm & xóa game đã thêm.
- Tải ảnh bìa tùy chỉnh (`.png` / `.jpg` / `.webp`) cho từng game.

## Giấy phép
- Mã nguồn **RetroTV**: **GPL-3.0** (sử dụng [LibretroDroid 0.14.0](https://github.com/Swordfish90/LibretroDroid)).
- Bản phát hành công khai chỉ đóng gói game/utility **homebrew mã nguồn mở hợp pháp** ([LICENSES.md](app/src/main/assets/roms/LICENSES.md)) — không kèm ROM thương mại có bản quyền.
