# OP Monitor (OnePlus Performance Monitor)

App đo FPS và hiệu năng cá nhân, tối ưu cho **OnePlus 13** (Snapdragon 8 Elite, Adreno 830, OxygenOS 16 / Android 16).
Không cần root và không cần Shizuku. App tự kết nối vào **Gỡ lỗi không dây** của chính máy để có quyền `shell`.

- Gói: `com.opmonitor.performance`, phiên bản 1.0.29 (versionCode 30), tên hiển thị từ 1.0.26 là **Monitor**
- Yêu cầu: Android 11 trở lên (minSdk 30 từ 1.0.27, targetSdk 36), máy ARM, có Wi-Fi. Mới được kiểm chứng trên OnePlus 13 chạy Android 16; xem mục "Máy khác OnePlus 13"
- Không quảng cáo, không tài khoản, không gửi dữ liệu ra ngoài

> **Trạng thái:** APK đã build, ký và kiểm tra tự động. Tôi **chưa chạy app trên OnePlus 13 thật hay trên máy ảo nào**.
> Xem `TEST_RESULTS.md` để biết cái gì đã kiểm chứng và cái gì chưa.

---

## 1. Cài đặt

1. Chép `OnePlus_Performance_Monitor.apk` vào máy và mở nó. Cho phép "Cài ứng dụng không rõ nguồn gốc" cho trình quản lý tệp.
2. Play Protect có thể cảnh báo vì app không đến từ Play Store. Chọn **Chi tiết → Vẫn cài đặt**.
3. Mở app và cho phép thông báo. Thông báo dùng cho trạng thái đo và cho ô nhập mã ghép nối.
4. Nên làm trên OxygenOS: **Cài đặt → Pin → (OP Monitor) → Cho phép hoạt động nền / Không hạn chế**.
   Nếu không làm, OxygenOS có thể tắt dịch vụ đo khi bạn chơi game lâu.

## 2. Ghép nối lần đầu (chỉ làm một lần)

Mở tab **Kết nối**. Các bước sau cũng được hướng dẫn ngay trong app.

1. Bật Tùy chọn nhà phát triển: Cài đặt → Giới thiệu thiết bị → Phiên bản → chạm 7 lần vào **Số hiệu bản dựng**.
2. Kết nối Wi-Fi. Mạng không cần có Internet, nhưng Gỡ lỗi không dây chỉ chạy khi có Wi-Fi.
3. Trong app, bấm **Mở Tùy chọn nhà phát triển** (từ 1.0.23 chỉ còn một nút này). App bắt đầu chờ mã ghép nối và hiện một thông báo "Đang chờ mã ghép nối…".
4. Bật **Gỡ lỗi không dây**, chạm vào dòng chữ "Gỡ lỗi không dây", rồi chọn **Ghép nối thiết bị bằng mã ghép nối**.
5. Khi mã 6 số hiện ra, app nhận thấy (qua mDNS) và ô nhập mã tự nảy lên ở đầu màn hình, giống Shizuku: vừa nhìn mã vừa gõ. Nếu nó không nảy lên (máy chặn thông báo nổi), kéo thanh thông báo xuống và bấm **Nhập mã ghép nối**. Sau 3 phút không thấy mã, ô nhập mã vẫn hiện trong thanh thông báo.
6. Khi thông báo báo thành công, quay lại app. Trạng thái sẽ là "Đã kết nối (quyền shell)". Ngay lúc kết nối, app tự cấp cho chính nó hai quyền "Truy cập dữ liệu sử dụng" và "Hiển thị trên ứng dụng khác" (xem bên dưới), bạn không phải bấm gì thêm.


**Sau khi khởi động lại máy hoặc đổi Wi-Fi**, Android tự tắt Gỡ lỗi không dây. Bạn chỉ cần bật lại, không phải ghép nối lại. App tự kết nối lại sau mỗi 8 giây khi đang đo.

Từ 1.0.16, nút **Cấp quyền qua ADB** đã bỏ. Mỗi lần kết nối, app kiểm tra hai quyền "Truy cập dữ liệu sử dụng" (để nhận diện app đang mở mà không cần dumpsys) và "Hiển thị trên ứng dụng khác" (lớp phủ FPS). Thiếu quyền nào thì app tự cấp qua kết nối shell (từ 1.0.18: `pm grant` trước, vì OxygenOS 16 từ chối `appops set` từ shell với lỗi thiếu `MANAGE_APP_OPS_MODES`; `appops set … allow` vẫn được thử sau). Trên OnePlus 13 cả hai lệnh đều bị từ chối (nhật ký 10/11/2026): OxygenOS chặn shell cấp quyền trừ khi bạn bật **Tắt giám sát quyền** (Disable permission monitoring) trong Tùy chọn nhà phát triển; tên mục có thể hơi khác theo bản ROM, và tôi chưa xác nhận trên máy bạn. Không bật thì cấp tay "Truy cập dữ liệu sử dụng" trong Cài đặt là đủ, rồi hiện một thông báo ngắn "Đã tự cấp quyền: …". Đủ cả hai thì không chạy lệnh gì. Nếu cấp không được, thông báo nói rõ quyền nào còn thiếu để bạn bật tay trong Cài đặt. Bấm **Kết nối** khi đã kết nối cũng kiểm tra lại. Lưu ý: nếu bạn tự tắt một trong hai quyền trong Cài đặt, lần kết nối sau app sẽ bật lại.

### Quyền shell có nghĩa là gì

Quyền `shell` (uid 2000) **không phải root**. Nó đọc được những gì SELinux cho phép miền `shell`: `dumpsys`, `/proc/stat` và một số nút sysfs. App chỉ chạy các lệnh **đọc** nằm trong danh sách cố định ở `adb/PrivilegedShell.kt`. Không có chỗ nào cho phép chạy lệnh tùy ý. Có hai ngoại lệ. Một là lệnh tự cấp hai quyền trên cho chính app (`appops set com.opmonitor.performance …`), chỉ chạy khi còn thiếu quyền. Hai là nút **Kích hoạt Scene ADB** (mục bên dưới): nó chạy script kích hoạt của chính Scene, script này chép và chạy `scene-daemon` trong `/data/local/tmp`. Bạn không bấm thì lệnh này không bao giờ chạy. App không ghi kernel, không đổi governor, không đổi giới hạn GPU hay nhiệt, không đụng SELinux.

Khóa RSA mà app dùng để ghép nối được tạo trên máy và mã hóa bằng một khóa AES nằm trong Android Keystore (`noBackupFilesDir/adbkey.enc`). Bạn có thể xóa khóa ở tab Kết nối → **Xóa khóa ghép nối**, và thu hồi nó ở Tùy chọn nhà phát triển → Thu hồi ủy quyền gỡ lỗi USB.

