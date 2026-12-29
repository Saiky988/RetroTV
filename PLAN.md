# Kế hoạch dự án RetroTV (Android TV • ~150 MB)

## 1. Mục tiêu
- 1 file APK duy nhất cho **Android TV / Google TV**, cài trực tiếp từ **Browser TV** qua **GitHub Releases** (không cần USB / app truyền file).
- Điều khiển **100% bằng tay cầm** chuẩn Xbox (ưu tiên **Flydigi Dune Fox** qua Bluetooth `"Xbox Wireless Controller"`, 2.4GHz USB dongle hoặc cáp USB-C), hỗ trợ **2 người chơi (co-op)**, **Turbo bắn liên thanh**, **Save/Load State**.
- Giữ tổng dung lượng APK **≤ 200 MB** (mục tiêu **~150 MB** khi đóng gói bộ ROM cá nhân).
- **Build 100% trên GitHub Actions** — không cần cài Android SDK/Gradle trên máy/VPS.

## 2. Phân bổ dung lượng (~150 MB target / 190 MB hard cap)
| Thành phần | Dung lượng dự kiến | Ghi chú |
| :--- | :--- | :--- |
| App Kotlin + LibretroDroid `0.13.2` | ~4–5 MB | UI Leanback thuần View/RecyclerView siêu nhẹ |
| 4 Core Libretro (`arm64-v8a` + `armeabi-v7a`) | ~5.6 MB (đã nén) | `fceumm` (NES), `snes9x` (SNES), `genesis_plus_gx` (Sega), `mgba` (GB/GBC/GBA) |
| Bản public starter (homebrew hợp pháp) | ~1 MB | Kiểm chứng ngay cài đặt, âm thanh, 2 tay cầm, shader |
| **Kho ROM cá nhân (nếu tự đóng gói bản private)** | **~135–140 MB** | Ví dụ: ~60 MB NES + ~40 MB SNES + ~20 MB Sega + ~20 MB GB/GBA |
| **Tổng APK** | **~150 MB** (hard cap **190 MB**) | CI tự động dừng nếu vượt ngưỡng |

> Ghi chú: Core **FBNeo (Arcade/NeoGeo)** nặng ~36.5 MB cho cả 2 ABI nên mặc định tắt; chỉ bật cờ `include_arcade` trên GitHub Actions khi cần.

## 3. Lộ trình triển khai
- [x] **Giai đoạn 1 — Kiến trúc & Khung Android TV**: Kotlin + `LibretroDroid 0.13.2`, Leanback banner 320×180, dark console UI, điều hướng D-Pad/LB/RB.
- [x] **Giai đoạn 2 — Tay cầm Xbox & Flydigi Dune Fox**: Tự nhận & gán P1/P2 theo `deviceId`, map chuẩn RetroPad (`A↔B`, `X↔Y`), Hall-effect triggers → `L2/R2`, tổ hợp `Select + Start` mở menu tạm dừng, Turbo ~12 Hz cho game bắn súng.
- [x] **Giai đoạn 3 — Đóng gói ROM & Quản lý dung lượng**: `scripts/pack_roms.py` quét `assets/roms/<hệ>/`, sinh `catalog.json`, cảnh báo >150 MB và chặn >180 MB ROM / >190 MB APK. Kèm tính năng **nhận ROM qua Wi-Fi (`http://<TV-IP>:8080`)** hoặc **USB** ngay trong app (`[Y]`).
- [x] **Giai đoạn 4 — CI/CD GitHub Actions & Release**: Tự động tải core từ `buildbot.libretro.com`, build `assembleRelease`, kiểm tra dung lượng APK và phát hành lên **GitHub Releases**.
- [ ] **Giai đoạn 5 — Kiểm thử thực tế trên TV**: Cài từ Browser TV, kiểm tra 2 tay cầm (Bluetooth vs 2.4GHz), kiểm tra độ trễ âm thanh và chọn bộ ROM cá nhân tối ưu ~150 MB.

## 4. Chính sách bản quyền & hướng đóng gói bộ ROM riêng
- Repo **public** chỉ chứa mã nguồn GPL-3.0 và **ROM homebrew / utility mã nguồn mở hợp pháp** (để Browser TV tải thẳng từ `/releases/latest` không cần đăng nhập GitHub).
- Với ROM thương mại bạn tự sở hữu/dump hợp pháp:
  1. Tạo **bản private** (clone/import repo này sang repo private của bạn).
  2. Thả file `.zip` (hoặc file raw `.nes`, `.sfc`, `.md`, `.gba`...) vào `app/src/main/assets/roms/<hệ>/`.
  3. Chạy `python3 scripts/pack_roms.py --zip-raw --warn-mb 150 --max-mb 180`.
  4. Push tag `v1.0.x` → GitHub Actions tự build APK ~150 MB.
  *(Hoặc không cần build lại: mở RetroTV bản public → nhấn `[Y]` → gửi game từ điện thoại/PC qua Wi-Fi trong mạng nhà.)*
