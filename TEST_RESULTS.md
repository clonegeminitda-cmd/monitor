# Kết quả kiểm thử — Monitor (trước là OP Monitor) 1.0.33

## Bản 1.0.33 (đo bằng quyền root)

- **Khảo sát trên máy bạn (OnePlus 13, KernelSU-Next 3.4.2, chỉ đọc):** root đọc được nút GPU kgsl (`gpubusy`, `gpu_clock_stats`, `freq_table_mhz` 14 mức 160–1100 MHz, `max_clock_mhz` 1100, `thermal_pwrlevel`), PSI `/proc/pressure/*`, `power_supply` và `oplus_chg` (dung lượng còn 2182 mAh, thực tế đầy 5702 mAh, SOH 97 %, 660 chu kỳ), toàn bộ thermal zone. `service call SurfaceFlinger 1013` không có trên ROM này. Dòng pin trong sysfs cập nhật chậm và chỉ theo mA, không hơn số app đang đọc.
- **Root trong app:** app tự gọi `su` (cần cho phép "Monitor" trong KernelSU); nếu bị từ chối thì chuyển mọi lệnh qua `su` của shell khi đang kết nối gỡ lỗi không dây (KernelSU đã cho Shell). Với cách thứ nhất không cần bật gỡ lỗi không dây nữa. Cài đặt → Đo → "Dùng quyền root" (mặc định bật).
- **GPU chính xác hơn:** GPU bận và xung lấy từ `gpu_clock_stats` (thời gian GPU bận ở từng mức xung, đơn vị µs, cộng dồn). Hai lần đọc cho ra % bận của cả khoảng thời gian và xung trung bình theo lúc GPU chạy, nên "GPU sức thực" = Σ(thời gian bận × xung) / (thời gian × xung tối đa), không còn lấy mẫu. Có số ngay từ giây đầu, không cần trace perfetto. Xung tối đa lấy từ driver (1100 MHz).
- **Máy khóa vì nóng:** lưu trần xung GPU do khung nhiệt đặt (`thermal_pwrlevel`) mỗi giây (cột mới `gpu_cap`, CSDL v5, CSV `gpu_cap_mhz`). Đoạn khóa FPS có trần GPU bị hạ ở ít nhất nửa số giây được coi là máy khóa vì nóng.
- **Áp lực CPU/RAM/bộ nhớ (PSI)** đọc được với root, nên nghi phạm khựng có thêm "chờ RAM", "chờ bộ nhớ".
- **Quyền Truy cập dữ liệu sử dụng:** app tự cấp được bằng root. Thông báo "chưa cấp được" không còn hiện mỗi lần kết nối khi chỉ thiếu quyền này (app đọc app đang mở qua shell).
- **Test:** thêm 5 test (bảng xung MHz/Hz, % bận và xung theo lúc bận từ số đo thật trên máy bạn, trộn nhiều mức xung, gói lệnh cho su không hỏng ký tự, trần GPU vì nhiệt). **181/181 đạt.** Biên dịch thử Android 11 vẫn chỉ còn lỗi trong các lớp đã bọc. APK ký cùng khóa.
- **Chưa xác minh trên máy:** app tự gọi `su` (KernelSU phải cho phép app); thời gian thực của một vòng đọc khi chạy qua su; `thermal_pwrlevel` có tăng khi máy nóng thật không.

## Bản 1.0.32 (pin tụt mỗi phiên)

- **Pin tụt:** mức pin lúc bắt đầu trừ lúc kết thúc phiên. Báo cáo có ô "PIN TỤT" ở hàng số liệu đầu (thay ô TỔNG mWh; số mWh chuyển xuống dưới con số %, hoặc ghi "có sạc" nếu phiên có cắm sạc, khi đó số pin tăng hiện dạng "+3%" màu xanh). Chi tiết ghi thêm %/giờ cho phiên từ 1 phút. Lịch sử ghi "pin 5%" ở mỗi phiên, So sánh có hàng "Pin tụt". Phiên cũ được tính lại một lần (STATS_V 9).
- **Giới hạn:** Android chỉ báo pin theo từng 1 %, nên phiên ngắn có thể hiện 0–1 % dù có tốn pin; con số mWh chính xác hơn cho phiên ngắn.
- **Khóa ký:** bỏ mật khẩu mặc định khỏi `app/build.gradle.kts` và README; build giờ bắt buộc truyền `-Popm.keystorePassword`. Khóa và chứng chỉ không đổi.
- **Test:** thêm 1 test (pin tụt, có sạc, thiếu dữ liệu) và kiểm tra ô PIN TỤT trong test giao diện. **176/176 đạt.** APK ký cùng khóa.

## Bản 1.0.31 (mốc mượt theo mốc FPS phổ biến)

- **Mốc mượt:** trung bình nửa số giây nhanh nhất trong phút đầu được đổi sang mốc gần nhất trong 30, 45, 60, 90, 120, 144, 165, 185. Cách đều hai mốc (ví dụ 52,5) thì lấy mốc cao hơn, vì nửa nhanh nhất thường vẫn thấp hơn mức khóa thật của game một chút. Áp dụng cho lớp phủ, màn Đo, báo cáo, Lịch sử và So sánh. Phiên cũ được đổi mốc và tính lại độ mượt một lần (STATS_V 8).
- **Test:** thêm 1 test (làm tròn về mốc, hòa thì lấy mốc cao, mốc cũ đã lưu cũng được đổi), sửa 2 test cũ theo cách tính mới. **175/175 đạt.** APK ký cùng khóa.

## Bản 1.0.30 (xóa nhiều phiên, máy khóa vì nóng, báo cáo đổi cách hiện số)

- **Benchmark:** kết quả còn 4–5 dòng (thời điểm, điểm CPU 1 nhân và đa nhân, giữ sức sau 13 giây, GPU, phần dùng cho sức thực). Kết quả cũ đã lưu cũng hiện theo dạng ngắn. Chi tiết và ghi chú chuyển vào Nhật ký.
- **Lịch sử:** tích một phiên trở lên thì hiện thùng rác đỏ nhỏ ở góc trên bên phải; bấm sẽ hỏi lại rồi xóa các phiên đã tích. Danh sách game tự tải lại khi quay về.
- **Máy khóa FPS vì nóng:** mỗi đoạn khóa được xét trạng thái nhiệt Android, nhiệt pin và trần xung Prime để tách khỏi game tự khóa. Đoạn vì nóng luôn được tính vào số, ghi chữ đỏ, tô đỏ nhạt trên biểu đồ, và có trong Lịch sử, So sánh, tệp xuất (`cause`, `fps_heat_capped`).
- **Báo cáo:** dòng chữ vàng lên đầu thẻ số liệu và ghi AVG, 1% Low đã bỏ đoạn game tự khóa. Ô AVG, 1% Low (và cả MIN, Mượt, Chi tiết FPS để không mâu thuẫn nhau) là cả phiên. Lịch sử và So sánh theo cùng cách; phiên cũ được tính lại một lần (STATS_V 7).
- **Test:** thêm 5 test (nóng 46 °C, trạng thái nhiệt, ấm nhưng trần xung không hạ, đoạn nóng không bị bỏ, xóa phiên bằng thùng rác) và sửa test benchmark và đoạn khóa theo cách hiện số mới. **174/174 đạt.** Biên dịch thử Android 11 chỉ còn lỗi trong các lớp đã bọc. APK ký cùng khóa.
- **Chưa xác minh trên máy:** các ngưỡng nhiệt (43/46 °C, mức 2) là ước lượng; OnePlus 13 có báo trạng thái nhiệt cho app không; biểu tượng thùng rác trông thế nào trên màn thật.

## Bản 1.0.29 (chú thích ngắn theo lựa chọn)

- **Cài đặt:** mỗi nhóm lựa chọn (chế độ lấy mẫu, pin kép, kiểu lớp phủ, vòng CPU, vòng GPU) chỉ hiện một câu của lựa chọn đang chọn, đổi ngay khi bấm. Công tắc (đường FPS, nền tối, xếp ngang, khóa) hiện câu của trạng thái bật hoặc tắt. Thanh trượt (độ dài tối thiểu, bỏ giây đầu, bỏ giây cuối) hiện câu theo số đang chọn. Bỏ các đoạn giải thích dài.
- **Kết nối:** rút gọn chú thích benchmark, các bước ghép nối, ghi chú gỡ lỗi không dây, Scene ADB, báo cáo khả năng đo.
- **Lịch sử:** rút gọn chú thích khi chưa có phiên và trong bảng so sánh (sửa luôn câu cũ ghi sai "rời game hơn 10 giây").
- **Test:** **169/169 đạt.** APK ký cùng khóa. Chưa xem trên máy thật.

## Bản 1.0.28 (mốc mượt tự động, pin kép tự nhận, vòng lớp phủ)

- **Cài đặt:** bỏ mục Báo cáo (mốc FPS và chọn đường nhiệt). Đường nhiệt trên biểu đồ luôn là nhiệt pin.
- **Mốc mượt mỗi phiên:** trung bình FPS của nửa số giây nhanh nhất trong 60 giây đầu phiên, làm tròn; dưới 5 giây đo được thì 60. Lưu cùng phiên (`smoothTarget`); phiên cũ được tính lại một lần (STATS_V 6). Lớp phủ, màn Đo, lịch sử và bảng so sánh dùng mốc của từng phiên. Báo cáo có chip "Tự động N" và vẫn xem thử được mốc 30–120.
- **Pin kép:** nhận diện theo model (OnePlus 13 → ×2), máy khác so với dung lượng định mức của chính máy. Cài đặt ghi kết quả nhận diện.
- **Lớp phủ:** chữ CPU/GPU/RAM nằm trong vòng, bỏ số %; ghi chú sức thực rút gọn theo lời bạn.
- **Test:** thêm 4 test (mốc mượt, chỉ phút đầu, pin kép theo model, thiếu dung lượng định mức). **169/169 đạt.** APK ký cùng khóa.
- **Chưa xác minh trên máy:** Android có cho app đọc dung lượng định mức không (hàm ẩn của hệ thống, có thể bị chặn; khi đó máy lạ chỉ dựa vào mức điện áp); chữ trong vòng có dễ đọc ở cỡ chữ nhỏ không.

## Bản 1.0.27 (mở rộng sang máy Android khác)

