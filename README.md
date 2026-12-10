# OP Monitor (OnePlus Performance Monitor)

Ứng dụng Android đo **FPS, khung hình, CPU/GPU, nhiệt độ, công suất pin kép (dual-cell) và phân tích nguyên nhân khựng (stutter culprit)** — tối ưu cho **OnePlus 13** (Snapdragon 8 Elite, Adreno 830, OxygenOS 16 / Android 16) và hỗ trợ rộng cho các máy Android 11+ khác.

- **Gói ứng dụng**: `com.opmonitor.performance` | **Phiên bản**: `v1.0.33` (`versionCode 34`) | **Tên hiển thị**: **Monitor**
- **Yêu cầu**: Android 11 trở lên (`minSdk 30`, `targetSdk 36`), máy ARM.
- **Không cần root & không cần Shizuku**: tự ghép nối **Gỡ lỗi không dây (Wireless Debugging)** ngay trên máy để chạy quyền `shell` (chỉ đọc theo danh sách lệnh cố định). Hỗ trợ thêm đọc trực tiếp qua `su` cho máy đã root (KernelSU / Magisk / APatch).
- **Sạch 100%**: không quảng cáo, không tài khoản, không gửi dữ liệu ra ngoài.

---

## Tải APK cài đặt ngay (Releases)

Tải trực tiếp tệp **`Performance_Monitor.apk`** tại mục **[Releases](https://github.com/clonegeminitda-cmd/monitor/releases/latest)** và cài đặt trực tiếp lên điện thoại Android 11+.

### Lưu ý nhanh sau khi cài
1. Cho phép quyền **Thông báo** (dùng cho dịch vụ đo nền và ô nhập mã ghép nối 6 số).
2. Trên OxygenOS: vào **Cài đặt → Pin → Monitor → Cho phép hoạt động nền / Không hạn chế** để hệ thống không tắt dịch vụ khi chơi game lâu.
3. Mở tab **Kết nối** trong app và làm theo hướng dẫn ghép nối Gỡ lỗi không dây một lần duy nhất (hoặc cấp quyền `su` nếu máy đã root).

> Xem hướng dẫn sử dụng chi tiết từng màn hình, công thức chỉ số và xử lý sự cố tại **[README_VI.md](README_VI.md)**, bảng khả năng thiết bị tại **[DEVICE_CAPABILITIES.md](DEVICE_CAPABILITIES.md)** và kết quả kiểm thử tại **[TEST_RESULTS.md](TEST_RESULTS.md)**.

---

## Tính năng chính

- **Đo FPS & khung hình chuyên sâu**: lớp phủ FPS trực tiếp, phân vị khung hình, tự phát hiện đoạn game khóa FPS, phân tích nghi phạm gây khựng (`CulpritAnalyzer`).
- **Giám sát phần cứng đầy đủ**: tải/xung CPU, tải/xung GPU, nhiệt độ, tự nhận **pin kép (dual-cell)** và công suất tiêu thụ, độ phân giải render của game.
- **Benchmark hiệu chuẩn 1 phút**: tích hợp bài test CPU/GPU Scene ngay trong ứng dụng.
- **Lưu lịch sử & xuất dữ liệu**: lưu phiên đo trong SQLite cục bộ, xem biểu đồ báo cáo chi tiết và xuất **CSV / JSON**.
- **Hỗ trợ kích hoạt Scene ADB**: tuỳ chọn bật `scene-daemon` trực tiếp từ app khi cần.

---

## Chỉnh sửa & Build từ mã nguồn

Dự án sử dụng chuỗi build tự chủ trong `buildSrc/` tải hoàn toàn từ **Maven Central** — **không cần Android SDK và không cần Android Gradle Plugin (AGP)**. Chỉ cần **JDK 21** và kết nối mạng tới Maven Central là có thể test và build ra APK hoàn chỉnh.

### 1. Clone & chạy toàn bộ unit test + smoke test

```bash
git clone https://github.com/clonegeminitda-cmd/monitor.git
cd monitor

# Linux / macOS
./gradlew test

# Windows PowerShell
.\gradlew.bat test
```

### 2. Tạo khóa ký riêng (nếu bạn tự build bản chỉnh sửa)

Khóa ký phát hành gốc không được đưa lên kho công khai. Để tự đóng gói APK trên máy của bạn, tạo một khóa PKCS12 với alias `opm`:

```bash
keytool -genkeypair -v -storetype PKCS12 -keystore my-dev.p12 -alias opm -keyalg RSA -keysize 2048 -validity 10000
```

### 3. Build & ký file APK

```bash
# Linux / macOS
./gradlew packageApk -Popm.keystore=/duong/dan/my-dev.p12 -Popm.keystorePassword=MAT_KHAU_CUA_BAN

# Windows PowerShell
.\gradlew.bat packageApk -Popm.keystore=C:\duong\dan\my-dev.p12 -Popm.keystorePassword=MAT_KHAU_CUA_BAN
```

*(Hoặc thiết lập qua biến môi trường `OPM_KEYSTORE` và `OPM_KEYSTORE_PASSWORD`.)*

File APK xuất ra tại: `app/build/outputs/OnePlus_Performance_Monitor.apk`.

---

## Cấu trúc mã nguồn

```text
monitor/
├── README.md                          # Tổng quan, link tải APK & hướng dẫn build nhanh
├── README_VI.md                       # Tài liệu hướng dẫn chi tiết tiếng Việt
├── DEVICE_CAPABILITIES.md             # Danh mục nguồn dữ liệu & giới hạn theo firmware
├── TEST_RESULTS.md                    # Nhật ký kiểm thử tự động & thực tế
├── LICENSE                            # Giấy phép MIT
├── buildSrc/                          # Chuỗi đóng gói APK thuần Kotlin (AxmlEncoder, ArscEncoder, ApkPackager...)
└── app/src/
    ├── main/kotlin/com/opmonitor/performance/
    │   ├── adb/                       # Ghép nối SPAKE2, TLS ADB, PrivilegedShell (whitelist), RootShell, SceneAdb
    │   ├── monitoring/                # Thu thập FPS, CPU, GPU, DualCellBattery, CapabilityScanner, MonitorEngine
    │   ├── analysis/                  # Phân tích khung hình, LockDetector, CulpritAnalyzer
    │   ├── benchmark/                 # Benchmark hiệu chuẩn & GPU Scene
    │   ├── data/                      # SQLite SessionStore & Exporter (CSV/JSON)
    │   ├── service/ & overlay/        # Dịch vụ nền & lớp phủ FPS nổi
    │   └── ui/                        # Giao diện thuần Android View & ChartView
    └── test/                          # Unit tests (JUnit + Robolectric)
```

---

## Đóng góp (Contributing)

Hoan nghênh mọi đóng góp, sửa lỗi hoặc hỗ trợ thêm dòng máy/chipset mới:
1. **Fork** repository này và tạo nhánh tính năng (`git checkout -b feat/ten-tinh-nang`).
2. Chỉnh sửa mã nguồn trong `app/src/main/kotlin/` và bổ sung test trong `app/src/test/kotlin/`.
3. Đảm bảo `./gradlew test` pass 100% trước khi mở **Pull Request**.

## License

Phát hành theo giấy phép **MIT** — xem [LICENSE](LICENSE).