### Máy đã root (từ 1.0.33)

Nếu máy đã root (KernelSU, Magisk, APatch), app đọc bằng quyền root, theo thứ tự:
1. App tự gọi `su`. Bạn cho phép **Monitor** trong trình quản lý root (KernelSU → Superuser). Cách này **không cần bật gỡ lỗi không dây**.
2. Nếu app chưa được cho phép, khi kết nối gỡ lỗi không dây app chuyển mọi lệnh qua `su` của shell (KernelSU cho Shell sẵn).

Với root, app đọc được bộ đếm của driver GPU (thời gian GPU bận ở từng mức xung), áp lực CPU/RAM/bộ nhớ (PSI), trần xung GPU do nhiệt, và tự cấp quyền Truy cập dữ liệu sử dụng. Các lệnh vẫn là các lệnh đọc cố định như ở quyền shell, chỉ chạy bằng root. Tắt ở Cài đặt → Đo → "Dùng quyền root".

### Bật ADB mode cho Scene (từ 1.0.13)

Scene (`com.omarea.vtools`) bật ADB mode bằng một lệnh shell mà nó bảo bạn chạy từ máy tính: `sh /storage/emulated/0/Android/data/com.omarea.vtools/up.sh`. Script này do Scene tự tạo; nó chép `scene-daemon` và busybox vào `/data/local/tmp` rồi chạy daemon dưới quyền shell, sau đó Scene nói chuyện với daemon. OP Monitor có sẵn quyền shell qua Gỡ lỗi không dây, nên chạy được đúng lệnh đó ngay trên máy. Scene không bị sửa và vẫn cập nhật bình thường.

Cách dùng (tab Kết nối → **SCENE ADB MODE**):
1. Lần đầu: mở Scene, chọn ADB mode để Scene tạo tệp `up.sh` và `daemon`. Không cần làm theo hướng dẫn máy tính của Scene.
2. Trong OP Monitor, kết nối gỡ lỗi không dây rồi bấm **Kích hoạt Scene ADB**. App báo một trong các kết quả: đã bật, đang chạy sẵn, chưa cài Scene, chưa có tệp kích hoạt, hoặc đã chạy script nhưng daemon không lên. Phần chữ Scene in ra được ghi vào nhật ký chẩn đoán.
3. Mở Scene. Nếu Scene còn báo chưa kết nối, đóng hẳn Scene rồi mở lại.

- **Khởi động lại daemon:** tắt `scene-daemon` rồi chạy lại script, dùng khi Scene bị treo kết nối.
- **Tự kích hoạt khi kết nối** (mặc định tắt): mỗi lần OP Monitor kết nối gỡ lỗi không dây, ví dụ sau khi khởi động lại máy, app tự chạy lệnh nếu daemon chưa chạy.
- Daemon tắt khi khởi động lại máy. Chức năng chỉ cần root của Scene vẫn không dùng được, vì đây là quyền shell giống ADB mode chạy từ máy tính.
- **Chưa xác minh trên máy bạn:** test chạy lệnh thật trong shell với Scene giả lập. Tôi chưa chạy với Scene thật trên OnePlus 13.

## 3. Đo

1. Tab **Đo** → **Hiện lớp phủ**. Lớp phủ hiện dạng nút nhỏ "▶ Đo FPS".
2. Mở game rồi **chạm vào lớp phủ** để bắt đầu đo. **Không cần chọn app**: app đo game đang mở, tìm layer của game trong SurfaceFlinger và ghi phiên. Nếu chạm khi chưa mở game, app chờ game đầu tiên được mở.
3. **Chạm lớp phủ lần nữa** để dừng. Phiên được lưu nếu dài hơn mức tối thiểu (mặc định 15 giây), và lớp phủ báo "Đã lưu …" trong 5 giây. Một lần đo chỉ ghi một game: mở app khác thì phiên tạm dừng; quay lại thì đo tiếp; rời quá 30 giây thì phiên tự dừng và được lưu (bỏ phần thời gian đã rời game).
4. Nút **Bắt đầu đo / Dừng đo** và **Ẩn lớp phủ** cũng có trong thông báo của app. Khi bật **Khóa vị trí, chạm xuyên qua** (từ 1.0.24): lúc hiện lên lớp phủ kéo và chạm được như thường; chạm để bắt đầu đo; sau khi đo được 2 giây lớp phủ mới khóa và cho chạm xuyên qua; dừng bằng nút **Dừng đo** trong thông báo, dừng xong lớp phủ lại bình thường. Khi bật khóa, thông báo không có nút Bắt đầu đo. Vòng CPU/GPU đổi đỏ từ 70 % (cố định từ 1.0.24, đã bỏ thanh chỉnh); vòng RAM đổi đỏ từ 90 %.
5. Tab **Lịch sử** liệt kê mọi game đã đo. Chạm vào game để xem các phiên, chạm vào một phiên để xem báo cáo, hoặc tích từ 2 phiên trở lên để **So sánh**.

**Bỏ giây đầu phiên** (từ 1.0.8): mỗi phiên bỏ 3 giây đầu sau khi bạn chạm bắt đầu đo (chỉnh 0–15 s trong Cài đặt → Đo), vì lúc đó game còn đang chuyển cảnh. Phiên được tính bắt đầu từ sau đoạn bỏ.

**Bỏ giây cuối phiên:** mỗi phiên bỏ 5 giây cuối (chỉnh 0–15 s trong Cài đặt → Đo), kể cả khi phiên tự dừng vì bạn rời game. Màn hình kết thúc trận hay lúc với tay bấm dừng vì thế không bị tính. Mức tối thiểu để lưu phiên được xét sau khi đã cắt.

**Đoạn khóa FPS:** nhiều game tự hạ FPS ở một số màn hình, ví dụ Genshin Impact và Wuthering Waves về 30 FPS khi mở bản đồ, game MOBA về 60 khi nổ trụ. Máy cũng có thể tự khóa FPS khi quá nóng. App nhận ra và tách hai loại này. Ô AVG, 1% Low trong báo cáo là cả phiên; dòng vàng trên cùng là số đã bỏ đoạn game tự khóa. Xem mục 4.

Dừng đo rồi bắt đầu lại luôn tạo một vòng đo mới sạch: luồng lấy mẫu mới, bộ đếm khung hình mới. Giây nào không có dữ liệu được lưu là **trống** chứ không phải 0, và biểu đồ để trống chỗ đó chứ không kẻ đường ngang.

### Lớp phủ FPS