- **Android 11 trở lên (minSdk 35 → 30).** Tôi biên dịch thử mã với bộ khung Android 11 (`-Popm.auditApi=11-robolectric-6757853`) để liệt kê mọi chỗ dùng API mới hơn, rồi bọc từng chỗ theo phiên bản: tìm cổng qua mDNS (Android 14+ dùng cách mới, 11–13 dùng `resolveService` xếp hàng), nút Back, quyền thông báo, loại dịch vụ nền, tên SoC, và khóa xuất TLS cho ghép nối. Lần biên dịch thử cuối chỉ còn báo lỗi trong các lớp đã bọc.
- **Android 11 và ghép nối:** kèm Conscrypt 2.5.3 (arm64-v8a, armeabi-v7a), chỉ nạp khi máy dưới Android 12. APK tăng từ 1,1 MB lên 2,8 MB. Máy x86 không cài được.
- **Nguồn số cho Mali, MediaTek, Exynos, Tensor, Kirin:** thêm nút GPU bận và xung GPU, dò thiết bị Mali theo tên, nhiệt từ thermal zone của kernel khi HAL thiếu, danh sách nguồn điện để đối chiếu. Xem README mục "Máy khác OnePlus 13". Quét khả năng lên SCHEMA 7 nên máy bạn sẽ tự quét lại một lần.
- **Nút "Gửi báo cáo khả năng đo"** (tab Kết nối → Thiết bị): quét lại, tạo báo cáo ngắn mỗi mục một dòng, sao chép và mở bảng chia sẻ.
- **Bỏ cảnh báo** "tối ưu cho OnePlus 13".
- **Driver của Scene: không sao chép.** Scene bản hiện tại là phần mềm đóng; chép mã hay tệp của nó vào app là vi phạm bản quyền. Các đường dẫn ở trên lấy từ giao diện công khai của kernel và driver nên không cần đến Scene.
- **Test:** thêm 6 test (định dạng GPU bận, đơn vị xung, đường dẫn chỉ đọc khi qua kiểm tra, thermal zone, tên dòng GPU). **165/165 đạt** (lần chạy đầu test cũ `databaseUpgradeKeepsOldSessions` hỏng ngẫu nhiên như đã ghi nhận trước đây, chạy lại đạt). APK ký cùng khóa.
- **Chưa xác minh trên máy thật, và đây là phần lớn của bản này:** app chưa từng chạy trên Android 11–15 hay trên chip không phải Snapdragon. Chưa biết: ghép nối trên Android 11 với Conscrypt kèm theo; mDNS kiểu cũ trên Android 11–13; từng đường dẫn Mali/GED có đúng và có bị SELinux chặn không; tên thermal zone của từng hãng; thông báo, dịch vụ nền và lớp phủ trên các bản Android cũ. Trên OnePlus 13 các nhánh cũ không được dùng, nên hành vi ở máy bạn không đổi ngoài việc quét lại.

## Bản 1.0.26 (thông báo nổi khi bắt đầu đo ở chế độ khóa, đổi tên app)

- **Thông báo nổi:** khi bật "Khóa vị trí, chạm xuyên qua" và bắt đầu đo, một thông báo "Đã bắt đầu đo" có nút **Dừng đo** nảy lên khoảng 6 giây (kênh mức cao, không tiếng, không rung) rồi tự mất. Dừng đo thì nó mất ngay.
- **Thông báo điều khiển:** chuyển sang kênh mới mức mặc định, không tiếng, để Android không xếp vào nhóm "Im lặng". Kênh cũ bị xóa; nếu bạn từng chỉnh riêng kênh cũ thì phần chỉnh đó mất.
- **Tên app:** nhãn và mọi chữ "OP Monitor" trong app thành "Monitor". Tên gói `com.opmonitor.performance` giữ nguyên nên cài đè được, dữ liệu còn.
- **Test:** không thêm test mới. **159/159 đạt.** APK ký cùng khóa.
- **Chưa xác minh trên máy:** thông báo có thật sự nảy lên trên OxygenOS 16 không (máy có thể chặn thông báo nổi theo từng app hoặc khi đang ở chế độ game), và thông báo điều khiển có ra khỏi nhóm Im lặng không.

## Bản 1.0.25 (sửa lỗi không chạm được lớp phủ khi bật khóa)

- **Lỗi bạn báo:** bật "Khóa vị trí, chạm xuyên qua" thì không tương tác được với lớp phủ. Nguyên nhân: ngoài cờ chạm xuyên qua của cửa sổ, phần xử lý chạm của lớp phủ còn một dòng cũ bỏ qua mọi lần chạm hễ cài đặt khóa đang bật. Bản 1.0.23 và 1.0.24 chỉ đổi cờ cửa sổ nên lớp phủ vẫn không nhận chạm. Đã xóa dòng đó.
- **Test:** thêm kiểm tra chạm và kéo lớp phủ khi cài đặt khóa đang bật (trước đây không có test nào cho việc này, nên lỗi lọt). **159/159 đạt.** APK ký cùng khóa. Chưa thử trên máy thật.

## Bản 1.0.24 (khóa sau 2 giây đo, ngưỡng đỏ cố định 70 %)

- **Khóa vị trí, chạm xuyên qua:** khi hiện lên lớp phủ như bình thường; chỉ sau khi đo được 2 giây mới khóa và chạm xuyên qua; dừng đo thì bình thường lại ngay.
- **Vòng CPU/GPU:** bỏ thanh "chuyển đỏ khi từ …" trong Cài đặt; ngưỡng cố định 70 %. Vòng RAM giữ 90 %.
- **Test:** không thêm test mới. **159/159 đạt.** APK ký cùng khóa. Chưa thử trên máy thật.

## Bản 1.0.23 (lớp phủ khóa, ghép nối một nút, mục Pro)

- **Khóa vị trí, chạm xuyên qua:** khóa chỉ có hiệu lực trong lúc đang đo. Trước khi đo lớp phủ kéo và chạm được; chạm để bắt đầu thì lớp phủ khóa lại; dừng bằng nút Dừng đo trong thông báo; dừng xong (kể cả tự dừng vì rời game) lớp phủ mở khóa. Khi bật khóa, thông báo không còn nút Bắt đầu đo.
- **Ghép nối:** bỏ phần "Cách khác" (nhập cổng và mã thủ công) và nút "Hiện ô nhập mã". Nút "Mở Tùy chọn nhà phát triển" vừa mở cài đặt vừa cho app chờ mã: khi điện thoại hiện mã ghép nối (dịch vụ `_adb-tls-pairing._tcp` của chính máy xuất hiện), ô nhập mã được đăng như một thông báo mới ở kênh mức cao để nảy lên trên màn hình. Chờ tối đa 3 phút, hết giờ vẫn hiện ô nhập mã.
- **Mục Pro:** bỏ Nhân bận nhất %, Độ phân giải game, GPU của game %, Luồng nặng nhất của game %; thêm Nhiệt GPU (mặc định tắt); RAM thành vòng % (đã dùng / tổng), chỉ đổi đỏ từ 90 % vì Android vốn giữ RAM gần đầy.
- **Test:** không thêm test mới cho các thay đổi giao diện này. Bộ test cũ **159/159 đạt.** APK ký cùng khóa.
- **Chưa xác minh trên máy:** ô nhập mã có thật sự nảy lên trên OxygenOS 16 không (phụ thuộc cài đặt thông báo nổi của máy); lớp phủ đổi giữa khóa và không khóa có mượt không; nhiệt GPU có số không (nhật ký cũ cho thấy máy có cảm biến GPU0-7).

## Bản 1.0.22 (mục Benchmark hiệu chuẩn 1 phút)

- **Mới:** tab Kết nối có mục "Benchmark hiệu chuẩn (1 phút)". Chạy khoảng 55 giây: khởi động 2 s, CPU 1 luồng hết sức 8 s, CPU 1 luồng ở mức tải 25/50/75 % mỗi mức 5 s, CPU mọi nhân 13 s, GPU vẽ cảnh nặng ngoài màn hình 22 s. Xung CPU và GPU lấy từ một trace perfetto riêng (thêm sự kiện `power/cpu_frequency`).
- **Kết quả lưu lại và dùng cho sức thực:** (1) xung GPU cao nhất đạt được thành mốc 100 % của GPU sức thực (ghi "đo bằng benchmark"); (2) sức của một nhân mỗi cụm thành trọng số khi cộng các cụm, thay cho xung tối đa; (3) số mũ của "hiệu năng ∝ xung^alpha" thay cho giả định tỉ lệ thẳng. Mỗi phần chỉ được dùng khi đo được và qua kiểm tra: đường cong cần ít nhất 4 mức xung, dải xung rộng ít nhất 1,4 lần, R² ≥ 0,9 và alpha trong 0,6–1,15 (dùng tối đa 1,0); trọng số cần đủ mọi cụm và không lệch quá 2 lần so với tỉ lệ xung tối đa. Không đạt thì giữ cách tính cũ và ghi rõ lý do. Báo cáo phiên ghi phiên đó dùng số nào. Nút "Xóa hiệu chuẩn" quay về cách cũ.
- **Test:** thêm 12 test (khớp đường cong, từ chối dữ liệu xấu, trọng số, lưu/đọc lại kết quả, luồng tải, sức thực với alpha và trọng số, giải mã `cpu_frequency`). **159/159 đạt.** APK ký cùng khóa.
- **Chưa xác minh trên máy (toàn bộ phần benchmark chưa chạy trên điện thoại thật):** cảnh GPU ngoài màn hình có chạy và có đẩy xung GPU lên mức cao nhất không; máy có cho ghi `power/cpu_frequency` không; bộ điều xung có chịu chạy ở nhiều mức xung khi tải 25/50/75 % không (không thì không có alpha); hệ thống có cho app thường lên xung tối đa như cho game không; các luồng có trải đủ mọi nhân không.
- **Giới hạn về nguyên tắc:** alpha đo trên bài tính của app, game thật phụ thuộc bộ nhớ khác đi; benchmark không đo được chuyện "thêm điện ở xung cao lợi ít hơn" về mặt công suất, chỉ đo hiệu năng theo xung; kết quả phụ thuộc nhiệt độ máy lúc chạy.

## Bản 1.0.21 (GPU sức thực có từ đầu phiên)

