# Khả năng đo và giới hạn phụ thuộc firmware

App không mặc định rằng nguồn dữ liệu nào cũng có. Lần kết nối đầu tiên, và mỗi khi `Build.FINGERPRINT` đổi sau cập nhật OTA, app chạy **Quét khả năng** ngầm. Từ 1.0.16 kết quả không còn hiện thành thẻ riêng mà nằm ở đầu tab Kết nối → Xem / sao chép nhật ký, kèm nút Quét lại khả năng đo trong hộp thoại đó. Mỗi chỉ số được gắn một trạng thái:

| Trạng thái | Ý nghĩa |
|---|---|
| Trực tiếp | đọc thẳng từ nguồn hệ thống |
| Tính toán | tính từ dữ liệu trực tiếp (ví dụ CPU % từ `/proc/stat`) |
| Ước tính | có giả định, kèm độ tin cậy (ví dụ hệ số pin kép) |
| Không đủ quyền | nguồn có thể tồn tại nhưng SELinux/quyền shell chặn |
| Firmware không hỗ trợ | nguồn không tồn tại trên bản firmware này |
| Tạm thời không có | chưa kết nối Gỡ lỗi không dây, hoặc chưa có app ở foreground để thử |

Khi một chỉ số không có, app hiện "—" và ghi rõ lý do. **Không bao giờ hiện 0 thay cho dữ liệu thiếu.**

> Cột "Trên OnePlus 13 của bạn" ghi rõ cái gì **đã thấy** trong nhật ký và tệp dò của bạn (CPH2653, OxygenOS 16.0.10.501(EX01), SELinux Enforcing), và cái gì vẫn chỉ là **dự kiến** theo mã nguồn Android 16. Kết quả quét trên máy bạn mới là kết luận cuối cùng.

## Ma trận chỉ số