Chỉnh trong **Cài đặt → Lớp phủ FPS**. Có ba kiểu:
- **Mini**: FPS và frame time.
- **Chuẩn**: FPS, frame time, vòng CPU % và GPU %, nhiệt pin.
- **Pro**: tự chọn mục, gồm cả 1% Low gần đây, nhân Prime, RAM, nhiệt CPU, công suất pin, thời gian, và (từ 1.0.7) nhân bận nhất, luồng nặng nhất của game, xung cụm Prime, (từ 1.0.8) GPU của riêng game và xung GPU.

CPU, GPU (và RAM nếu bật trong Pro) hiện bằng **vòng tròn nhỏ**: độ dài cung là %, chữ CPU/GPU/RAM nằm trong vòng (từ 1.0.28 không còn số %). Vòng CPU/GPU đỏ từ 70 %, RAM từ 90 %. Sức thực là sức máy đang chạy / sức tối đa; không đo được xung nhịp thì vòng tự chuyển sang CPU/GPU bận. Đường nhiệt độ trên biểu đồ báo cáo luôn là nhiệt pin (từ 1.0.28 bỏ mục chọn).

Đáy lớp phủ có **đường FPS 30 giây**: mỗi điểm là FPS của một giây đã ghi, vạch xanh mờ là mốc mượt, chỗ thiếu dữ liệu để trống. Tắt được trong Cài đặt.

Kiểu **Xếp ngang** xếp các mục nối tiếp trên một dòng. Khung luôn rộng vừa đủ cho mọi mục đã chọn (bản 1.0.5 trở về trước tính sai vị trí nên mục cuối có thể bị khuất).

Chấm nhỏ ở góc: đỏ là đang ghi, vàng là đang chờ game hoặc tạm dừng. Kéo để di chuyển; lớp phủ luôn nằm gọn trong màn hình, và mỗi lần Hiện lớp phủ nó về lại góc trên bên trái. Bật **Khóa vị trí** để chạm xuyên qua xuống game, và Android giới hạn độ đậm tối đa 80 %. Từ 1.0.16, nút tròn nhỏ ▶/■ cạnh lớp phủ đã bỏ: khi khóa, bạn bắt đầu và dừng đo bằng nút **Bắt đầu đo / Dừng đo** trong thông báo của OP Monitor (kéo thanh thông báo xuống). Dòng chữ của thông báo ghi rõ đang đo hay chưa và lớp phủ đang khóa. Khi không khóa, chạm lớp phủ vẫn bắt đầu/dừng như cũ, nút trong thông báo cũng dùng được.

**Thông báo không gạt bỏ được khi lớp phủ còn hiện.** Từ Android 14, Android cho phép gạt cả thông báo "đang chạy" của dịch vụ nền, nên app không chặn được thao tác gạt. Thay vào đó, ngay khi bị gạt (kể cả bấm "Xóa tất cả"), app đăng lại thông báo đó. Thông báo chỉ thật sự biến mất khi bạn bấm **Ẩn lớp phủ**. Thay đổi trong Cài đặt áp dụng ngay.

### Chế độ lấy mẫu

| Chế độ | Đọc khung hình | Đọc CPU/GPU | Ghi chú |
|---|---|---|---|
| Tiết kiệm | mỗi 1 s | mỗi 2 s | nhẹ pin nhất |
| Cân bằng (mặc định) | mỗi 0,5 s | mỗi 1 s | khuyên dùng |
| Chuyên sâu | mỗi 0,25 s | mỗi 0,5 s, thêm một lần đọc CPU nhẹ xen giữa (CPU 4 lần/giây) | để soi giật lag ngắn; CPU sức thực chia bước 0,25 s (từ 1.0.17) |

Ở mọi chế độ, **mọi khung hình** đều được lấy từ lịch sử khung của SurfaceFlinger. Chế độ chỉ đổi tần suất đọc, không đổi độ chính xác FPS, miễn là lịch sử không bị tràn giữa hai lần đọc.

Lịch sử đó có hai kiểu. FrameTracker giữ 127 khung, đủ cho mọi chế độ. FrameTimeline (Android 16 khi cờ `deprecate_frame_tracker` bật) chỉ giữ khung trong 64 khung hiển thị gần nhất, khoảng 0,5 s ở 120 Hz. App tự nhận kiểu ở lần đọc đầu. Nếu là FrameTimeline, khi đang đo nó đọc khung mỗi 0,25 s ở mọi chế độ, còn CPU/GPU vẫn theo bảng trên.

## 4. Các chỉ số và công thức

Báo cáo được viết gọn. Phía trên chỉ có 8 ô số chính (AVG, 1% Low, MIN, độ mượt, số lần khựng, nhiệt pin cao nhất, công suất, mWh), một dòng kết luận nghi phạm chính, biểu đồ FPS + nhiệt, (từ 1.0.8) biểu đồ **CPU % · GPU %** và biểu đồ **xung CPU · GPU** (trục trái: xung Prime và Performance; trục phải: xung GPU, MHz), rồi 5 lần khựng nặng nhất. Từ 1.0.15, ngay trong bảng tổng có thêm 4 ô **CPU sức thực** và **GPU sức thực** (TB và cao nhất) và một biểu đồ nhỏ hai đường sức thực theo thời gian, cùng vạch khựng. Biểu đồ CPU % · GPU % phía dưới cũng vẽ sức thực, còn "CPU bận"/"GPU bận" là đường phụ bật được. Màn hình chính hiện ô CPU dạng "sức thực · bận", như GPU. Bảng so sánh phiên có thêm hàng CPU/GPU sức thực TB (phiên đo trước 1.0.15 không có CPU sức thực). Cả ba biểu đồ có cùng vạch khựng để dóng thời điểm. Mọi thứ khác (MAX, phương sai, 5%/0,1% Low, frame time, CPU/GPU, toàn bộ danh sách khựng, năng lượng, nguồn đo) nằm trong mục **Chi tiết**, chạm để mở. Chạm tên đường dưới mỗi biểu đồ để bật/tắt: biểu đồ FPS có thêm công suất; biểu đồ CPU/GPU có thêm GPU bận, nhân bận nhất, luồng nặng nhất, GPU của game; biểu đồ xung có thêm trần xung Prime. Các đường phụ mặc định ẩn để không chồng nét. Chụm hai ngón để phóng to, chạm để xem giá trị, chạm hai lần để đặt lại.