- **Bạn xác nhận trên máy (1.0.20):** GPU sức thực đã hiện, tức trace nền chạy được và máy phát sự kiện xung GPU. Nhưng trong báo cáo đến giây 57 mới có số, và vòng GPU chưa theo sức thực.
- **Vòng GPU:** vòng vốn đã hiện sức thực khi có số (Cài đặt → Vòng GPU: Sức thực), còn chưa có số thì hiện "GPU bận". Nên đây là cùng một lỗi với việc số đến muộn.
- **Vì sao muộn (tôi chưa có nhật ký của phiên đó nên chưa biết nguyên nhân nào đúng):** (1) trace chỉ bắt đầu cùng lúc với phiên đo, mà driver chỉ báo khi xung **đổi**, nên trước lần đổi đầu tiên app không biết xung; (2) tệp trace chưa kịp xuất hiện ở lần đọc đầu thì app coi là mất và đợi 60 s mới chạy lại; (3) một mức xung giữ nguyên quá 60 s bị coi là hết hạn.
- **Sửa cả ba:** trace chạy ngay khi Hiện lớp phủ và chạy suốt giữa các phiên, dừng khi Ẩn lớp phủ; tệp trace chưa có trong 5 s đầu không bị coi là mất, và chạy lại sau 10 s thay vì 60 s; mức xung được giữ đến 10 phút và điểm xung cuối cùng không bị xóa khi cũ. Trace bị bỏ không đọc quá 5 phút thì được chạy lại thay vì đọc dồn. Nhật ký ghi "điểm xung đầu tiên sau N s".
- **Giới hạn còn lại:** nếu GPU giữ nguyên một mức xung từ trước khi trace chạy (ví dụ chế độ game ghim xung), vẫn phải đợi lần đổi đầu tiên. Số GPU sức thực còn trễ khoảng 3–4 s so với thực tế do cửa sổ của gpuwork.
- **Test:** thêm 1 test (xung giữ lâu vẫn biết được). **147/147 đạt.** APK ký cùng khóa.
- **Chưa xác minh trên máy:** phiên mới có số từ giây đầu không.

## Bản 1.0.20 (trace xung GPU không còn phụ thuộc lần quét) — dựa trên nhật ký 1.0.19 từ máy bạn

- **Nhật ký cho thấy:** lệnh trace thử lúc quét không trả kết quả ("Lệnh perfetto lỗi hoặc quá thời gian"; cả lần quét mất 29 s thay vì 4 s như ở 1.0.18). Vì quét thất bại nên app ghi "xung=không" và **không chạy trace khi đo**, nên bản sửa của 1.0.19 chưa hề được thử. Tôi không biết vì sao lệnh thử treo lần này trong khi cùng lệnh đó chạy được ở 1.0.18.
- **Sửa thiết kế:** việc chạy trace khi đo không còn dựa vào kết quả quét. Khi đo, app tự thử chạy trace (tối đa 3 lần hỏng thì thôi, có ghi nhật ký).
- **Chống treo:** lệnh chạy nền đọc tối đa 3 dòng đầu ra, mỗi dòng có giới hạn thời gian, và perfetto bị dừng sau 6 s nếu treo; pid là dòng đầu tiên toàn chữ số (test bắt được trường hợp perfetto in cảnh báo trước pid). Lệnh thử lúc quét: perfetto bị dừng sau 7 s, chỉ gửi về tối đa 256 KiB, thời gian chờ 20 s, và nhật ký ghi lệnh mất bao lâu.
- **Cấp quyền:** lỗi đầy đủ giờ đã hiện: shell thiếu `GRANT_RUNTIME_PERMISSIONS`. Đây là hạn chế của OxygenOS/ColorOS; cần bật "Tắt giám sát quyền" trong Tùy chọn nhà phát triển, hoặc cấp tay.
- **Test:** thêm trường hợp tiến trình nền giữ ống dẫn 30 s (lệnh vẫn trả về trong dưới 6 s). **146/146 đạt, 2 lần chạy đầy đủ liên tiếp.**
- **Chưa xác minh trên máy:** `read -t` và `timeout` của shell Android chạy như trên máy build (tôi thử bằng bash); trace nền có chạy; `power/gpu_frequency` có được phát khi chơi game.

## Bản 1.0.19 (sửa lệnh chạy trace nền) — dựa trên nhật ký 1.0.18 từ OnePlus 13 của bạn

- **Nhật ký cho thấy:** trace thử lúc quét ghi được `gpu_work_period×7`, tức perfetto trên máy bạn **ghi được sự kiện GPU**. Nhưng khi đo, nhật ký ghi "Xung GPU: không chạy được perfetto: PID": lệnh chạy trace nền không trả về pid, nên app coi như thất bại và không đọc trace. Lệnh này chưa từng chạy trên máy thật trước 1.0.18.
- **Nguyên nhân (suy luận, chưa chứng minh):** lệnh cũ ghi đầu ra của perfetto thẳng vào tệp trong `/data/local/tmp`; nhiều khả năng SELinux không cho tiến trình perfetto ghi vào đó nên tệp pid rỗng. Trace thử lúc quét lấy đầu ra qua ống dẫn và chạy được.
- **Sửa:** lệnh chạy nền lấy đầu ra qua ống dẫn; app coi trace là đang chạy khi có pid **hoặc** tệp trace đã xuất hiện; thông báo lỗi của perfetto được ghi vào nhật ký. Các trace mồ côi do lần chạy hỏng để lại được dừng trước khi chạy mới và khi dừng đo (`pkill -x perfetto`, chỉ tác động tiến trình perfetto của shell).
- **Cấp quyền:** `pm grant` cũng bị OxygenOS từ chối. Thông báo lỗi giờ ghi đủ dòng lý do, app không thử lại dồn dập (nhật ký cũ có 7 lần liền), và thông báo gợi ý bật "Tắt giám sát quyền" trong Tùy chọn nhà phát triển hoặc cấp tay.
- **Dò xung GPU, kết quả đến giờ:** shell không đọc được devfreq; kernel có nhóm sự kiện `kgsl` nhưng trace thử với `kgsl/*` không nhận được sự kiện kgsl nào dù GPU có việc, nên nhiều khả năng firmware không cho perfetto bật nhóm này. Còn lại `power/gpu_frequency`, chỉ biết được khi trace chạy lúc chơi game, là việc bản này sửa.
- **Test:** thêm 1 test chạy lệnh thật trong `/bin/sh` với perfetto giả (có pid và tệp; bị từ chối thì không có và lỗi hiện ra). **146/146 đạt** trong 2 lần chạy đầy đủ liên tiếp. Một lần chạy trước đó `AppSmokeTest.databaseUpgradeKeepsOldSessions` lỗi "table session already exists" rồi tự hết: test này chập chờn, có vẻ do luồng nền của app mở cơ sở dữ liệu cùng lúc với test; không liên quan thay đổi của bản này và tôi chưa sửa.
- **Chưa xác minh trên máy:** lệnh mới có chạy được trace nền không; `power/gpu_frequency` có được phát khi chơi game không.

## Bản 1.0.18 (sửa tự cấp quyền, dò đường lấy xung GPU) — dựa trên nhật ký từ OnePlus 13 của bạn

- **Nhật ký máy thật (CPH2653, OxygenOS 16.0.10.501, bản 1.0.17) xác nhận:** `time_in_state` đọc được; gpuwork chạy (116 UID); lịch sử khung là FrameTracker 127 khung; PSI bị chặn; bộ đếm khung 1013 bị chặn; dòng pin báo theo mA và dương khi xả. **Xung GPU: trace thử không có sự kiện nào**, nên GPU sức thực trống. **Tự cấp quyền thất bại:** `appops set` bị từ chối vì shell thiếu `MANAGE_APP_OPS_MODES`.
- **Sửa tự cấp quyền:** lệnh cấp chạy `pm grant … PACKAGE_USAGE_STATS` và `pm grant … SYSTEM_ALERT_WINDOW` trước (hai quyền này thuộc loại "development", shell cấp được theo AOSP), rồi mới thử `appops set` (lỗi của nó không còn in ra). App coi là có "Truy cập dữ liệu sử dụng" khi app-op được cho phép, hoặc app-op ở mức mặc định và quyền đã được cấp, đúng cách Android tự quyết định. Nếu bạn tự tắt quyền trong Cài đặt (mức "bỏ qua") thì app vẫn báo thiếu.
- **Xung GPU, điều tôi nhận ra khi đọc nhật ký:** driver chỉ phát sự kiện khi xung **đổi**. Lần quét chạy 2,5 s lúc màn hình app đứng yên, GPU không có việc, nên trace trống chưa chứng minh máy chặn. Bản cũ coi đó là "không hỗ trợ" và không bao giờ thử lại lúc chơi game. Nay: trace thử trống được ghi là "Tạm thời không có", app vẫn chạy trace khi đo, và sau 30 lần đọc trong phiên mà vẫn không có điểm xung thì nhật ký ghi rõ trace nặng bao nhiêu byte và chứa những sự kiện nào.
- **Dò rộng hơn:** trace khi đo ghi thêm `kgsl/kgsl_pwrlevel` (sự kiện đổi mức xung của driver Adreno, đọc qua dạng sự kiện tổng quát của perfetto). Trace thử lúc quét ghi mọi sự kiện `kgsl/*` và `power/clock_set_rate`, đếm từng loại và ghi vào nhật ký. Quét còn liệt kê `/sys/kernel/tracing/events/kgsl` và thử đọc `cur_freq` của mọi thiết bị devfreq; nếu có thiết bị GPU đọc được thì dùng luôn làm nguồn xung. Thêm nút `clock_mhz` vào danh sách thử.
- **Test mới (3):** giải mã `kgsl_pwrlevel`/`kgsl_clk` dạng tổng quát, `clock_set_rate`, đếm sự kiện; đọc danh sách devfreq và chặn đường dẫn lạ; `pm grant` đứng trước `appops` và cách xét quyền. **Tổng: 145/145 test đạt.** APK ký cùng khóa `opm`, apksig xác minh, cài đè được.
- **Chưa xác minh trên máy:** `pm grant` có được OxygenOS cho phép không; khi chơi game trace có nhận được sự kiện xung nào không. Có khả năng thật là firmware chặn hết, khi đó không còn đường nào lấy xung GPU mà không root, và nhật ký mới sẽ cho biết điều đó.

## Bản 1.0.17 (% sức thực gần thực tế hơn)

