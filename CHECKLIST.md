# Checklist phase 2 — ByteMe

[Đề phase 2](https://github.com/maytinhdibo/KTPM-architecture-solution/blob/main/2026.md#goi-y-pha-2)

- [x] **1. Refactor để dễ sửa nghiệp vụ — Người 3**
  - [x] Tách quy tắc chuyển trạng thái đơn (**State**), xử lý theo loại đơn (**Strategy**) và tạo đơn từ giỏ (**Factory**).
  - [x] Chạy test hồi quy để xác nhận các luồng đặt, xác nhận và hủy đơn vẫn đúng.

- [ ] **2. Tăng tốc API đọc — Người 2**
  - [x] Thêm index `(status, category_id)`, tìm kiếm `FULLTEXT` (ngram) và phân trang `page`/`size` tùy chọn cho `GET /api/foods` và `/api/foods/search`.
  - [x] Dùng **Decorator** (`CachedFoodService`, Caffeine, TTL 30 giây) và **Observer** (`FoodUpdatedEvent`) để xóa cache khi món hoặc tồn kho thay đổi. Thêm `ETag` và `Cache-Control` cho GET công khai. Đã kiểm chứng trên MySQL 8.4, xem [kết quả](docs/phase2-results.md).
  - [x] Sửa **N+1** ở danh sách đơn bằng cách lấy một trang đơn rồi tải chi tiết cả trang trong một lượt (`@BatchSize`).
  - [ ] So sánh **số câu SQL và P95** trước/sau. Số câu SQL đã đo (trang 5 đơn: 7 → 3); P95 chờ script k6 của Người 1.

- [x] **3. Giữ đúng tồn kho khi nhiều khách đặt cùng lúc — Người 3**
  - [x] Trừ tồn kho bằng `UPDATE` có điều kiện đủ hàng trong transaction tạo đơn.
  - [x] Chạy kịch bản flash sale, đối chiếu số đơn thành công với lượng hàng đã trừ. Mục tiêu **0 đơn bán vượt tồn**. Hàng đợi tạo đơn là phần tùy chọn.

- [x] **4. Giữ API hoạt động khi quá tải hoặc có sự cố — Người 4**
  - [x] Dùng **Bulkhead** để cô lập tải login, trả `503 LOGIN_BUSY` khi pool và hàng đợi đầy.
  - [x] Dùng **Circuit Breaker** để login trả nhanh `503 LOGIN_UNAVAILABLE` khi DB lỗi liên tiếp và tự phục hồi khi DB hoạt động lại.
  - [x] Đặt **Nginx trước hai backend**, tắt thử một backend giữa lúc có tải và đo tỷ lệ request lỗi.

- [x] **5. Bảo vệ đăng nhập và kiểm tra bảo mật — Người 4**
  - [x] Cho phép cấu hình **BCrypt cost** và xác nhận tài khoản cũ vẫn đăng nhập được.
  - [x] Đo chi phí CPU ở các mức BCrypt.
  - [x] Bổ sung **rate limit tổng** cho login trên mỗi backend, giữ quota IP/email và trả `429` khi vượt hạn mức.
  - [x] Chạy lại **ZAP** thụ động để đối chiếu cảnh báo bảo mật.

- [x] **6. Đo và chứng minh thay đổi — Người 1 + Người 4**
  - [x] **Người 1** cấu hình Actuator/Micrometer để đo CPU, kết nối DB và độ trễ từng API. Dùng Observer để ghi sự kiện đơn hàng sau khi commit. Thêm **GitHub Actions** chạy Maven test trên mỗi PR.
  - [x] **Người 1** chạy k6 trước/sau trên cùng cấu hình Kaggle CPU, lặp 3 lần và lưu CSV. [Notebook và hướng dẫn](kaggle/script/README.md#benchmark-pha-2-của-người-1) đã sẵn sàng.
  - [x] **Người 4** viết **ADR và README** giải thích lựa chọn và lưu [kết quả kiểm tra cục bộ](docs/phase2/role4-results.md).