| Chỉ số | Cách tính |
|---|---|
| FPS mỗi giây | số khung hình mà layer của game thực sự hiển thị (present timestamp từ SurfaceFlinger) trong giây đó. Không dùng tần số quét màn hình. Nếu không có timestamp, app dùng bộ đếm khung hợp thành của SurfaceFlinger (`service call SurfaceFlinger 1013`) và ghi giây đó là **ước tính** |
| AVG FPS | n × 1000 / Σ frame time = số khung / thời gian. Từ 1.0.10, khoảng game đứng hình trên 1 giây được tính (bản cũ loại chúng như "tạm dừng", nên AVG cao hơn FPS của các giây). Chỉ bỏ thời gian không có dữ liệu khung: tắt màn hình, rời game, mất dữ liệu, giây ước tính. Vì vậy AVG ≈ trung bình FPS từng giây; phần Chi tiết có thêm dòng "AVG theo giây" để đối chiếu với Scene. Lưu ý app bỏ 3 giây đầu và 5 giây cuối (màn tải, màn kết thúc), nên AVG thường cao hơn app đo cả phiên; đặt cả hai về 0 trong Cài đặt → Đo nếu muốn so sát với Scene |
| MAX / MIN FPS | lớn nhất / nhỏ nhất trong các giây **đã đo được**. Giây mất dữ liệu không tính là 0 |
| VARIANCE | phương sai tổng thể của chuỗi FPS theo giây, đơn vị FPS². Báo cáo cũng ghi độ lệch chuẩn |
| ≥N FPS Smoothness | % khung hình có frame time ≤ 1000/N ms + 0,5 ms dung sai vsync. Từ 1.0.28, mốc N của mỗi phiên tự tính: lấy các giây trong phút đầu phiên, giữ nửa số giây có FPS cao nhất, lấy FPS trung bình của nửa đó rồi, từ 1.0.31, đổi sang mốc phổ biến gần nhất trong 30, 45, 60, 90, 120, 144, 165, 185 (cách đều hai mốc thì lấy mốc cao hơn). Phiên cũ được đổi theo khi mở bản 1.0.31. Phiên chưa đủ 5 giây đo được thì dùng 60. Trong báo cáo vẫn đổi được sang mốc cố định 30–120 để xem thử |
| Giây đạt ≥N FPS | % số giây có FPS ≥ N (nằm ở phần chi tiết độ mượt) |
| 1% Low (ô chính) | từ 1.0.12, theo lựa chọn của bạn: trung bình FPS của 1 % số giây thấp nhất (ít nhất 1 giây), giống cách Scene hiện, không cao hơn AVG. Lớp phủ, lịch sử và so sánh dùng cùng số này. Lớp phủ tính từ đầu phiên, cần ít nhất 10 giây |
| 1% / 5% / 0,1% Low theo khung (Chi tiết) | 1000 / P99, P95, P99,9 của frame time: FPS mà 99 / 95 / 99,9 % khung đạt được, không cao hơn AVG. Cần tối thiểu 100 / 20 / 1000 khung. Số này bắt được nhịp hình bị lặp mà FPS từng giây không thấy. Ví dụ game khóa 60 FPS có 1,6 % khung hiện 33 ms thì 1% Low theo khung là 30, còn theo giây vẫn khoảng 55. Khi chênh nhiều như vậy, báo cáo ghi một dòng giải thích ngay dưới các ô số. Dòng "TB 1% khung chậm nhất" (1000 / trung bình 1 % khung chậm nhất) nhạy hơn nữa với vài khung rất dài |
| Độ phân giải game (1.0.9) | kích thước game thực sự vẽ (Source Crop của layer game trong bảng HWC của SurfaceFlinger, `dumpsys SurfaceFlinger --hwclayers`), đọc 5 s sau khi bắt đầu rồi mỗi phút. Không phải độ phân giải màn hình: nhiều game vẽ thấp hơn rồi GPU phóng lên. Hiện cạnh thời lượng ở đầu báo cáo, trong phần Nguồn đo, và là mục Pro của lớp phủ |
| Ổn định nhịp khung | % khung có độ chênh frame time so với khung trước ≤ max(2 ms, 20%) |
| Giật (stutter) | khung dài ≥2 lần trung vị của 31 khung ngay trước nó và dài thêm ít nhất 8 ms. Mức vừa: ≥3 lần trung vị hoặc ≥50 ms. Mức nặng: ≥5 lần hoặc ≥100 ms. Các khung giật cách nhau ≤500 ms gộp thành một lần. FPS thấp kéo dài: dưới 75% FPS trung vị của phiên trong ≥3 giây liền |
| CPU % | từ chênh lệch `/proc/stat`. Có CPU tổng, trung bình cụm Prime (cụm có xung tối đa cao nhất, trên OnePlus 13 là cpu6–7) và cụm Performance (cpu0–5) |
| GPU bận | ưu tiên độ bận của kgsl. Trên OnePlus 13 SELinux chặn kgsl, nên app dùng `dumpsys gpu --gpuwork`: tổng thời gian GPU hoạt động của mọi app trong khoảng đo, chia cho thời gian thực, tối đa 100 %, trung bình trượt khoảng 3 s (trễ khoảng 1 s). Báo cáo ghi rõ nguồn nào đã dùng. Đây là thời gian GPU có việc, **không xét xung**: GPU chạy kín ở xung thấp vẫn là 100 % |
| Xung GPU (1.0.8) | đọc nút sysfs nếu được; nếu bị chặn, app chạy một **trace perfetto nền** chỉ ghi sự kiện đổi xung (`power/gpu_frequency`, `kgsl/kgsl_gpu_frequency`) và giá trị devfreq mỗi 0,5 s. Lấy trung bình theo thời gian trên cùng cửa sổ với GPU bận. Từ 1.0.17, trace ghi thêm sự kiện `power/gpu_work_period` (khoảng thời gian GPU chạy việc của từng app) để tính GPU sức thực. Trace chỉ đọc, không chỉnh gì, bị xóa khi dừng theo dõi. **Từ 1.0.18:** lần quét khả năng không thấy xung GPU không còn bị coi là "máy không hỗ trợ", vì driver chỉ báo khi xung đổi mà lúc quét màn hình đứng yên. App chạy trace khi đo game, ghi thêm sự kiện `kgsl/kgsl_pwrlevel`, và sau khoảng 30 giây đo sẽ ghi vào nhật ký trace thực sự chứa gì. **Từ 1.0.21 (sau khi máy bạn xác nhận có xung GPU qua trace):** trace được chạy ngay khi bạn bấm Hiện lớp phủ và chạy suốt lúc lớp phủ còn hiện, để phiên đo có xung GPU từ giây đầu; nó dừng khi Ẩn lớp phủ. Driver chỉ báo khi xung đổi, nên nếu GPU giữ nguyên một mức xung từ trước khi trace chạy thì phải đợi lần đổi đầu tiên mới có số. Quét khả năng cũng dò thêm các thiết bị devfreq và liệt kê sự kiện kgsl của kernel (các dòng "Dò xung GPU" trong nhật ký) |
| GPU sức thực (1.0.8, trước đây gọi là "GPU theo sức tối đa") | GPU bận × xung GPU / xung tối đa. Đây là cách trợ lý trò chơi tính: GPU bận 90 % ở 300/1100 MHz chỉ dùng khoảng 25 % sức. Xung tối đa là mức cao nhất app đã thấy trên máy, hoặc bảng SoC (Adreno 830 ≈ 1100 MHz, **ước tính**) khi chưa thấy mức cao hơn. Báo cáo ghi rõ đã dùng nguồn nào. Không có xung thì để trống, không đoán. **Từ 1.0.17:** xung trong công thức là xung **lúc GPU thật sự chạy**, không phải xung trung bình theo thời gian. App lấy từng khoảng làm việc của GPU (sự kiện `gpu_work_period`, mỗi khoảng tối đa khoảng 1 s), nhân phần bận của khoảng đó với xung đang chạy trong khoảng đó, rồi cộng lại. Ví dụ: 1 giây GPU bận 10 % ở 300 MHz rồi 1 giây bận 90 % ở 900 MHz. Cách cũ nhân 50 % bận với xung TB 600 MHz; cách mới lấy xung theo lúc bận là 840 MHz, nên sức thực cao hơn và gần thực tế hơn. Nếu máy không cho ghi sự kiện này, app quay về cách cũ. Báo cáo (Chi tiết) ghi cách nào đã dùng |
| CPU sức thực (1.0.15) | **Ước lượng** phần sức CPU thực sự dùng, không phải thời gian bận. Mỗi nhân: % bận (`/proc/stat`) × xung TB của cụm trong cùng khoảng đọc (`time_in_state`, dự phòng `scaling_cur_freq`) / xung tối đa phần cứng của cụm (`cpuinfo_max_freq`). Gộp cả chip theo trọng số xung tối đa: trên OnePlus 13, chỉ 2 nhân Prime chạy kín ở 4,32 GHz cho khoảng 29 %, không phải 25 %. Nhân tắt tính là sức bỏ trống. Dùng `cpuinfo_max_freq` chứ không dùng `scaling_max_freq`, nên khi chế độ game hoặc nhiệt hạ trần xung, sức thực **không lên được 100 %**: đó là sức bị khóa, đúng ý "đang dùng bao nhiêu phần sức chip". Hạn chế: hiệu năng không tăng đúng tỷ lệ với xung (chờ RAM, khác kiến trúc nhân), và xung TB tính cả lúc nhân nghỉ ở mức xung đó. Có thêm sức thực riêng cụm Prime và Performance. Không có xung thì để trống. **Từ 1.0.17, ở chế độ Chuyên sâu:** app đọc CPU thêm một lần nhẹ giữa hai lần đọc chính, chia mỗi lần đọc 0,5 s thành hai bước 0,25 s, và lấy xung của mỗi nhân theo trọng số thời gian bận của chính nó trong từng bước. Nhân chạy kín ở xung cao một nửa thời gian rồi nghỉ ở xung thấp không còn bị kéo xuống bởi xung lúc nghỉ. Phần biến động nhanh hơn 0,25 s (bộ điều xung đổi xung mỗi vài ms) vẫn không thấy được. Ở Tiết kiệm và Cân bằng, cách tính giữ như cũ. Vì sao không dùng `cpuidle`: số liệu này chỉ cho biết mỗi nhân ngủ bao lâu, giống cột idle của `/proc/stat`, chứ không cho biết nhân ngủ ở xung nào, nên không tách được phần xung lúc nghỉ |
| Vì sao không tính theo watt | Điện tăng nhanh hơn nhiều so với xung (nửa xung có thể chỉ tốn khoảng 1/4 điện), và máy không có cảm biến điện riêng cho CPU hay GPU, chỉ đo được dòng tổng từ pin. Vì vậy % theo watt không phản ánh phần sức đã dùng |
| GPU của game (1.0.8) | phần thời gian GPU của riêng UID game trong gpuwork, không cộng app khác hay giao diện hệ thống |
| Nhiệt độ | nhiệt độ có kiểu từ Thermal HAL (`dumpsys thermalservice`): pin, CPU, GPU, vỏ máy. Chỉ ghi "CPU" khi HAL báo đúng loại CPU |
| Công suất (W) | công suất **xả pin** = điện áp × dòng × hệ số pin kép. Đây không phải công suất CPU/GPU. Bỏ qua các giây đang sạc |
| Năng lượng (mWh) | tích phân hình thang của công suất. Không nối qua khoảng trống quá 3 giây |