- **Kiểm chứng trước khi sửa** (đọc mã 1.0.16): GPU sức thực = GPU bận (gpuwork, cửa sổ ~3 s) × xung GPU trung bình theo thời gian trên 3 s / xung tối đa. CPU sức thực = bận từng nhân × xung TB cụm từ `time_in_state` / `cpuinfo_max_freq`, mỗi lần đọc hệ thống (Tiết kiệm 2 s, Cân bằng 1 s, Chuyên sâu 0,5 s). `time_in_state` đếm thời gian thực ở mỗi mức xung, **gồm cả lúc nhân nghỉ**, nên cả hai số đều có thể thấp hơn thực tế khi máy nghỉ ở xung thấp và chạy việc ở xung cao.
- **GPU (mọi chế độ):** trace perfetto nền ghi thêm sự kiện `power/gpu_work_period` (mỗi sự kiện: UID, đầu, cuối, thời gian GPU chạy trong khoảng đó, khoảng tối đa ~1 s). `GpuWorkPeriods` lấy xung **theo trọng số thời gian GPU bận**: mỗi khoảng góp (phần bận × ∫xung) trên đoạn trùng với cửa sổ đo. GPU sức thực = GPU bận × xung theo lúc bận / xung tối đa. Đồng hồ của đầu/cuối khoảng không cố định theo chuẩn, nên app ước lượng độ lệch so với đồng hồ trace bằng (thời điểm phát − cuối khoảng) nhỏ nhất. Máy không cho ghi sự kiện thì quay về xung trung bình theo thời gian như cũ.
- **Phản biện kế hoạch ban đầu:** "dữ liệu đổi xung đã có sẵn nên tính theo từng đoạn được" chỉ đúng một nửa: trace có xung theo từng đoạn, nhưng GPU bận từ `dumpsys gpu --gpuwork` chỉ là tổng dồn đọc mỗi lần, không biết GPU bận vào lúc nào. Vì vậy phải thêm sự kiện `gpu_work_period` vào trace.
- **CPU, dùng `cpuidle`: không làm.** `cpuidle/state…/time` chỉ cho biết mỗi nhân ngủ bao lâu (trùng ý với cột idle của `/proc/stat`), không cho biết ngủ ở xung nào, nên về toán học không tách được phần xung lúc nghỉ ra khỏi `time_in_state`. Ghi rõ trong mã (`CpuLoad.kt`).
- **CPU, chế độ Chuyên sâu:** giữa hai lần đọc hệ thống (0,5 s) có thêm một lần đọc nhẹ `grep '^cpu[0-9]' /proc/stat` + `time_in_state` từng cụm, gộp vào lần đọc khung hình sẵn có (không thêm lệnh ADB riêng). `CpuLoadSampler` cộng (jiffies bận × xung của bước) cho từng nhân, nên xung của mỗi nhân là xung theo lúc nó bận. Một bước/lần đọc thì cho đúng số cũ. Thiếu `time_in_state` thì không chia bước và dùng cách cũ. Tiết kiệm và Cân bằng giữ nguyên cách tính.
- **Ghi nguồn:** mỗi phiên lưu `cpuLoadMethod` (dense/coarse) và `gpuLoadMethod` (busy/time) kèm % số lần đọc; báo cáo → Chi tiết ghi cách đã dùng; JSON xuất có mô tả. Nhật ký ghi một dòng cho mỗi bên. Quét khả năng (schema 5, chạy lại một lần) ghi số sự kiện `gpu_work_period` thấy được trong 2,5 s.
- **Sửa chữ sai trong Cài đặt:** mô tả chế độ ghi "1 / 2 / 4 lần/giây" cho CPU/GPU, nhưng thực tế là mỗi 2 s / 1 s / 0,5 s (README vốn đúng). Nay đã sửa.
- **Bộ test chạy được trở lại:** Maven Central vẫn trả 429, nên lần này tôi tải thư viện qua bản sao Maven Central của Google (`maven-central.storage-download.googleapis.com`) bằng một init script của Gradle ở máy build; mã nguồn không đổi gì về chuyện này. Lần chạy đầu trên mã 1.0.16 chưa sửa: **129/133 đạt, 4 lỗi**, đều ở `SelfGrantTest` mới của 1.0.16: test chạy JVM thuần nhưng `SelfGrant` ghi nhật ký qua `android.util.Log`. Lỗi nằm ở test, không phải ở app; đã cho test chạy trên Robolectric.
- **Test mới (9):** `CpuLoadTest` +5 (nhân chạy kín ở xung cao nửa thời gian rồi nghỉ ở xung thấp: cách cũ ~31 %, cách mới 50 %; một bước = cách cũ; thiếu `time_in_state` thì dùng xung cụm; lệnh đọc nhẹ chỉ gửi khi cần và đọc được; bộ đếm cách tính). `GpuClockTest` +4 (giải mã `gpu_work_period`; xung theo lúc bận 840 MHz so với TB 600 MHz; ước lượng độ lệch đồng hồ 100 s; trình đọc trace giữ các khoảng). **Tổng: 142/142 test đạt** (`./gradlew test`). APK ký bằng khóa `opm`, apksig xác minh v2, chứng chỉ SHA-256 69:C1:F2:…:FF:1E khớp, nên cài đè được lên 1.0.16.
- **Chưa xác minh trên máy (quan trọng):** `traced_probes` trên OxygenOS 16 bản user có cho bật `power/gpu_work_period` không, và driver Adreno có phát nó không (Android 14+ bắt buộc driver phát cho gpuwork, mà gpuwork đã chạy trên máy bạn, nên khả năng cao là có; việc perfetto được ghi nó là chuyện khác). Đồng hồ của đầu/cuối khoảng. Mức chênh thật giữa cách cũ và mới trên game thật. Chi phí pin/CPU thêm của lần đọc nhẹ ở Chuyên sâu (ước lượng nhỏ, chưa đo).


## Bản 1.0.16 (tab Kết nối gọn hơn, tự cấp quyền, nút đo trên thông báo)

- **Tự cấp quyền khi kết nối:** bỏ nút "Cấp quyền qua ADB". Mỗi lần kết nối gỡ lỗi không dây thành công (kể cả ngay sau ghép nối lần đầu), `adb/SelfGrant.kt` kiểm tra "Truy cập dữ liệu sử dụng" và "Hiển thị trên ứng dụng khác"; thiếu quyền nào thì chạy lệnh `appops set … allow` cũ (`PrivilegedShell.GRANT_SELF`), rồi đọc lại để báo đúng quyền nào đã được cấp. Đủ cả hai thì không chạy lệnh shell nào. Kết quả ghi vào nhật ký (thẻ `[grant]`) và hiện thông báo ngắn.
- **Bỏ thẻ "Khả năng đo trên máy này" và "Hiệu chuẩn pin kép"** khỏi tab Kết nối. Quét khả năng và hiệu chuẩn pin vẫn chạy ngầm như cũ. Nội dung hai thẻ chuyển lên đầu **Xem / sao chép nhật ký**, cùng trạng thái hai quyền; nút **Quét lại khả năng đo** chuyển vào hộp thoại nhật ký (chỉ chạy khi đang kết nối, để không lưu kết quả "cần kết nối" làm app thôi tự quét). Tiêu đề tab là "Kết nối".
- **Khóa vị trí:** bỏ nút tròn ▶/■ cạnh lớp phủ. Khi khóa, bắt đầu/dừng đo bằng nút trong thông báo; dòng chữ thông báo ghi "Lớp phủ đang khóa · bấm Bắt đầu đo / Dừng đo bên dưới". Khi không khóa, chạm lớp phủ như cũ.
- **Thông báo "khóa":** Android 14+ cho gạt cả thông báo ongoing của dịch vụ nền, nên không thể chặn hẳn. Thông báo có `deleteIntent` gửi `ACTION_REPOST` về dịch vụ, dịch vụ đăng lại thông báo ngay nếu lớp phủ còn hiện (nếu lớp phủ đã tắt thì tự dừng, không sống lại). Chỉ **Ẩn lớp phủ** mới gỡ thông báo.
- **Test mới:** `SelfGrantTest` (5 test: đủ quyền thì không chạy lệnh, lần đầu cấp cả hai, chỉ thiếu một, lỗi shell, Android từ chối).
- **Trạng thái kiểm thử của bản này:** mã nguồn biên dịch sạch, APK đã ký bằng khóa `opm` và apksig xác minh chữ ký; chứng chỉ SHA-256 69:C1:F2:…:FF:1E đã đối chiếu, nên cài đè được. Lúc phát hành, bộ test tự động chưa chạy được vì Maven Central trả lỗi 429. **Cập nhật khi làm 1.0.17:** đã chạy được, 129/133 đạt; 4 lỗi đều do `SelfGrantTest` chạy thiếu Robolectric (lỗi của test), đã sửa ở 1.0.17.
- **Chưa xác minh trên máy:** `appops set … SYSTEM_ALERT_WINDOW allow` qua shell có làm `canDrawOverlays` báo true ngay trên OxygenOS 16 không (theo AOSP là có); OxygenOS có gửi `deleteIntent` khi gạt thông báo dịch vụ nền không, và thông báo hiện lại có bị chậm hay nhấp nháy không; nút trong thông báo có hiện sẵn hay phải kéo mở rộng (kênh thông báo mức "thấp", OxygenOS có thể xếp vào mục im lặng và thu gọn).


## Bản 1.0.15 (% sức thực của CPU và GPU)

- **Bạn muốn:** thêm "% sức thực" = % bận × xung hiện tại / xung tối đa cho cả CPU và GPU, và có biểu đồ trong bảng tổng. **Kiểm chứng:** GPU đã có số này từ 1.0.8 (tên cũ "GPU theo sức tối đa"), nay đổi tên thành "GPU sức thực". CPU là mới.
- **Mới:** `monitoring/CpuLoad.kt` tính sức thực theo từng nhân rồi gộp cả chip (trọng số xung tối đa phần cứng `cpuinfo_max_freq`), kèm riêng cụm Prime và Performance. Lớp phủ: vòng CPU mặc định hiện sức thực (Cài đặt → Vòng CPU hiển thị: Sức thực / CPU bận). Màn hình chính: ô CPU "sức thực · bận". Báo cáo: bảng tổng có 4 ô CPU/GPU sức thực (TB, cao nhất) và biểu đồ sức thực; biểu đồ CPU % · GPU % vẽ sức thực, đường bận là đường phụ; Chi tiết có CPU sức thực, sức thực Prime/Performance. So sánh phiên có thêm 2 hàng. CSV/JSON có `cpu_load_pct`, `cpu_load_prime_pct`, `cpu_load_perf_pct`. Cơ sở dữ liệu lên bản 4 (thêm 3 cột, phiên cũ giữ nguyên, CPU sức thực để trống).
- **Sửa lỗi phát hiện khi làm:** `AndroidManifest.xml` vẫn ghi versionCode 13 / 1.0.12 từ bản 1.0.12, nên APK 1.0.13 và 1.0.14 thực ra báo phiên bản 1.0.12 trong máy (vẫn cài đè được vì cùng versionCode). Nay manifest là 16 / 1.0.15 và bước build kiểm tra manifest khớp với số phiên bản trong `app/build.gradle.kts`.
- **Test mới:** `CpuLoadTest` (6 test: kín tải ở xung tối đa = 100 %, kín tải ở nửa xung = 50 %, trọng số nhân Prime nhanh hơn, trần xung chế độ game tính là sức bỏ trống, nhân tắt, thiếu xung thì để trống); `AppSmokeTest` kiểm tra lưu/đọc 3 cột mới, cột xuất CSV, nhãn và biểu đồ trong bảng tổng. Tổng: **128/128 test đạt**. APK ký bằng cùng khóa `opm` (chứng chỉ SHA-256 69:C1:F2:…:FF:1E đã đối chiếu), nên cài đè được.
- **Chưa xác minh trên máy:** shell đọc được `time_in_state` trên OnePlus 13 (nếu không, app dùng `scaling_cur_freq` là xung tức thời, kém chính xác hơn); số CPU sức thực so với trợ lý trò chơi của OxygenOS.