| Chỉ số | Nguồn chính | Cần | Trên OnePlus 13 của bạn | Khi không có |
|---|---|---|---|---|
| FPS, frame time, Low, Smoothness | `dumpsys SurfaceFlinger --latency <tên layer trần>`. Android 16 có hai kiểu: FrameTracker (127 khung) hoặc FrameTimeline (khung của layer trong 64 khung hiển thị gần nhất, khoảng 0,5 s ở 120 Hz). App tự nhận kiểu; với FrameTimeline nó đọc khung mỗi 0,25 s để hai lần đọc luôn chồng nhau | shell | **Chưa xác minh** với tên trần. Tệp dò của bạn chỉ thử tên còn bọc `RequestedLayerState{…}` nên trả 0 dòng, đúng như mã nguồn dự đoán | "—" và lý do. Không dùng Hz màn hình để thay |
| FPS dự phòng (ước tính) | `service call SurfaceFlinger 1013`: bộ đếm khung SurfaceFlinger đã hợp thành | shell | Chưa xác minh | có FPS và frame time trung bình, không có 1% Low. Lớp phủ có thể cộng 1–2 khung/giây khi game đứng yên |
| Chọn layer của game | `dumpsys SurfaceFlinger --list` (Android 15+ in dạng `RequestedLayerState{tên …}`, app tách lấy tên), ưu tiên layer `SurfaceView[...](BLAST)` của gói đang mở, thử tối đa 4 ứng viên | shell | **Đã thấy**: tên có tiền tố mã hash, ví dụ `70b6630 SurfaceView[com.garena.game.df/com.epicgames.ue4.GameActivity](BLAST)#255104`. Bản 1.0.3 chấm điểm đúng dạng này | ghi "không tìm thấy layer" |
| App đang mở | `UsageStatsManager` (quyền được app tự cấp qua ADB ngay khi kết nối, từ 1.0.16), dự phòng `dumpsys activity activities` | quyền Usage hoặc shell | Trực tiếp | không tự theo được game |
| FPS render gốc và FPS nội suy (frame generation) | không có nguồn công khai | — | **Không hỗ trợ** | FPS báo là FPS hiển thị của layer game |
| CPU % tổng, từng nhân | chênh lệch `/proc/stat` | shell (app thường bị chặn đọc từ Android 8) | Tính toán | "—" |
| Cụm Prime / Performance | `cpufreq/policy*/related_cpus` + `cpuinfo_max_freq` | shell | Trực tiếp: cpu0–5 (Performance, khoảng 3,53 GHz) và cpu6–7 (Prime, khoảng 4,32 GHz) | chỉ hiện CPU tổng |
| GPU % (Adreno 830), nguồn 1 | `kgsl-3d0/gpu_busy_percentage` → `kgsl-3d0/gpubusy` → `/sys/kernel/gpu/gpu_busy` → `kgsl-3d0/devfreq/gpu_load` | shell + SELinux cho phép đọc sysfs kgsl | **Đã thấy: bị chặn**. SELinux từ chối shell mọi nút kgsl (chỉ `gpu_model` đọc được: Adreno830v2), mọi nút `/sys/kernel/gpu/*` và devfreq | chuyển sang nguồn 2 |
| GPU % (Adreno 830), nguồn 2 | `dumpsys gpu --gpuwork`: thời gian GPU hoạt động cộng dồn theo từng UID, do GpuService đếm bằng eBPF trên tracepoint `power/gpu_work_period` mà driver GPU phải phát (yêu cầu với máy ra mắt từ Android 14). GPU % = tổng Δ thời gian hoạt động của mọi app / Δ thời gian thực, trung bình trượt khoảng 3 s, tối đa 100 % | shell (GpuService cho uid shell dump không cần quyền DUMP) | Tính toán. **Chưa xác minh trên máy bạn**: bản 1.0.3 tự thử khi quét và ghi kết quả vào nhật ký | "Không được firmware hỗ trợ hoặc không đủ quyền". **Không suy ra từ xung nhịp** |
| Xung GPU, nguồn 1 | `kgsl-3d0/gpuclk`, `/sys/kernel/gpu/gpu_clock`, `devfreq/cur_freq` | shell | **Đã thấy: bị chặn** | chuyển sang nguồn 2 |
| Xung GPU, nguồn 2 (1.0.8) | trace `perfetto` nền: ftrace `power/gpu_frequency`, `kgsl/kgsl_gpu_frequency` (kHz) và `linux.sys_stats` devfreq mỗi 0,5 s; tệp `/data/misc/perfetto-traces/opm_gpu.pftrace` ghi mỗi giây, app đọc phần mới bằng `dd` + `base64` | shell được chạy `perfetto`; `traced_probes` được bật các sự kiện đó trên bản user | **Chưa xác minh**. Quét khả năng chạy thử 2,5 s và ghi số điểm, dải MHz, nguồn | "—"; "GPU sức thực" để trống, vòng GPU dùng GPU bận và ghi nhãn "bận". **Trên OnePlus 13 (nhật ký 10/11/2026, bản 1.0.17):** trace thử 2057 byte, không có sự kiện xung và không có devfreq. Từ 1.0.18 kết quả này chỉ là "chưa thấy": trace vẫn chạy khi đo game, thêm `kgsl/kgsl_pwrlevel`; quét dò thêm `/sys/class/devfreq/*/cur_freq` và sự kiện `kgsl/*`, `power/clock_set_rate` |
| GPU sức thực (1.0.8, tên cũ "GPU theo sức tối đa") | GPU bận × xung / xung tối đa (mức cao nhất đã thấy, hoặc bảng SoC: SM8750 1100 MHz, **ước tính**). Từ 1.0.17 xung lấy theo lúc GPU chạy, từ sự kiện ftrace `power/gpu_work_period` trong cùng trace perfetto | cần cả GPU bận và xung GPU; cách mới cần `traced_probes` được bật `power/gpu_work_period` | Tính toán. **Chưa xác minh** máy cho ghi sự kiện này; quét khả năng ghi số sự kiện thấy trong 2,5 s, nhật ký ghi "GPU sức thực: xung theo lúc GPU chạy" hoặc "… dùng xung trung bình theo thời gian (cách cũ)" | "—"; thiếu sự kiện thì dùng xung trung bình theo thời gian như 1.0.16 |
| GPU của game (1.0.8) | gpuwork, chỉ UID của game | như GPU bận | Tính toán | "—" |
| Xung CPU từng cụm (1.0.7) | `cpufreq/policy*/stats/time_in_state` (trung bình trong khoảng đọc), `scaling_cur_freq` (dự phòng), `scaling_max_freq` (trần xung) | shell | Chưa xác minh. Cùng thư mục với `cpuinfo_max_freq` mà máy bạn đã cho đọc, nên nhiều khả năng đọc được | "—"; nghi phạm "xung chưa kịp tăng"/"trần xung bị hạ" không được xét |
| CPU sức thực (1.0.15) | % bận từng nhân (`/proc/stat`) × xung TB cụm / `cpuinfo_max_freq`, gộp theo trọng số xung tối đa. Từ 1.0.17, ở Chuyên sâu: thêm lần đọc nhẹ `/proc/stat` + `time_in_state` mỗi 0,25 s, xung từng nhân lấy theo trọng số thời gian bận trong từng bước | cần CPU % và xung CPU từng cụm; cách chia bước cần `time_in_state` | Tính toán, **ước lượng**. Xung từ `time_in_state` chưa xác minh; dự phòng `scaling_cur_freq` (khi đó không chia bước được và quay về cách cũ, nhật ký ghi rõ) | "—"; vòng CPU dùng CPU bận và ghi nhãn "CPU bận" |
| CPU từng luồng của game (1.0.7) | `pidof -s <gói>` rồi `/proc/<pid>/task/*/schedstat` (thời gian chạy, ns), dự phòng `/proc/<pid>/task/*/stat`; tên luồng từ `comm` | shell (nhóm readproc, như lệnh `top`) | Chưa xác minh | "—"; nghi phạm "nghẽn một luồng" không được xét |
| Áp lực hệ thống PSI (1.0.7) | `/proc/pressure/{cpu,memory,io}`, dòng `some`, chênh lệch `total` (µs) → ms chờ mỗi giây | shell, kernel bật PSI (Android dùng PSI cho lmkd) | Chưa xác minh | "—"; nghi phạm "thiếu RAM"/"chờ đọc bộ nhớ"/"tranh CPU" không được xét |
| Nhiệt độ pin | `ACTION_BATTERY_CHANGED` | không cần | Trực tiếp | — |
| Nhiệt độ CPU / GPU / vỏ máy | `dumpsys thermalservice`, nhiệt độ có kiểu (CPU=0, GPU=1, BATTERY=2, SKIN=3) | shell | Chưa chắc. Tùy HAL nhiệt của OnePlus có khai báo kiểu đó hay không | "—". Không gọi một cảm biến chưa rõ loại là "nhiệt CPU" |
| Trạng thái nhiệt (throttling) | `PowerManager.getCurrentThermalStatus` | không cần | Trực tiếp | — |
| Dòng / áp / bộ đếm pin | `BatteryManager` (CURRENT_NOW, CHARGE_COUNTER, ENERGY_COUNTER), `EXTRA_VOLTAGE`, đối chiếu `power_supply/battery` | không cần (sysfs cần shell) | Dòng và áp: trực tiếp, nhưng **đơn vị và miền cell/pack phải suy luận**. ENERGY_COUNTER thường không có | công suất "—" |
| Công suất xả pin | áp × dòng × hệ số pin kép | như trên | Ước tính, kèm độ tin cậy | "—" khi không xác định được dòng |
| RAM hệ thống | `ActivityManager.MemoryInfo` | không cần | Trực tiếp | — |
| RAM của riêng game | — | — | Không hỗ trợ trong bản này | — |
| Tần số quét màn hình | `Display.getRefreshRate` | không cần | Trực tiếp (LTPO 1–120 Hz) | Chỉ để tham khảo, **không phải FPS game** |

