# RetroTV — Kho game hoài niệm cho Android TV

Ứng dụng giả lập retro gọn nhẹ cho **Android TV / Google TV**, điều khiển 100% bằng tay cầm **Xbox / Flydigi Dune Fox** (hỗ trợ **2 người chơi**, **Turbo bắn liên thanh**, **Save/Load State**), build hoàn toàn trên **GitHub Actions**.

## Tải trực tiếp trên Browser Android TV
1. Mở trình duyệt (**Browser** / **Downloader**) trên Android TV.
2. Vào địa chỉ: **`https://github.com/Saiky988/RetroTV/releases/latest`**
3. Tải file `RetroTV-v*.apk` và bấm **Cài đặt** (cho phép nguồn không xác định nếu TV hỏi).

## Hỗ trợ hệ máy (tải core tự động lúc build)
- **NES (4 nút)** — `fceumm`
- **SNES (Đĩa mềm)** — `snes9x`
- **Sega Genesis / SMS / GG** — `genesis_plus_gx`
- **Game Boy / GBC / GBA** — `mgba`
- *(Tùy chọn)* Bật `include_arcade` khi chạy workflow thủ công để thêm **FBNeo (Arcade/NeoGeo)** (+~36 MB cho cả 2 ABI `arm64-v8a` & `armeabi-v7a`).

## Kết nối Flydigi Dune Fox / Tay cầm Xbox
- **Bluetooth**: Tắt tay cầm → giữ **`[O] + [Y]`** khoảng 3s để vào chế độ pair (hoặc xem sách hướng dẫn) → chọn **`Xbox Wireless Controller`** trên Android TV.
- **2.4GHz USB dongle / USB-C**: Cắm thẳng cổng USB trên TV/Box (độ trễ thấp hơn Bluetooth nếu TV hỗ trợ driver XInput).
- **2 người chơi**: Kết nối 2 tay cầm, app tự gán **P1 / P2** (có thể đảo `P1 ⇄ P2` trong menu).

### Phím điều khiển nhanh
- Menu thư viện: **`D-Pad`** di chuyển • **`A`** chơi • **`LB / RB`** đổi hệ máy • **`Y`** thêm ROM qua Wi-Fi/USB
- Trong game: **`Select + Start`** (hoặc `L1 + R1 + Start`, hoặc nút `Menu` trên remote) để mở Menu (Lưu nhanh, Tải nhanh, Shader Sharp/CRT/LCD, Turbo bắn liên thanh, Đổi P1/P2, Reset, Thoát).

## Thêm game riêng của bạn
- **Cách 1 (nhanh nhất, không cần build lại)**: Mở RetroTV → nhấn **`[Y]`** → mở địa chỉ `http://<IP-TV>:8080` trên điện thoại/PC cùng Wi-Fi để tải file game lên TV (hỗ trợ `.nes`, `.sfc`, `.smc`, `.md`, `.bin`, `.gen`, `.sms`, `.gg`, `.gb`, `.gbc`, `.gba`, `.zip`).
- **Cách 2 (đóng gói sẵn ~150 MB vào APK bằng GitHub Actions)**:
  1. Đưa repo về bản **private** của bạn (không đăng ROM thương mại lên repo public).
  2. Đặt file game hợp pháp vào `app/src/main/assets/roms/<nes|snes|genesis|gb|gbc|gba>/`.
  3. Chạy `python3 scripts/pack_roms.py --zip-raw --warn-mb 150 --max-mb 180` để nén `.zip` và tạo `catalog.json`.
  4. Push tag (vd `git tag v1.0.1 && git push --tags`) → GitHub Actions tự build, kiểm tra trần **190 MB**, và xuất Release.

## Cấu trúc & Kế hoạch
Xem chi tiết tại [PLAN.md](PLAN.md) và giấy phép các ROM homebrew đi kèm tại [app/src/main/assets/roms/LICENSES.md](app/src/main/assets/roms/LICENSES.md).

## Giấy phép
- Mã nguồn **RetroTV**: **GPL-3.0** (sử dụng thư viện [LibretroDroid](https://github.com/Swordfish90/LibretroDroid)).
- Bản phát hành công khai chỉ đóng gói game/utility **homebrew mã nguồn mở hợp pháp** — không chứa ROM thương mại có bản quyền.