## Bản 1.0.14 (tên gọi độ phân giải)

- **Bạn muốn:** độ phân giải có tên dễ hiểu, ví dụ 2376x1080 kèm tên. **Kiểm chứng:** 2376×1080 là **FHD+** (cạnh ngắn 1080), không phải 2K; 2K là 1440p, như màn 3168×1440 của OnePlus 13.
- **Mới:** `core/ResolutionName.kt`; tên hiện ở báo cáo (dòng đầu, Độ phân giải game, Thiết bị · màn), so sánh trong lịch sử và lớp phủ.
- **Test mới:** `ResolutionNameTest` (5 test: các chế độ OnePlus 13, chuẩn 16:9, kích thước game render thấp, định dạng nhãn, nhãn ngắn của lớp phủ); `AppSmokeTest` kiểm tra nhãn trong báo cáo. Tổng: **122/122 test đạt**, cùng khóa ký.


## Bản 1.0.13 (bật ADB mode cho Scene)

- **Bạn muốn:** Scene dùng cách kết nối của OP Monitor thay vì máy tính hay Shizuku, chỉ cần chức năng ADB mode. **Kiểm chứng:** trong Scene 9.2.11, ADB mode chỉ cần chạy `up.sh` (Scene tạo từ `res/raw/up_adb_android12.sh`) dưới quyền shell. Bạn chọn thêm nút vào OP Monitor thay vì sửa APK của Scene.
- **Mới:** `adb/SceneAdb.kt`, khu SCENE ADB MODE trong tab Kết nối (Kích hoạt, Khởi động lại daemon, Tự kích hoạt khi kết nối).
- **Test mới:** `SceneAdbTest` chạy lệnh thật trong `/bin/sh` với `pm`, `pgrep`, `pkill` giả và một thư mục Scene giả: chưa cài, đang chạy sẵn, thiếu tệp, bật thành công, script chạy mà daemon không lên, khởi động lại, không dùng `pgrep -f` (sẽ tự khớp chính dòng lệnh). Tổng: **117/117 test đạt**. APK ký bằng cùng khóa `opm` (đã đối chiếu chứng chỉ trong khối chữ ký với bản 1.0.12), nên cài đè được.
- **Chưa xác minh trên máy:** chạy với Scene thật trên OnePlus 13.


## Bản 1.0.12 (1% Low theo giây, giống Scene)

- **Bạn báo:** Wuthering Waves phẳng 60 FPS, MIN 54 mà 1% Low 30,1. **Kiểm chứng:** số theo khung là đúng với dữ liệu: ô Mượt 98,4 % nghĩa là 1,6 % khung hiện 33 ms (một nhịp hình lặp), nhiều hơn 1 % nên P99 = 33,2 ms → 30,1. Phép thử chéo: 98,4 % × 16,7 ms + 1,6 % × 33,3 ms cho đúng AVG 59,1.
- **Bạn chọn:** ô 1% Low tính theo giây (trung bình 1 % số giây thấp nhất, ít nhất 1 giây), như Scene. Lớp phủ, lịch sử, so sánh và xuất dữ liệu dùng cùng số. Số theo khung chuyển vào Chi tiết ("1% Low theo khung", 5%/0,1% Low theo khung, "Khung hiện lâu ≥1,5× nhịp thường"). Khi số theo khung thấp hơn nhiều so với AVG, báo cáo ghi một dòng giải thích dưới các ô số. JSON có thêm `low1Frame`. Phiên cũ được tính lại khi mở app.
- **Test mới:** `AnalysisTest.onePercentLowPerSecond` dựng lại phiên Wuthering Waves: theo giây ra 55,5, theo khung ra 30, và tỷ lệ khung lặp là 1,6 %. Tổng: **109/109 test đạt**.


## Bản 1.0.11 (1% Low ổn định lại)

- **Bạn báo:** ngồi xem cốt truyện 30 FPS đều mà 1% Low chỉ 16, và trên lớp phủ 1% Low nhảy từ 8–9 lên 30–40 trong vài giây.
- **Nguyên nhân 1 (số trong báo cáo):** bản 1.0.9 đổi 1% Low thành 1000 / trung bình 1 % khung chậm nhất. Phiên cốt truyện 3 phút có khoảng 5 400 khung, nên 1 % là 54 khung. Chỉ cần khoảng 10 khung chuyển cảnh 150 ms là trung bình nhóm đó lên ~55 ms, tức ~18 FPS, dù 99 % khung vẫn ở 33 ms (30 FPS). Công thức này nhạy quá mức với vài khung dài, mà các khung đó đã có riêng trong danh sách khựng.
- **Nguyên nhân 2 (lớp phủ):** "1% Low gần đây" tính trên 1 200 khung gần nhất. Một cú khựng vừa vào cửa sổ là số tụt ngay, rồi bật lên khi nó ra khỏi cửa sổ.
- **Sửa:** 1% Low = 1000 / P99 frame time (FPS mà 99 % khung đạt được), và không hiện cao hơn AVG. Như vậy lỗi 1% Low > AVG của bản 1.0.8 vẫn được giữ sửa. Lớp phủ tính 1% Low từ đầu phiên, cập nhật mỗi 3 s, khớp với số trong báo cáo khi dừng. Chi tiết có thêm dòng "TB 1% khung chậm nhất" cho ai muốn xem mức nặng của các khung tệ nhất. Phiên cũ được tính lại khi mở app.
- **Test:** `AnalysisTest.aFewLongFramesDoNotSinkOnePercentLow` (cốt truyện 30 FPS với 10 lần chuyển cảnh 150 ms: 1% Low > 29,5, còn công thức cũ < 20); test 1% Low ≤ AVG (lỗi Genshin + 200 chuỗi ngẫu nhiên) vẫn đạt. Tổng lúc đó: 108/108 test đạt.


## Bản 1.0.10 (AVG tính cả lúc game đứng hình)

- **Bạn báo:** AVG có vẻ cao hơn bình thường dù không có đoạn nào bị bỏ. **Nguyên nhân tìm được:** chuỗi frame time loại mọi khoảng dài hơn 1 giây (coi là "tạm dừng"). Nhưng FPS từng giây vẫn tính giây game đứng hình là 0 FPS. Vì vậy mỗi lần game đứng hình (tải cảnh, giật dài), thời gian đó không vào AVG, AVG cao hơn trung bình các giây, và cú giật dài nhất cũng không vào danh sách khựng hay 1% Low.
- **Sửa:** khoảng dài vẫn được giữ là một frame time thật. Chỉ bỏ khoảng chạm vào giây không có dữ liệu khung (tắt màn hình, rời game, mất dữ liệu, giây ước tính). AVG, 1% Low và danh sách khựng giờ cùng nhìn một khoảng thời gian với biểu đồ từng giây. 1% Low vẫn luôn ≤ AVG.
- **Phần Chi tiết** có thêm dòng "AVG theo giây (trung bình FPS từng giây)" để bạn đối chiếu với Scene.
- **Giới hạn:** phiên đã lưu từ bản cũ không tính lại được, vì khoảng dài đã bị bỏ lúc lưu. Phiên mới thì đúng.
- **Ngoài ra còn hai lý do làm AVG cao hơn app khác, đều do thiết kế:** app bỏ 3 giây đầu và 5 giây cuối mỗi phiên (đặt về 0 trong Cài đặt → Đo để so sát với Scene), và bỏ đoạn game tự khóa FPS (bạn xác nhận phiên này không có).
- **Test mới:** `SessionEndTest.aFreezeCountsInTheAverage`: game đứng hình 2,5 s trong phiên 60 FPS thì AVG bằng trung bình các giây (±1), dưới 56, 1% Low ≤ AVG, và lúc tắt màn hình vẫn bị bỏ. Tổng lúc đó: 107/107 test đạt.


## Bản 1.0.9 (sửa 1% Low cao hơn AVG, thêm độ phân giải game)

- **Lỗi bạn báo** (Genshin 3m14s: 1% Low 60,2 > AVG 59,9). Nguyên nhân: 1% Low được tính là 1000 / P99 frame time (phân vị). Game khóa 60 FPS rất đều nên hơn 99 % khung là ~16,6 ms. Vài cú khựng dài (dưới 1 % số khung) không chạm tới P99, nhưng vẫn kéo AVG xuống. Kết quả là P99 thấp hơn frame time trung bình, nên 1% Low cao hơn AVG. Đây không phải hai nguồn khác nhau: cả hai cùng một chuỗi frame time, chỉ khác công thức.
- **Sửa:** x% Low = 1000 / trung bình frame time của x % khung chậm nhất. Trung bình của nhóm chậm nhất không bao giờ nhỏ hơn trung bình chung, nên 0,1% Low ≤ 1% Low ≤ 5% Low ≤ AVG luôn đúng. Lớp phủ, lịch sử, so sánh và xuất dữ liệu dùng chung công thức; phiên cũ được tính lại khi mở app. Hàng "Frame time P99" vẫn là phân vị.
- **MIN không bị ép ≤ 1% Low:** MIN là FPS của giây thấp nhất, còn 1% Low tính theo từng khung. Một cú khựng 120 ms nằm trong một giây vẫn đủ ~55 khung thì làm 1% Low giảm mà MIN không đổi. Vì vậy 1% Low thấp hơn MIN là bình thường; chỉ AVG là mốc trên chắc chắn.
- **Độ phân giải game:** đọc Source Crop của layer game trong bảng HWC của SurfaceFlinger (`dumpsys SurfaceFlinger --hwclayers`, lệnh chỉ nhận tên gói hợp lệ). Đọc 5 s sau khi bắt đầu rồi mỗi phút. Nếu firmware không có `--hwclayers` thì dùng bản dump đầy đủ, và sau 3 lần không đọc được thì dừng. Hiện ở đầu báo cáo, trong mục Nguồn đo (kèm vùng hiển thị và các lần đổi trong phiên), trong So sánh (cảnh báo khi độ phân giải game khác nhau), và là mục Pro "Độ phân giải game" của lớp phủ.
- **Test mới:** `AnalysisTest` (Low là trung bình khung chậm nhất; tái hiện đúng lỗi Genshin và kiểm tra 200 chuỗi ngẫu nhiên: 0,1% ≤ 1% ≤ 5% Low ≤ AVG); `GameResolutionTest` (4): Source Crop, khung dọc, không có dữ liệu thì để trống, lệnh từ chối tên gói lạ; `AppSmokeTest`: độ phân giải lưu và hiện trong báo cáo, 1% Low ≤ AVG. Tổng lúc đó: 106/106 test đạt.