## Riêng cho OnePlus 13

Thông số công khai mà app dựa vào. Tôi chưa đối chiếu được trên máy thật:
- SoC Snapdragon 8 Elite (SM8750): 2 nhân Oryon Prime khoảng 4,32 GHz và 6 nhân Oryon Performance khoảng 3,53 GHz. App **không gán cứng** số nhân. Nó đọc cụm từ `cpufreq/policy*` và chọn cụm có xung tối đa cao nhất làm "Prime". Nếu firmware báo cấu trúc khác, app vẫn đúng theo cấu trúc thực tế.
- GPU Adreno 830 dùng driver `kgsl`, nên các đường dẫn `kgsl-3d0` được thử trước.
- Màn hình LTPO 1–120 Hz, khoảng 3168×1440. Vì Hz thay đổi liên tục nên càng không thể dùng Hz làm FPS.
- Pin khoảng 6000 mAh, sạc nhanh bằng cấu trúc 2 cell nối tiếp (theo mô tả trong yêu cầu của bạn; tôi chưa xác minh từ tài liệu chính thức của OnePlus trong môi trường này). Đây là lý do có mô hình pin kép.
- Mã máy app nhận là OnePlus 13: CPH2653, CPH2655, CPH2649, PJZ110. Máy khác vẫn chạy được, nhưng tab Kết nối sẽ cảnh báo.