### Pin kép tự nhận (từ 1.0.28)

"Tự động" trong Cài đặt → Pin kép giờ làm theo thứ tự: (1) máy nằm trong danh sách đã kiểm chứng thì dùng hệ số của máy đó (hiện chỉ có OnePlus 13: ×2); (2) máy khác thì so mức điện áp và dung lượng suy ra từ bộ đếm điện tích với **dung lượng định mức của chính máy** (lấy từ hồ sơ điện năng của Android) thay vì con số 6000 mAh cố định trước đây; (3) chưa đủ số đo thì dùng ×1 và ghi "chưa xác minh". Chọn "Ép ×1/×2" vẫn thắng mọi thứ trên. Cài đặt ghi rõ máy bạn đang được nhận diện thế nào.

### Máy khác OnePlus 13 (từ 1.0.27)

App cài được từ **Android 11** và thử thêm các nguồn số của những dòng chip khác. Tất cả phần dưới đây **chưa chạy trên máy thật nào**, nên khi cài lên máy mới hãy bấm tab Kết nối → **Gửi báo cáo khả năng đo** và gửi lại báo cáo.

| Mục | Nguồn được thử thêm |
|---|---|
| GPU bận | Mali: `/sys/class/misc/mali0/device/utilization` và `/sys/devices/platform/*mali*/utilization` (Exynos, Tensor, Kirin, MediaTek); MediaTek GED: `/sys/kernel/ged/hal/gpu_utilization`, `/sys/module/ged/parameters/gpu_loading`; Exynos: `/sys/kernel/gpu/gpu_busy`; Kirin: `/sys/class/devfreq/gpufreq/mali_ondemand/utilisation` |
| Xung GPU | Mali: `cur_freq`, `clock`; MediaTek GED: `/sys/kernel/ged/hal/current_freqency`; Exynos: `/sys/kernel/gpu/gpu_clock`; mọi thiết bị devfreq có tên chứa gpu, kgsl hoặc mali |
| Nhiệt CPU/GPU/vỏ | vẫn ưu tiên Thermal HAL của Android. Loại nào HAL không có thì lấy từ `/sys/class/thermal/thermal_zone*` theo tên vùng (cpu, BIG/MID/LITTLE, mtktscpu, gpu, G3D, skin, mtktsAP…) |
| Pin | vẫn dùng BatteryManager của Android (chung cho mọi máy). Báo cáo ghi thêm mọi nguồn trong `/sys/class/power_supply` và `dumpsys battery` để đối chiếu đơn vị dòng điện |