**Chưa thử trên máy:** định dạng bảng HWC của OxygenOS 16. Nếu báo cáo ghi "Không đọc được", nhật ký có dòng "Độ phân giải game: chưa đọc được …" kèm đoạn đầu của kết quả để tôi sửa.


## Bản 1.0.8 (GPU theo xung, bỏ 3 giây đầu, sửa "trần xung bị hạ", biểu đồ CPU/GPU và xung)

- **Xung GPU không root:** SELinux chặn sysfs, nên app chạy một trace `perfetto` nền chỉ gồm sự kiện đổi xung GPU (`power/gpu_frequency`, `kgsl/kgsl_gpu_frequency`) và devfreq mỗi 0,5 s. Tệp trace được ghi mỗi giây; app đọc phần mới bằng `dd` + `base64` và tự giải mã protobuf (chỉ vài trường cần). Trace chỉ đọc, không chỉnh gì, bị dừng và xóa khi dừng theo dõi. Lệnh là chuỗi cố định, không nhận dữ liệu ngoài.
- **GPU theo sức tối đa** = GPU bận × xung / xung tối đa (cách trợ lý trò chơi tính). Xung tối đa: mức cao nhất đã thấy trên máy, hoặc bảng SoC (SM8750 ≈ 1100 MHz, ước tính). **GPU của game**: phần gpuwork của riêng UID game. Số cũ đổi tên thành **GPU bận**.
- **Nghi phạm GPU:** dùng GPU theo sức tối đa ≥ 90 % khi có xung, nên GPU bận cao ở xung thấp không còn bị gọi là nghẽn.
- **Sửa "trần xung bị hạ"** (bạn báo: gần như lần khựng nào cũng bị gắn nhãn này dù xung vốn thấp). Lỗi: điều kiện cũ chỉ xem trần `scaling_max_freq` có thấp hơn 85 % mức tối đa không. Chế độ game của OxygenOS có thể hạ trần cả phiên, nên lần khựng nào cũng dính. Điều kiện mới: cụm Prime phải bận ≥ 60 % **và** đang chạy sát trần (xung TB ≥ 90 % trần). Lời giải thích ghi trần cố định cả phiên hay bị hạ lúc đó. Báo cáo tính lại nghi phạm mỗi lần mở, nên phiên cũ cũng được sửa.
- **Bỏ 3 giây đầu** mỗi phiên (0–15 s), cắt cả giây lẫn khung hình, đánh số lại từ 0, giờ bắt đầu phiên dời theo.
- **Báo cáo:** thêm biểu đồ CPU % · GPU % và biểu đồ xung CPU · GPU; chú giải tự xuống dòng (tối đa 4 mục/dòng).
- **Lớp phủ:** vòng GPU mặc định theo sức tối đa (nhãn "GPU bận" khi không có xung); mục Pro mới "GPU game", "Xung GPU". Quét khả năng có dòng "Xung GPU (perfetto)" tự thử 2,5 s.
- **Test mới:** `GpuClockTest` (5): giải mã sự kiện 332/509 và devfreq từ byte protobuf dựng tay, gói bị cắt dở, xung trung bình theo thời gian và độ phủ, đọc tệp trace từng phần qua ranh giới 4 KiB, lệnh perfetto cố định, phần GPU của game. `CulpritAnalyzerTest` +2 (trần xung chỉ tính khi chạy sát trần; GPU bận ở xung thấp không phải nghẽn). `SessionEndTest` +1 (bỏ giây đầu cùng khung hình). `AppSmokeTest` mở rộng: số GPU mới lưu/đọc/xuất CSV, báo cáo có đủ biểu đồ. Tổng lúc đó: 101/101 test đạt.

**Chưa thử trên máy:** OxygenOS 16 có cho `traced_probes` bật sự kiện xung GPU hoặc đọc devfreq của GPU không; xung tối đa thật của Adreno 830. Xem dòng "Xung GPU (perfetto)" trong Kết nối → Khả năng đo sau khi Quét lại.


## Bản 1.0.7 (nghi phạm của mỗi lần khựng, báo cáo gọn)

- **Nguồn mới, chỉ đọc qua shell:** xung trung bình từng cụm CPU (`time_in_state`) và trần xung (`scaling_max_freq`); CPU từng luồng của game (`/proc/<pid>/task/*/schedstat`, dự phòng `stat`); PSI (`/proc/pressure/{cpu,memory,io}`). Lệnh đọc luồng chỉ nhận tên gói hợp lệ, nên không chèn được lệnh khác. Quét khả năng có thêm ba dòng cho các nguồn này.
- **Nghi phạm** (`analysis/CulpritAnalyzer.kt`): thiếu RAM, chờ đọc bộ nhớ, nghẽn một luồng, GPU kín tải, xung chưa kịp tăng, trần xung bị hạ, tranh CPU, nhiệt cao, hoặc "không thấy nghẽn phần cứng". CSV/JSON có thêm cột theo giây và trường `suspect` cho mỗi lần khựng.
- **Báo cáo gọn:** 8 ô số chính, một dòng kết luận, biểu đồ, 5 lần khựng nặng nhất. Phần còn lại gập trong mục Chi tiết.
- **Cơ sở dữ liệu** lên phiên bản 2 (thêm cột). Phiên cũ giữ nguyên, các cột mới để trống.
- **Test mới:** `CulpritSourcesTest` (5): đọc xung trung bình và trần xung, luồng nặng nhất (đổi pid, luồng mất, dự phòng stat), PSI theo ms/giây, lệnh đọc luồng từ chối tên gói lạ. `CulpritAnalyzerTest` (4): từng nghi phạm, thứ tự ưu tiên, không có bằng chứng thì không đổ lỗi, phiên cũ là "thiếu dữ liệu". `AppSmokeTest` +1 (nâng cấp cơ sở dữ liệu từ bản 1.0.6) và mở rộng: dữ liệu mới lưu/đọc đúng, khựng ở giây 20 được gắn "nghẽn một luồng", mục Chi tiết gập và mở được. Tổng: **93/93 test đạt**.

**Chưa thử trên máy:** OxygenOS 16 có cho shell đọc `time_in_state`, `schedstat` của game và `/proc/pressure` hay không. App ghi rõ nguồn nào không đọc được trong tab Kết nối → Khả năng đo và trong nhật ký ("Nguồn nghi phạm: …").


## Bản 1.0.6 (bỏ đoạn game tự khóa FPS, bỏ giây cuối phiên, sửa lớp phủ ngang)

- **Đoạn game tự khóa FPS** (`analysis/LockDetector.kt`): nhận đoạn FPS đứng đều ở một mốc thấp hơn hẳn mức chính, rồi loại khỏi mọi số FPS và giật lag. Nhiệt, CPU/GPU và công suất vẫn tính cả phiên. Báo cáo tô đoạn bị bỏ, liệt kê, chạm để tính lại (lưu theo phiên), và hiện cả số toàn phiên. Lịch sử, So sánh, CSV (`fps_lock_excluded`) và JSON (`fpsLockSegments`, `statisticsWholeSession`) dùng cùng cách tính. Phiên cũ được tính lại số trong danh sách một lần.
- **Bỏ giây cuối phiên:** mặc định 5 s, chỉnh 0–15 s. Áp dụng cả khi phiên tự dừng vì rời game; khung hình của phần bị cắt cũng bị bỏ.
- **Lớp phủ Xếp ngang:** mỗi mục có nhãn bị đẩy lệch sang phải thêm đúng bề rộng nhãn của nó, nên mục cuối (ví dụ 1% Low sau FPS) vượt khỏi khung. Đã sửa để vẽ và đo dùng chung một cách tính.
- **Test mới:** `LockDetectorTest` (5): bản đồ 30 FPS trong phiên 120, màn hình thắng 60, tụt FPS thật (frame time không đều, FPS dao động, chỉ 2 giây) không bị bỏ, game đặt sẵn 60 không bị bỏ, giây ước tính không bị bỏ. `SessionEndTest` +1: cắt giây cuối cùng khung hình. `AppSmokeTest` +2: phiên có đoạn khóa (lưu, báo cáo, chạm để tính lại, số danh sách đổi theo, tính lại phiên cũ); mọi chữ của mọi kiểu lớp phủ nằm trong khung đã đo (test này báo lỗi với cách vẽ cũ). Tổng: **83/83 test đạt**.

**Chưa thử trên máy:** độ chính xác nhận đoạn khóa trên game thật (Genshin, Wuthering Waves, MOBA). Nếu app bỏ nhầm hoặc bỏ sót, bạn gửi tôi tệp JSON của phiên đó.

## Bản 1.0.5 (lớp phủ bị kéo ra ngoài màn hình)

- Mỗi lần **Hiện lớp phủ**, lớp phủ về lại góc trên bên trái (12 dp, 64 dp). Vị trí không còn được nhớ giữa các lần.
- Kéo bị giới hạn trong màn hình. Khi nút chờ nở thành bảng đầy đủ lúc bắt đầu đo, nếu bảng lòi ra mép thì nó tự kéo vào.
- 75/75 test đạt. Chưa thử trên máy thật.

## Bản 1.0.4 (đo bằng lớp phủ, vòng CPU/GPU, đường FPS 30 giây)

Bạn xác nhận 1.0.3 đo được FPS và GPU trên máy. Bản này chỉ đổi cách điều khiển và lớp phủ:
- Bỏ nút Bắt đầu đo. Màn Đo có nút **Hiện / Ẩn lớp phủ**. Chạm lớp phủ để bắt đầu đo, chạm lần nữa để dừng và lưu. Hai lần chạm cách nhau dưới 0,7 s chỉ tính một lần, để chạm đúp không vừa bật vừa tắt. Có rung nhẹ xác nhận.
- Một lần đo ghi một game. Mở app khác thì tạm dừng; rời quá 30 s thì tự dừng, lưu và bỏ phần đuôi đã rời game. Vì vậy các mục "Chỉ đo game", "Game thêm tay", "App bỏ qua" (chỉ dùng cho chế độ tự đo cũ) đã được gỡ khỏi Cài đặt.
- Khi dừng, phiên kết thúc đúng lúc dừng. Bản cũ ghi thêm khoảng 3 giây trống ở cuối phiên; bản này đã sửa.
- CPU % và GPU % thành hai vòng tròn nhỏ, chuyển đỏ từ ngưỡng (mặc định 80 %). Đáy lớp phủ có đường FPS 30 giây, nét mảnh 1,2 dp.
- **Khóa vị trí:** gõ 3 ngón 3 lần không làm được khi không root (xem tin nhắn). Thay vào đó có nút tròn nhỏ chạm được cạnh lớp phủ, cộng nút Bắt đầu/Dừng đo trong thông báo.
- **Test mới:** `SessionEndTest` (2 test: dừng không tạo giây thừa; bỏ phần đuôi khi rời game). `AppSmokeTest` vẽ mọi kiểu lớp phủ có vòng và đường FPS (có/không dữ liệu, ngang/dọc, vòng đỏ), dạng nút chờ, và thông báo kết quả sau khi dừng. Tổng: **75/75 test đạt**.