## Danh sách giới hạn phụ thuộc firmware

1. **GPU %**: OxygenOS 16 chặn shell đọc sysfs `kgsl` (đã thấy trên máy bạn). App dùng `dumpsys gpu --gpuwork` thay thế. Hai nguồn đo khác nhau một chút: kgsl đo chu kỳ bận của GPU, gpuwork đo thời gian GPU có việc của từng app, cộng lại rồi giới hạn 100 %. Vì driver báo mỗi khoảng chậm tới 1–2 s, số GPU % trễ khoảng 1 s so với game và được làm mượt khoảng 3 s. Thỉnh thoảng hệ thống xóa bảng đếm: app bỏ qua đúng lần đó, không hiện số sai. Nếu driver không phát `gpu_work_period`, app ghi "Không được firmware hỗ trợ" thay vì đoán.
1b. **Xung GPU** (1.0.8): sysfs bị chặn, nên app thử perfetto. Nếu firmware không cho bật sự kiện xung GPU và không có devfreq của GPU, "GPU sức thực" để trống. Trace nền có thể còn chạy nếu app bị hệ thống giết đột ngột; nó tự dừng sau tối đa 2 giờ và bị dọn ở lần đo kế tiếp.
2. **Nhiệt CPU/GPU/vỏ máy**: phụ thuộc HAL nhiệt có khai báo cảm biến theo kiểu hay không. Nhiệt pin luôn có.
3. **Công suất**: đơn vị dòng (µA hay mA), dấu, và việc số liệu là của cell hay pack khác nhau giữa các bản firmware. App tự suy luận và ghi độ tin cậy. Nếu sai, bạn có thể ép ×1 hoặc ×2.
4. **`dumpsys SurfaceFlinger --latency`**: Android 16 có cờ `deprecate_frame_tracker`. Khi cờ bật, lịch sử chỉ còn 64 khung hiển thị gần nhất và app phải đọc mỗi 0,25 s (tốn pin hơn một chút so với 0,5 s). Khi game đứng yên, bảng trống và app không phân biệt được "0 FPS" với "mất layer", nên các giây đó lấy từ bộ đếm khung hợp thành (ghi "ước tính") thay vì ghi 0. Nếu sau này cả hai nguồn đều bị bỏ, FPS sẽ báo "Firmware không hỗ trợ".
5. **Frame generation / nội suy khung hình** của OnePlus (nếu bật trong Game Assistant): app thấy FPS hiển thị của layer, không tách được FPS render gốc.
6. **Game nhiều layer** hoặc game vẽ qua layer không phải `SurfaceView`: app chọn ứng viên tốt nhất và ghi tên layer vào báo cáo (mục Nguồn & chất lượng). Hiếm khi có thể chọn sai layer.
7. **Gỡ lỗi không dây** cần Wi-Fi và tự tắt sau khi khởi động lại hoặc đổi mạng. Đây là hành vi của Android, app không vượt qua được.
8. **Quản lý pin của OxygenOS** có thể dừng dịch vụ nền. Hãy đặt OP Monitor là "Không hạn chế".

## Benchmark hiệu chuẩn (1.0.22) — chưa chạy trên máy thật

Cần xác nhận từ nhật ký (dòng `bench`): trace có sự kiện `power/cpu_frequency` không; cảnh GPU ngoài màn hình (EGL pbuffer + FBO 2048×2048) có chạy và xung GPU lên tới đâu; số mức xung CPU thu được ở tải 25/50/75 %; xung CPU cao nhất app thường được phép lên so với `cpuinfo_max_freq`.

## Máy khác (1.0.27) — chưa có máy nào được kiểm chứng

Mỗi máy mới cần một báo cáo từ nút "Gửi báo cáo khả năng đo". Các dòng cần xem: "GPU Usage", "Xung GPU", "Dò GPU Mali", các mục "thermal zone của kernel", "Nguồn điện kernel khai báo".