Các đường dẫn trên là giao diện công khai của kernel và driver (kgsl, Mali kbase, MediaTek GED, khung thermal, power_supply). Tôi không sao chép mã hay tệp của Scene. Nút nào hãng chặn bằng SELinux thì app không đọc được, giống mọi app chạy bằng quyền shell.

Riêng **Android 11**: hệ thống chưa cho app lấy "khóa xuất TLS" mà bước ghép nối cần (có từ Android 12), nên APK kèm thư viện Conscrypt (thêm khoảng 1,6 MB, chỉ nạp trên Android 11). Trên Android 11–13 không có `dumpsys gpu --gpuwork`, nên máy nào chặn hết nút GPU thì không có GPU bận.

### Benchmark hiệu chuẩn 1 phút (từ 1.0.22)

Tab **Kết nối → Benchmark hiệu chuẩn (1 phút) → Chạy benchmark**. Cần đang kết nối gỡ lỗi không dây và không có phiên đo nào đang chạy. Nên chạy khi máy mát, không sạc, không bật tiết kiệm pin, giữ app ở trước mặt. Mất khoảng 55 giây, máy sẽ ấm lên.

| Bước | Đo gì | Dùng để làm gì |
|---|---|---|
| CPU 1 luồng hết sức (8 s) | số việc/giây của nhân nhanh nhất và xung nó đạt | xem máy có cho lên xung tối đa không |
| CPU 1 luồng ở tải 25/50/75 % (15 s) | số việc/giây ở nhiều mức xung khác nhau | khớp "hiệu năng ∝ xung^alpha"; alpha < 1 nghĩa là xung cao lợi ít hơn tỉ lệ thẳng |
| CPU mọi nhân (13 s) | sức của một nhân mỗi cụm, và máy giữ được bao nhiêu sau 13 s | trọng số khi cộng các cụm nhân |
| GPU cảnh nặng ngoài màn hình (22 s) | xung GPU cao nhất máy đạt được | mốc 100 % của GPU sức thực |

Kết quả được lưu trong máy và dùng cho mọi phiên đo sau đó. Phần nào không đo được hoặc không đủ tin (xem điều kiện trong TEST_RESULTS.md) thì không dùng, và phần tóm tắt ghi rõ lý do. "Điểm/giây" là đơn vị riêng của app, không so được với Geekbench hay AnTuTu. Nút **Xóa hiệu chuẩn** đưa sức thực về cách tính cũ. Nên chạy lại sau khi cập nhật hệ điều hành.

### Tên gọi độ phân giải (từ 1.0.14)

Mỗi độ phân giải hiện kèm tên gọi, tính theo cạnh ngắn (số "p"). Dấu "+" nghĩa là màn dài hơn 16:9, như mọi điện thoại hiện nay.

| Cạnh ngắn | Tên | Ví dụ |
|---|---|---|
| 2160 | 4K | 3840×2160 |
| 1440 | 2K (QHD) / 2K (QHD+) | 2560×1440 / 3168×1440 (màn OnePlus 13 ở chế độ 2K) |
| 1080 | FHD / FHD+ | 1920×1080 / 2376×1080 (OnePlus 13 ở chế độ FHD+) |
| 720 | HD / HD+ | 1280×720 / 1600×720 |
| 540 | qHD | 960×540 |
| 480 | SD | 854×480 |

Kích thước không theo chuẩn, thường gặp khi game render thấp hơn màn hình rồi phóng to, hiện dạng "960p · giữa HD và FHD". Lưu ý: điện thoại gọi 1440p là "2K", còn chuẩn điện ảnh DCI 2K là 2048×1080. Lớp phủ chỉ hiện tên ngắn (FHD+, 2K+) với kích thước chuẩn.

### Đoạn game tự khóa FPS

Một giây được coi là game tự khóa khi đủ cả ba điều kiện:
- FPS của giây đó nằm trong ±1,5 quanh một mốc khóa phổ biến (20, 24, 25, 30, 40, 45, 48, 50, 60, 72, 90).
- Ít nhất 75 % khung hình trong giây có frame time cách 1000/mốc không quá 20 %, tức khung hình đều. Game bị tụt FPS vì nặng thì khung không đều, nên không bị nhận nhầm.
- Mốc khóa thấp hơn hẳn mức chính của phiên: không quá 80 % của FPS ở phân vị 80 theo giây. Game bạn đặt 60 FPS và chạy 60 suốt phiên thì không bị bỏ gì.

Từ 3 giây liền ở cùng một mốc trở lên thì thành một đoạn. Giây chuyển tiếp ngay trước và sau đoạn cũng được bỏ, nếu FPS giây đó dưới 90 % mức chính. Giây chỉ có FPS ước tính (không có frame time từng khung) không bao giờ bị bỏ, vì không kiểm tra được độ đều.

**Máy khóa vì nóng hay game tự khóa (từ 1.0.30).** Mỗi đoạn khóa được xem là do máy nóng khi có một trong ba dấu hiệu, xét trong đoạn và 5 giây ngay trước nó:
- Android báo trạng thái nhiệt từ mức 2 (vừa) trở lên ở ít nhất nửa số giây của đoạn.
- Nhiệt pin từ 46 °C trở lên.
- Nhiệt pin từ 43 °C trở lên và trần xung cụm Prime đang bị hạ xuống dưới 90 % trần cao nhất trong phiên.

Không có dấu hiệu nào thì là game tự khóa. Phiên không có số nhiệt thì mọi đoạn đều coi là game tự khóa. Các ngưỡng này là ước lượng của tôi, chưa đối chiếu với máy thật.