**Chưa thử trên máy:** cảm giác chạm thật (độ nhạy kéo hay chạm), vị trí nút tròn khi khóa, và hiển thị ở các mức Cỡ chữ.

## Bản 1.0.3 (đo GPU không root, sửa chọn layer) — dựa trên `opm_probe.txt` từ máy bạn

Tệp dò chạy bằng shell (uid 2000, SELinux Enforcing) cho thấy:
- **GPU:** SELinux từ chối shell đọc mọi nút `/sys/class/kgsl/kgsl-3d0/*` (trừ `gpu_model` = Adreno830v2), mọi nút `/sys/kernel/gpu/*` và devfreq. Vì vậy cách đọc kgsl của bản cũ không bao giờ chạy được trên máy này.
- **Tên layer:** đúng như dự đoán ở 1.0.2, Android 16 in `RequestedLayerState{…}`. Tên còn có tiền tố mã hash: `70b6630 SurfaceView[com.garena.game.df/…](BLAST)#255104`. Tệp dò thử `--latency` với nguyên dòng bọc nên trả 0 dòng.

Tôi đã đọc mã nguồn Android 16 (LineageOS 23.0, nhánh AOSP 16) để xác minh trước khi sửa:
- `GpuService::doDump` cho uid shell dump mà không cần quyền DUMP. `--gpuwork` in thời gian GPU hoạt động cộng dồn theo từng (gpu_id, uid), lấy từ eBPF trên tracepoint `power/gpu_work_period`.
- `SurfaceFlinger::dumpStats` so khớp đúng `Layer::getName()` = tên + `#` + số thứ tự, trùng với tên trong `RequestedLayerState{…}`. Tên trần có tiền tố hash là tên đúng.
- `Layer::dumpFrameStats` có nhánh mới: khi cờ `deprecate_frame_tracker` bật, dữ liệu lấy từ FrameTimeline, chỉ gồm 64 khung hiển thị gần nhất (khoảng 0,5 s ở 120 Hz), không có dòng 0. Với chu kỳ đọc 0,5–1 s, bản cũ sẽ mất khung mà **không biết là mất**, vì nó hiểu bảng ít hơn 120 dòng là bảng chưa đầy, tức không thể có khung bị đẩy ra. Tôi không biết OxygenOS 16 có bật cờ này không, nên app hỗ trợ cả hai.

Sửa trong 1.0.3:
- **GPU %** từ `dumpsys gpu --gpuwork` khi kgsl bị chặn. Công thức: tổng Δ thời gian hoạt động của mọi UID chia Δ thời gian thực, trung bình trượt khoảng 3 s, tối đa 100 %. Bảng đếm bị hệ thống xóa hoặc khoảng trống dài hơn 6 s thì bỏ qua lần đó, không ra số sai. Báo cáo, CSV/JSON ghi rõ nguồn GPU. Không dùng xung nhịp.
- **Quét khả năng** thử gpuwork hai lần cách 1,2 s và ghi kết quả vào nhật ký. Kết quả quét cũ được bỏ để tự quét lại sau khi cập nhật.
- **Chọn layer**: nhận `SurfaceView[` và `gói/` ở bất kỳ vị trí nào trong tên, nên layer `(BLAST)` của game được thử đầu tiên.
- **FrameTimeline**: app nhận kiểu lịch sử ở lần đọc đầu. Nếu là FrameTimeline, khi đang đo nó đọc khung mỗi 0,25 s. CPU/GPU/nhiệt vẫn giữ chu kỳ của chế độ lấy mẫu. Quy tắc nối dữ liệu chỉ tin "không mất khung" khi lần đọc mới còn chứa khung mới nhất của lần trước.
- **Quét FPS** không còn báo "Firmware không hỗ trợ" chỉ vì màn hình của app đứng yên (FrameTimeline trả bảng trống khi không có khung mới).
- Ô GPU ở màn Đo hiện "…" trong 1–2 s đầu khi bộ đếm đang khởi tạo, thay vì "Không đọc được". File JSON xuất ra ghi đúng phiên bản app.
- **Test mới:** `Android16SourcesTest` (8 test). Chúng kiểm tra định dạng gpuwork (có `[errors:N]`, "not available", từ chối quyền); GPU % (UID mới, làm mượt khi driver báo chậm, giới hạn 100 %, bảng bị xóa, khoảng trống dài); lệnh shell; chọn layer với đúng các tên trong tệp dò của bạn; nhận dạng FrameTimeline; đọc 0,25 s không mất khung nào; đọc 1 s thì giây bị hụt để trống chứ không bị đếm thiếu. Tổng: **73/73 test đạt**.

**Chưa xác minh trên máy bạn:** gpuwork có trả dữ liệu không (driver Adreno phải phát `gpu_work_period`, và SELinux phải cho shell gọi GpuService), và `--latency` với tên trần có trả timestamp không. Nhật ký 1.0.3 ghi cả hai.

## Bản 1.0.2 (sửa FPS/ms không hiện, đo xong không lưu) — dựa trên nhật ký từ OnePlus 13 thật

Nhật ký từ máy CPH2653 (OxygenOS 16.0.10.501) cho thấy: **ghép nối và kết nối Gỡ lỗi không dây chạy được trên máy thật**, app nhận đúng game đang mở và đúng cụm CPU (cpu0–5 @ 3,53 GHz, cpu6–7 @ 4,32 GHz). Nhưng mọi phiên đều "0 s có FPS" và không lưu.

- **Nguyên nhân FPS (suy ra từ mã nguồn SurfaceFlinger, chờ xác nhận bằng `opm_probe.txt`):** từ Android 15, `dumpsys SurfaceFlinger --list` in tên layer dạng `RequestedLayerState{<tên> parentId=… z=…}`. App đưa nguyên dòng đó cho `--latency`, nên không khớp layer nào và không có timestamp.
- **Sửa:** tách đúng tên layer (định dạng cũ vẫn được hỗ trợ). Thêm nguồn FPS dự phòng `service call SurfaceFlinger 1013` (bộ đếm khung hợp thành, lệnh chỉ đọc). Các giây dùng nguồn này được ghi là **ước tính**: có FPS và frame time trung bình, nhưng không có 1% Low.
- **"Đo xong không lưu":** bản cũ chỉ lưu phiên có FPS. Giờ phiên đủ thời lượng tối thiểu luôn được lưu, kèm thống kê giây thiếu dữ liệu. Màn cấp quyền và Cài đặt không còn bị tính là một phiên.
- **Nhật ký:** ghi tên layer đã thử và số dòng `--latency` trả về, để chẩn đoán nếu vẫn lỗi.
- **Test mới:** `FpsFallbackTest` (4 test: tách tên layer Android 16, đọc bộ đếm, tràn số 32 bit / reset / khoảng trống, FPS ước tính trong phiên) và thêm 1 test khói báo cáo cho phiên ước tính và phiên không có FPS. Tổng: **65/65 test đạt**.
- **GPU:** chưa sửa. Lần quét trên máy báo không đọc được nút GPU nào, nên cần tệp `opm_probe.txt` để biết SELinux có chặn không.

## Bản 1.0.1 (sửa lỗi văng app khi nhập mã ghép nối)

- **Nguyên nhân (suy ra từ đọc mã, chưa có log từ máy):** sau khi tìm xong cổng ghép nối qua mDNS, app tắt luôn bộ thực thi nhận callback. Android vẫn gửi thêm callback (ví dụ "đã hủy đăng ký") vào bộ thực thi đã tắt, nên ném `RejectedExecutionException` trên luồng của hệ thống và làm văng cả app, ngay sau khi nhập mã.
- **Sửa:** bộ thực thi mDNS giờ sống suốt vòng đời app. Mọi callback và toàn bộ luồng ghép nối được bọc bắt lỗi; lỗi chỉ hiện trên thông báo, không làm văng app.
- **Mới:** nếu app văng vì bất kỳ lý do gì, lần mở sau sẽ hiện hộp thoại "Lần trước app bị lỗi" kèm nút Sao chép để gửi báo lỗi.
- **Test mới:** `PairingReceiverTest` (nhập mã qua thông báo khi không có Gỡ lỗi không dây: phải báo lỗi, không văng) và `ConscryptAdbProtocolTest` (chạy lại toàn bộ ghép nối và kết nối TLS với **Conscrypt/BoringSSL ở cả hai đầu**, đúng thư viện TLS của Android và adbd, dùng khóa xuất TLS thật theo RFC 5705). Tổng: **60/60 test đạt**.


Ngày build: 27/10/2026. Môi trường: container Linux, JDK 21, Gradle 8.14.3, Kotlin 1.9.25.

## Tóm tắt trung thực

| Hạng mục | Trạng thái |
|---|---|
| Biên dịch toàn bộ mã nguồn | ✅ Thành công |
| Unit test (JVM) + test khói trên Robolectric | ✅ 75/75 đạt |
| APK được ký và tự kiểm tra lại chữ ký | ✅ apksig xác minh chữ ký v2 hợp lệ |
| APK đọc được bởi công cụ độc lập (androguard 4.1.2) | ✅ manifest, quyền, activity/service/receiver, icon đều đúng |
| Không có lệnh invoke-custom/invoke-polymorphic trong dex | ✅ 0 / 195 518 lệnh |
| Mọi lớp `android.*` mà dex gọi có trong framework Android 16 (API 36) | ✅ |
| Không dùng API ẩn | ✅ Đối chiếu với danh sách API công khai của AOSP và tài liệu developer.android.com |
| **Chạy trên OnePlus 13 thật** | ❌ **Chưa làm** (tôi không có thiết bị) |
| **Chạy trên máy ảo Android** | ❌ **Chưa làm** (môi trường không tải được system image từ Google) |
| Ghép nối và kết nối với adbd thật | ❌ Chưa làm. Chỉ thử với máy chủ giả lập trong test |
| Định dạng `dumpsys` / sysfs thật của OxygenOS 16 | ❌ Chưa xác minh. Dữ liệu mẫu theo định dạng AOSP, **không phải** dump lấy từ OnePlus 13 |

Nghĩa là: phần logic và giao diện đã được kiểm tra tự động, nhưng mọi thứ phụ thuộc phần cứng và firmware cần bạn thử trên máy. Xem mục "Cần bạn kiểm tra trên máy" ở cuối.

