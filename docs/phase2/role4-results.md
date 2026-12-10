# ByteMe phase 2 — Kết quả Người 4

Kiểm tra ngày 08/12/2026 trên cùng máy macOS ARM64, Docker Compose 2.36.2 (OrbStack), MySQL 8.4, Nginx 1.30.8 và Java 21. `mvnw clean verify` đạt **96/96**. Đây là các phép thử cục bộ. Mốc tải chung và bảng P95/RPS trên Kaggle CPU thuộc lần đo của cả nhóm.

## Đo CPU BCrypt

Đo trực tiếp `BCryptPasswordHasher` trong JVM Temurin 21.0.4. Mỗi cost có 3 lượt làm nóng và 9 mẫu cho mỗi phép băm/xác minh. Bảng dùng trung vị thời gian CPU của luồng chạy, không gồm HTTP, JWT hoặc MySQL.

| Cost | Tạo hash, ms CPU | Xác minh, ms CPU |
|---:|---:|---:|
| 10 | 73,28 | 73,27 |
| 11 | 147,38 | 147,55 |
| 12 | 296,39 | 297,32 |

Cost 12 dùng khoảng 4 lần CPU của cost 10 trong phép đo này. Giữ cost 10 mặc định cho ByteMe. Khi đo login ở cost mới, tạo tài khoản thử mới vì hash đã lưu quyết định cost xác minh. [CSV gốc](bcrypt-local.csv)

```sh
./mvnw -q test-compile dependency:build-classpath -Dmdep.outputFile=target/benchmark.classpath
java -cp "target/test-classes:target/classes:$(cat target/benchmark.classpath)" \
  org.example.dev.BCryptCostBenchmark > bcrypt-local.csv
```

## Ba lớp bảo vệ login

| Kịch bản thử riêng | Kết quả kiểm tra |
|---|---|
| Bulkhead: 1 worker, không có hàng đợi, 4 login cùng lúc | 1 lần `200`, 3 lần `503 LOGIN_BUSY`. API thực đơn vẫn `200`. Login tiếp theo thành công. |
| Circuit Breaker: dừng MySQL, timeout lấy kết nối thử nghiệm 800 ms | Ba lỗi đầu mất 836–863 ms. Lần tiếp theo trả `503 LOGIN_UNAVAILABLE` sau 12 ms. Sau khi bật MySQL, login phục hồi mà không khởi động lại backend. |
| Rate Limiter: 2 yêu cầu trong 5 giây | Hai lần `200`, lượt thứ ba trả `429 LOGIN_RATE_LIMITED` sau 5 ms với `Retry-After: 5`. Hết cửa sổ, login lại thành công. |

## Dừng một backend khi có tải

Chạy cùng JAR phase 2, cùng MySQL và Nginx 1.30.8, với thực đơn mẫu 17 món. Chỉ đổi từ một sang hai replica. Script gửi 20 request `GET /api/foods` trước lúc dừng, 20 trong lúc dừng và 20 sau khi xác nhận container đã dừng. Mỗi lượt đọc đủ JSON và tự bật lại container đã dừng.

| Mô hình | Lỗi trước lúc dừng | Lỗi trong lúc dừng | Lỗi khi replica đã dừng |
|---|---:|---:|---:|
| Nginx + 1 backend | 0/20 | 15/20 (75%) | 20/20 (100%) |
| Nginx + 2 backend | 0/20 | 0/20 | 0/20 |

Biến thể một backend dùng `up -d --scale backend=1`, rồi thêm `--replicas 1` khi gọi script trong [README](../../README.md). Kịch bản này đo khả năng tiếp tục đọc khi một tiến trình dừng. [Số HTTP theo từng giai đoạn](failover-local.json)

## Chạy lại kiểm tra ZAP

ZAP 2.17.1 quan sát thụ động cùng 8 request GET qua Nginx 1.30.8, gồm thực đơn, health, Swagger và `/api/cart` chưa đăng nhập (kỳ vọng `401`). So sánh JAR phase 1 (`510f641`) với JAR phase 2 (`4a135e4`) trên cùng stack. Cả hai lượt hoàn tất với cùng 5 nhóm cảnh báo.

| Mức | Phase 1 | Phase 2 | Cảnh báo |
|---|---:|---:|---|
| High | 1 | 1 | Phiên bản DOMPurify trong bundle Swagger. |
| Medium | 1 | 1 | Hai trang Swagger thiếu CSP. |
| Low | 2 | 2 | Header `Server` và dấu thời gian trong JavaScript. |
| Informational | 1 | 1 | Nhận diện ứng dụng web. |

Cảnh báo phiên bản Nginx xuất hiện ở lượt thử ban đầu với 1.28.3 và không còn ở lượt chạy lại với 1.30.8. Các cảnh báo Swagger vẫn cần xử lý riêng. Phạm vi thụ động ở đây hẹp hơn báo cáo ZAP phase 1 lưu trong repo. [Dữ liệu tổng hợp](zap-passive-local.json) · [Thông báo bảo mật Nginx](https://nginx.org/en/security_advisories.html)

Sau khi stack hai backend sẵn sàng, chạy kế hoạch từ thư mục gốc. Thay `byteme-scale_default` nếu dùng tên project Compose khác.

```sh
mkdir -p .local/zap-report
docker run --rm --network byteme-scale_default \
  -v "$PWD/.local/zap-report:/zap/wrk" \
  -v "$PWD/zap/phase2-passive/plan.yaml:/zap/wrk/plan.yaml:ro" \
  ghcr.io/zaproxy/zaproxy:stable zap.sh -cmd -autorun /zap/wrk/plan.yaml
```