**Cách tính số (từ 1.0.30).** Ô AVG, 1% Low, MIN và Mượt trên cùng báo cáo, số trong Lịch sử và các hàng chính của So sánh là **cả phiên**, không bỏ gì. Dòng chữ vàng ở đầu báo cáo ghi AVG và 1% Low **đã bỏ đoạn game tự khóa**; So sánh có thêm hàng "AVG bỏ game khóa" và "1% Low bỏ game khóa". Đoạn máy khóa vì nóng không bao giờ bị bỏ, vì đó là sức thật của máy; báo cáo ghi nó bằng dòng chữ đỏ và tô đỏ nhạt trên biểu đồ. Mục giật lag vẫn không tính đoạn game tự khóa. Mục "Đoạn khóa FPS" liệt kê từng đoạn kèm nhiệt pin; **chạm một đoạn** để đổi giữa bỏ và tính nếu app nhận nhầm. Phiên cũ được tính lại một lần khi mở bản 1.0.30. Phần "bỏ giây cuối" chỉ áp dụng cho phiên mới.

### Nghi phạm của mỗi lần khựng

Từ 1.0.7, mỗi lần đọc hệ thống (khoảng 1 lần/giây ở chế độ Cân bằng) app đọc thêm, đều chỉ đọc:
- **Xung từng cụm CPU**: trung bình trong khoảng đọc, từ `cpufreq/policy*/stats/time_in_state`, và trần xung hiện tại (`scaling_max_freq`), thứ bị hạ khi máy nóng.
- **CPU từng luồng của game**: `/proc/<pid>/task/*/schedstat`. 100 % nghĩa là một nhân chạy kín. CPU tổng 30 % vẫn có thể có một luồng 100 %.
- **Áp lực hệ thống (PSI)**: `/proc/pressure/{cpu,memory,io}`, số ms mỗi giây mà tác vụ phải chờ CPU, chờ dọn/nén RAM hoặc chờ đọc bộ nhớ.

Mỗi lần khựng được gắn một nghi phạm theo thứ tự bằng chứng mạnh nhất, xét giây khựng và giây kế tiếp:

| Nghi phạm | Điều kiện |
|---|---|
| Thiếu RAM | chờ RAM ≥ 20 ms trong giây đó |
| Chờ đọc bộ nhớ | chờ I/O ≥ 50 ms (thường là game nạp dữ liệu) |
| Nghẽn một luồng | luồng nặng nhất của game ≥ 90 % một nhân |
| GPU kín tải | GPU sức thực ≥ 90 % (từ 1.0.8, khi có xung GPU). Không có xung thì GPU bận ≥ 95 %, và lời giải thích ghi rõ điều đó. GPU bận cao ở xung thấp không bị coi là nghẽn |
| Xung CPU chưa kịp tăng | một cụm bận ≥ 60 % mà xung ≤ 60 % mức tối đa |
| Trần xung bị hạ | trần xung Prime ≤ 85 % mức tối đa **và** cụm Prime bận ≥ 60 % đang chạy sát trần (xung TB ≥ 90 % trần). Từ 1.0.8: xung vốn thấp hơn trần nhiều thì trần không phải nguyên nhân, nên không bị gắn nhãn này. Lời giải thích ghi trần cố định cả phiên (thường do chế độ game) hay bị hạ lúc đó (nhiệt, giới hạn nguồn) |
| Tranh CPU | chờ CPU ≥ 100 ms và ≥ 2 lần mức của 10 giây trước |
| Nhiệt cao | trạng thái nhiệt hệ thống ≥ 2 |
| Không thấy nghẽn phần cứng | không nguồn nào kín tải: thường do chính game (nạp shader, nạp dữ liệu, xử lý của game) |

Vì mẫu hệ thống lấy khoảng 1 lần/giây, một đỉnh tải rất ngắn bị pha loãng. Nghi phạm nghĩa là "thứ đang kín tải lúc khựng", **không phải kết luận chắc chắn**. Muốn soi kỹ hơn, dùng chế độ Chuyên sâu (2 lần/giây). Nếu bạn thấy khựng mà báo cáo không có khung dài nào ở thời điểm đó, thường là do mạng (ping), không phải do khung hình. Phiên đo bằng bản cũ hiện "Thiếu dữ liệu".

Danh sách khựng đầy đủ còn ghi CPU/GPU/nhiệt lúc khựng so với 10 giây trước, kèm ghi chú "chỉ là trùng thời điểm".

Trang **So sánh** hiện số liệu và chênh lệch giữa các phiên. Khi điều kiện thử khác nhau (mức pin ban đầu lệch hơn 15%, nhiệt ban đầu lệch hơn 3 °C, có/không sạc, thời lượng hoặc độ phân giải khác), app **không kết luận** phiên nào tốt hơn.

### Pin kép (dual-cell)

OnePlus 13 sạc nhanh bằng pin 2 cell nối tiếp. Tùy firmware, dòng và áp mà Android báo có thể là của 1 cell hoặc cả pack, nên công suất có thể lệch đúng ×2. App tự đoán:
- đơn vị dòng (µA hay mA) và dấu của dòng xả;
- mức điện áp: 2,8–4,8 V là cell, 5,6–9,6 V là pack;
- dung lượng đầy suy ra = charge counter / %pin. Khoảng 6000 mAh với áp cell nghĩa là hệ số ×1; khoảng 3000 mAh với áp cell nghĩa là ×2;
- kiểm tra chéo dòng tích phân với charge counter.

Từ 1.0.16, thẻ "Hiệu chuẩn pin kép" ở tab Kết nối đã bỏ; việc hiệu chuẩn vẫn chạy ngầm như cũ. Kết quả, độ tin cậy và ghi chú nằm ở đầu tab Kết nối → **Xem / sao chép nhật ký**. Nếu bạn đã đối chiếu với đồng hồ đo ngoài, có thể ép ×1 hoặc ×2 trong Cài đặt.

### Quét khả năng đo (chạy ngầm)

Lần đầu kết nối, và mỗi khi bản firmware hoặc cách quét thay đổi, app tự quét xem máy cho đọc nguồn nào (FPS, GPU %, xung GPU, nhiệt, pin…) để chọn nguồn đo. Từ 1.0.16, thẻ "Khả năng đo trên máy này" ở tab Kết nối đã bỏ, nhưng việc quét vẫn chạy như cũ. Muốn biết vì sao một chỉ số hiện "—", mở tab Kết nối → **Xem / sao chép nhật ký**: phần đầu nhật ký liệt kê từng khả năng đo, trạng thái và nguồn. Nút **Quét lại khả năng đo** nằm ngay trong hộp thoại nhật ký đó (cần đang kết nối).

## 5. Xuất dữ liệu

Trong báo cáo, chọn **Xuất CSV** hoặc **Xuất JSON**. App dùng trình chọn tệp của Android nên không cần quyền bộ nhớ.
- CSV: mỗi giây một dòng. Ô trống nghĩa là không đo được, cột `quality` ghi lý do.
- JSON (`schemaVersion` 1): nguồn dữ liệu, thống kê, sự kiện giật kèm tương quan, mẫu theo giây và chất lượng đo.

