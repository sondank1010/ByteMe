# Checklist phase 2 — ByteMe

[Đề phase 2](https://github.com/maytinhdibo/KTPM-architecture-solution/blob/main/2026.md#goi-y-pha-2)

- [ ] **1. Refactor để dễ sửa nghiệp vụ — Người 3**
  - Tách quy tắc chuyển trạng thái đơn (**State**), xử lý theo loại đơn (**Strategy**) và tạo đơn từ giỏ (**Factory**).
  - Chạy test hồi quy để xác nhận các luồng đặt, xác nhận và hủy đơn vẫn đúng.

- [ ] **2. Tăng tốc API đọc — Người 2**
  - [x] Thêm index `(status, category_id)`, tìm kiếm `FULLTEXT` (ngram) và phân trang `page`/`size` tùy chọn cho `GET /api/foods` và `/api/foods/search`.
  - [x] Dùng **Decorator** (`CachedFoodService`, Caffeine, TTL 30 giây) và **Observer** (`FoodUpdatedEvent`) để xóa cache khi món hoặc tồn kho thay đổi. Thêm `ETag` và `Cache-Control` cho GET công khai. Đã kiểm chứng trên MySQL 8.4, xem [kết quả](docs/phase2-results.md).
  - [ ] Sửa **N+1** ở danh sách đơn bằng cách lấy một trang đơn rồi tải chi tiết cả trang trong một lượt.
  - [ ] So sánh **số câu SQL và P95** trước/sau. Chờ script k6 của Người 1.

- [ ] **3. Giữ đúng tồn kho khi nhiều khách đặt cùng lúc — Người 3**
  - Trừ tồn kho bằng `UPDATE` có điều kiện đủ hàng trong transaction tạo đơn.
  - Chạy kịch bản flash sale, đối chiếu số đơn thành công với lượng hàng đã trừ. Mục tiêu **0 đơn bán vượt tồn**. Hàng đợi tạo đơn là phần tùy chọn.

- [ ] **4. Giữ API hoạt động khi quá tải hoặc có sự cố — Người 4**
  - Dùng **Bulkhead** để tải login ít kéo chậm API khác, **Circuit Breaker** để login trả lỗi nhanh khi DB lỗi liên tiếp.
  - Đặt **Nginx trước hai backend**, tắt thử một backend giữa lúc có tải và đo tỷ lệ request lỗi.

- [ ] **5. Bảo vệ đăng nhập và kiểm tra bảo mật — Người 4**
  - Rà soát **rate limit** cho login, đo chi phí CPU ở các mức BCrypt và chạy lại **ZAP** để đối chiếu cảnh báo bảo mật.

- [ ] **6. Đo và chứng minh thay đổi — Người 1 + Người 4**
  - **Người 1** thêm Actuator/Micrometer để đo CPU, kết nối DB và độ trễ từng API. Dùng Observer để ghi sự kiện đơn hàng. Chạy k6 trước/sau trên cùng cấu hình Kaggle CPU, lặp 3 lần và lưu CSV. Thêm **GitHub Actions** chạy test trên mỗi PR.
  - **Người 4** viết **ADR và README** giải thích vì sao chọn từng giải pháp, dựa trên kết quả đo.
