# ProCam – camera chuyên nghiệp cho Android 10+

Camera2 (RAW_SENSOR) → pipeline GPU (OpenGL ES 3.0) tự xử lý: trừ black level, lens shading, demosaic, WB (Kelvin/tint/thẻ xám), CCM theo ma trận của cảm biến, curve live, LUT 3D (.cube), film sim (grain/halation/bloom/vignette).
Xuất: DNG, JPEG, PNG, WebP, TIFF(8-bit). Quay video thường (Rec.709) hoặc Log (S-Log3 / LogC3 / V-Log / Flat Log), HEVC/H.264, 24/30/60fps, 1080p/4K.

## Cách lấy APK
**Cách 1 – GitHub Actions (không cần cài gì):** tạo repo, đẩy toàn bộ thư mục này lên, vào tab *Actions → Build APK*, tải artifact `ProCam-apk`.
**Cách 2 – Android Studio:** File ▸ Open thư mục này, chờ Gradle sync, rồi Build ▸ Build APK(s) (hoặc `gradle :app:assembleRelease` với Gradle 8.9, JDK 17).
APK release được ký bằng debug key nên cài thẳng được (bật "Cài từ nguồn không rõ").