## Lệnh đã chạy

```bash
./gradlew test packageApk -Popm.keystore=$HOME/opm-signing/opm-release.p12 -Popm.keystorePassword=...
```

Kết quả: `BUILD SUCCESSFUL`. Log có dòng `Signed + verified APK: .../OnePlus_Performance_Monitor.apk`. Tôi cũng giải nén gói mã nguồn 1.0.12 vào một thư mục trống và build lại từ đầu: 109/109 test đạt, APK **trùng từng byte** (cùng SHA-256).

## Chi tiết test (109 test, 0 lỗi, 0 bỏ qua)

| Bộ test | Số test | Nội dung |
|---|---|---|
| `adb.Spake2Test` | 9 | Vector khóa công khai Ed25519 theo RFC 8032; tọa độ điểm M/N; khớp bảng tính sẵn của BoringSSL (k=1 và k=1+2^64); scalar mật khẩu; hai bên thỏa thuận cùng khóa; sai mật khẩu thì khóa khác; seed tất định; HKDF theo RFC 5869; từ chối điểm không hợp lệ |
| `adb.ConscryptAdbProtocolTest` | 6 | Chạy lại toàn bộ `AdbProtocolTest` với Conscrypt (BoringSSL) ở cả hai đầu và khóa xuất TLS thật |
| `adb.PairingReceiverTest` | 2 | Nhập mã qua thông báo khi chưa bật Gỡ lỗi không dây: báo lỗi, không văng |
| `adb.AdbProtocolTest` | 6 | Mã hóa/giải mã gói ADB; định dạng khóa công khai ADB (524 byte + tên); chứng chỉ X.509 tự ký; **adbd giả lập qua TLS** (CNXN → STLS → TLS → exec); **ghép nối thành công và sai mã** với máy chủ ghép nối giả lập |
| `analysis.AnalysisTest` | 18 | Công thức frame time/FPS; AVG = n×1000/Σft; phân vị kiểu 7; Low 5/1/0,1% theo phân vị P95/P99/P99,9, kèm ngưỡng số khung tối thiểu; 1% Low không bao giờ vượt AVG (lỗi Genshin + 200 chuỗi ngẫu nhiên); vài khung chuyển cảnh không kéo 1% Low của đoạn 30 FPS đều xuống; 1% Low theo giây và theo khung (phiên Wuthering Waves); phương sai và độ lệch chuẩn theo giây; giây trống không bao giờ thành 0; Smoothness; nhịp khung; khoảng dừng không tính là frame time; phát hiện giật (mức độ, gộp, FPS thấp kéo dài); tương quan chỉ ghi "trùng thời điểm"; năng lượng (hình thang theo thời gian, không nối khoảng trống) |
| `analysis.LockDetectorTest` | 5 | Đoạn game tự khóa 30/60 FPS được nhận và bỏ (kèm giây chuyển tiếp); tụt FPS thật, FPS dao động, đoạn quá ngắn, game đặt sẵn mốc đó và giây ước tính không bị bỏ; số liệu sau khi bỏ |
| `analysis.CulpritAnalyzerTest` | 6 | Nghi phạm của lần khựng: từng nguồn, thứ tự ưu tiên, không có bằng chứng thì "không thấy nghẽn", phiên cũ "thiếu dữ liệu", FPS thấp kéo dài xét cả khoảng |
| `monitoring.CulpritSourcesTest` | 5 | Xung trung bình theo time_in_state và trần xung; CPU từng luồng (đổi pid, luồng mất, dự phòng stat); PSI ms/giây; lệnh đọc luồng chỉ nhận tên gói hợp lệ |
| `monitoring.ParsersTest` | 10 | `/proc/stat` (iowait tính là rảnh), cụm CPU dạng Snapdragon 8 Elite, `--latency`, chọn layer SurfaceView, quote tham số shell, thermalservice, các định dạng GPU, app foreground, getprop |
| `monitoring.FrameAccumulatorTest` | 4 | Đếm mỗi khung đúng một lần; tràn bộ đệm thì ngắt chuỗi và để trống; màn hình đứng yên là 0 FPS đo được, không phải mất dữ liệu; mất layer thì ngừng tính phủ |
| `monitoring.FpsFallbackTest` | 4 | Tách tên layer Android 15/16; đọc bộ đếm khung hợp thành; tràn số 32 bit, reset, khoảng trống; giây ước tính trong phiên |
| `monitoring.Android16SourcesTest` | 8 | Định dạng `dumpsys gpu --gpuwork`; GPU % từ thời gian hoạt động (UID mới, làm mượt, giới hạn 100 %, bảng bị xóa, khoảng trống); lệnh shell; chọn layer có tiền tố hash; FrameTimeline: nhận dạng, đọc 0,25 s không mất khung, đọc 1 s thì để trống chứ không đếm thiếu |
| `monitoring.SessionEndTest` | 5 | Dừng đo chỉ ghi các giây đã trọn; rời game rồi tự dừng thì bỏ phần đuôi đã rời; bỏ N giây cuối và N giây đầu cùng khung hình của chúng; game đứng hình được tính vào AVG, lúc tắt màn hình thì không |
| `monitoring.GameResolutionTest` | 4 | Độ phân giải game từ Source Crop trong bảng HWC; khung dọc; không có dữ liệu thì để trống; lệnh chỉ nhận tên gói hợp lệ |
| `monitoring.GpuClockTest` | 5 | Giải mã trace perfetto (sự kiện xung GPU, devfreq, gói cắt dở); xung trung bình theo thời gian; đọc tệp trace từng phần; lệnh perfetto cố định; GPU của riêng game |
| `monitoring.DualCellBatteryTest` | 6 | Miền tương đương 6000 mAh → ×1; áp cell + bộ đếm pack → ×2; áp pack → ×1; dòng xả dương và đơn vị mA; không đọc được dòng thì không có công suất; miền không rõ thì ghi "chưa xác minh" |
| `ui.AppSmokeTest` (Robolectric, SDK 36) | 6 | Ghi 2 phiên giả lập (~62 s, có lỗ 10 s mất kết nối và 1 khung giật) vào **SQLite thật**, đọc lại, xuất CSV/JSON; mở mọi màn hình (Đo, Lịch sử, Kết nối, Cài đặt, danh sách phiên, Báo cáo, So sánh), quay lại, xóa phiên. Vẽ thẻ trực tiếp và **cả 3 kiểu lớp phủ** (dọc/ngang) với dữ liệu đầy đủ và với dữ liệu trống. Báo cáo cho phiên có giây FPS ước tính và phiên không có FPS. Phiên có đoạn game tự khóa: lưu, báo cáo, chạm để tính lại, tính lại phiên cũ. Chữ của mọi kiểu lớp phủ nằm trong khung. Nâng cấp cơ sở dữ liệu từ bản 1.0.6; nguồn nghi phạm lưu/đọc đúng; mục Chi tiết gập/mở |

Robolectric là bản cài đặt Android framework chạy trên JVM. Nó bắt được lỗi dựng giao diện, lỗi truy vấn cơ sở dữ liệu và lỗi khi thiếu dữ liệu, nhưng **không thay thế** việc chạy trên máy thật. Robolectric 4.16 cần vài lớp của `androidx.test:monitor` (chỉ có trên Maven của Google). Tôi viết bản thay thế tối thiểu trong `app/src/test/java/androidx/test/`, chỉ dùng cho test.

### Lỗi test phát hiện trong quá trình này

Lần chạy đầu của `AppSmokeTest`, giây ngay sau lỗ mất kết nối hiện FPS = 0 và 10. Nguyên nhân nằm ở dữ liệu giả lập của test: nó trả về 100 dòng, trong khi SurfaceFlinger thật luôn giữ 127 khung. Vì thế bộ gom khung hình hiểu nhầm là "layer mới, chưa đầy bộ đệm". Tôi đã sửa dữ liệu giả lập cho giống thật. Với dữ liệu đúng, bộ gom phát hiện tràn bộ đệm và để trống các giây bị hụt. Test hiện kiểm tra cả hai điều: có 8–13 giây trống, và **không giây nào bị ghi 0**.

## Kiểm tra APK

| Thông số | Giá trị |
|---|---|
| Tệp | `OnePlus_Performance_Monitor.apk` |
| Kích thước | 1059068 byte |
| SHA-256 của APK | `726bdbf11bb2ac0a4ce36bd6a45a0542bec06253c37ab564db22f9b0c8ae570f` |
| Gói / phiên bản | `com.opmonitor.performance` / 1.0.12 (13) |
| minSdk / targetSdk | 35 / 36 |
| Chữ ký | APK Signature Scheme v2 (minSdk 35 không cần v1) |
| Chứng chỉ SHA-256 | `69:C1:F2:01:A4:72:3A:51:F4:F9:9E:D3:F2:FF:41:8D:E2:F1:79:D1:C4:B1:D4:17:0C:6C:0C:97:50:A4:FF:1E` |
| Nội dung | `AndroidManifest.xml`, `classes.dex`, `resources.arsc`, 2 icon PNG. Không có thư viện native |
| Thành phần | `ui.MainActivity` (launcher), `service.MonitorService` (foreground, specialUse, có thuộc tính mô tả bắt buộc), `adb.PairingReceiver` (không export) |

Kotlin stdlib 1.9 có 6 hàm (bộ tạo Comparator, `asStream`) dùng invokedynamic, thứ ART không chạy được. `BytecodeGuard` bảo đảm app không gọi chúng. `IndyStripper` còn thay thân các hàm đó bằng một lệnh ném ngoại lệ, nên dex hoàn toàn sạch.

## Cần bạn kiểm tra trên máy

Theo thứ tự nên thử:
1. Cài APK, mở app, ghép nối theo hướng dẫn. Thử cả cách nhập mã qua thông báo và cách chia đôi màn hình.
2. Tab Kết nối → **Xem / sao chép nhật ký** (có nút **Quét lại khả năng đo** trong đó). Sao chép phần đầu nhật ký và gửi tôi. Danh sách này cho biết GPU %, nhiệt CPU và đơn vị pin có đọc được trên firmware của bạn không.
3. Đo một game khoảng 5 phút rồi so với Scene đo cùng lúc. Lưu ý Smoothness của app tính theo khung hình (chặt hơn). Số "giây đạt ≥N FPS" mới là chỉ số gần cách Scene.
4. Dừng đo rồi đo lại ngay: phải bắt đầu được phiên mới, không bị "vạch ngang".
5. Rút sạc vài phút, mở tab Kết nối → Xem / sao chép nhật ký, xem dòng PIN KÉP báo ×1 hay ×2 và độ tin cậy.
6. Khởi động lại máy, bật lại Gỡ lỗi không dây, kiểm tra app tự kết nối.