## 6. Quyền app xin và lý do

| Quyền | Dùng để |
|---|---|
| INTERNET | mở socket tới `127.0.0.1` (adbd của chính máy). Không kết nối ra ngoài |
| ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE | biết có Wi-Fi không, lấy IP của máy để lọc kết quả mDNS |
| FOREGROUND_SERVICE, FOREGROUND_SERVICE_SPECIAL_USE | giữ việc đo chạy khi bạn đang ở trong game |
| POST_NOTIFICATIONS | thông báo đang đo, ô nhập mã ghép nối |
| SYSTEM_ALERT_WINDOW | lớp phủ FPS |
| PACKAGE_USAGE_STATS | biết app nào đang mở để tự theo game |
| QUERY_ALL_PACKAGES | hiện tên và biểu tượng game trong lịch sử |

## 7. Khóa ký APK

APK được ký bằng APK Signature Scheme v2 với khóa riêng `opm-release.p12`.
- Alias `opm`. Mật khẩu không ghi trong mã nguồn hay tài liệu; khi build phải truyền `-Popm.keystorePassword=...` (hoặc biến môi trường `OPM_KEYSTORE_PASSWORD`).
- Chứng chỉ SHA-256: `69:C1:F2:01:A4:72:3A:51:F4:F9:9E:D3:F2:FF:41:8D:E2:F1:79:D1:C4:B1:D4:17:0C:6C:0C:97:50:A4:FF:1E`.

Khóa được gửi **riêng**, không nằm trong gói mã nguồn. Hãy giữ kỹ: muốn cài bản cập nhật đè lên bản cũ mà không mất dữ liệu thì phải ký bằng đúng khóa này. **Đừng đưa khóa lên kho mã công khai.** Nếu bạn build lại bằng khóa khác, phải gỡ bản cũ trước (sẽ mất lịch sử đo).

## 8. Cách build từ mã nguồn

Môi trường tôi dùng không vào được Maven của Google (`dl.google.com` bị chặn). Vì vậy dự án **không dùng Android Gradle Plugin, AndroidX, Room hay Compose**. Toàn bộ chuỗi công cụ được dựng lại từ thư viện trên Maven Central:

| Bước | Công cụ |
|---|---|
| API Android 36 để biên dịch | `org.robolectric:android-all:16-robolectric-13921718` (chỉ dùng lúc biên dịch) |
| Biên dịch | Kotlin 1.9.25, JVM target 1.8, lambda/SAM/nối chuỗi biên dịch thành class thường (không có invokedynamic) |
| Dex | `com.jakewharton.android.repackaged:dalvik-dx:16.0.1` |
| Manifest nhị phân, resources.arsc, icon | `buildSrc` tự viết: `AxmlEncoder`, `ArscEncoder`, `IconGenerator` |
| Kiểm tra bytecode | `BytecodeGuard` chặn invokedynamic; `IndyStripper` thay thân 6 hàm stdlib dùng invokedynamic (app không gọi chúng) |
| Đóng gói + ký | `ApkPackager` (zip căn lề 4 byte) + `com.android.tools.build:apksig:2.3.0` (v2, tự kiểm tra lại chữ ký) |
| UI là View thuần, lưu trữ là SQLite của framework | không cần thư viện ngoài |

Yêu cầu: JDK 21 và mạng tới Maven Central.

```bash
# test (JUnit thuần + Robolectric cho giao diện/cơ sở dữ liệu)
./gradlew test

# APK ký bằng khóa của bạn
./gradlew packageApk -Popm.keystore=/đường/dẫn/opm-release.p12
#   mật khẩu: -Popm.keystorePassword=... (bắt buộc, không ghi trong mã); alias khóa phải là "opm"
#   hoặc dùng biến môi trường OPM_KEYSTORE / OPM_KEYSTORE_PASSWORD
# kết quả: app/build/outputs/OnePlus_Performance_Monitor.apk
```

Robolectric 4.16 cần vài lớp của `androidx.test:monitor`, thư viện chỉ có trên Maven của Google. Thư mục `app/src/test/java/androidx/test/` chứa bản thay thế tối thiểu, **chỉ dùng cho test** và không nằm trong APK.

Cấu trúc mã nguồn (`app/src/main/kotlin/com/opmonitor/performance/`):
- `adb/`: SPAKE2 + ghép nối, giao thức ADB qua TLS, danh sách lệnh whitelist, quản lý kết nối, thông báo nhập mã
- `monitoring/`: bộ phân tích dumpsys/proc/sysfs, bộ gom khung hình, mô hình pin kép, vòng lấy mẫu, quét khả năng thiết bị
- `analysis/`: thống kê FPS, phân vị, phát hiện giật, năng lượng
- `data/`: SQLite, xuất CSV/JSON
- `service/`, `overlay/`, `ui/`: dịch vụ nền, lớp phủ, giao diện

## 9. Giới hạn đã biết

- Cần Wi-Fi để bật Gỡ lỗi không dây. Android tắt nó sau khi khởi động lại hoặc đổi mạng.
- Các chỉ số phụ thuộc firmware (GPU %, nhiệt CPU, đơn vị dòng pin) có thể không có trên một số bản OxygenOS. Khi đó app ghi "Không được firmware hỗ trợ hoặc không đủ quyền" thay vì đoán. Chi tiết ở `DEVICE_CAPABILITIES.md`.
- Game dùng nhiều layer hoặc đổi layer (ví dụ giữa sảnh và trận) được đánh dấu "đổi layer" trong chất lượng đo.
- Nếu một lần đọc trễ quá lâu khiến lịch sử khung bị tràn (FrameTracker: khoảng 1 s ở 120 FPS; FrameTimeline: khoảng 0,5 s), các giây bị hụt được để **trống** và ghi vào chất lượng đo, không bị tính sai.
- Xung GPU qua perfetto phụ thuộc firmware có cho trace sự kiện xung GPU hay đọc devfreq không. Quét khả năng tự thử và ghi kết quả ở dòng "Xung GPU (perfetto)". Xung tối đa của Adreno 830 trong bảng là ước tính; app thay bằng mức cao nhất đã thấy khi nó lớn hơn.
- GPU % từ gpuwork là thời gian GPU có việc, không phải chu kỳ bận của kgsl như Scene có thể đang dùng, nên hai app có thể lệch nhau vài phần trăm. Nó cũng trễ khoảng 1 s nên một cú giật rất ngắn có thể không khớp đúng giây với đỉnh GPU.
