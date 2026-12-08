# Checklist phase 2 — ByteMe

[Đề phase 2](https://github.com/maytinhdibo/KTPM-architecture-solution/blob/main/2026.md#goi-y-pha-2)

- [ ] **1. Refactor để dễ sửa nghiệp vụ — Người 3**
  - Tách quy tắc chuyển trạng thái đơn (**State**), xử lý theo loại đơn (**Strategy**) và tạo đơn từ giỏ (**Factory**).
  - Chạy test hồi quy để xác nhận các luồng đặt, xác nhận và hủy đơn vẫn đúng.

- [ ] **2. Tăng tốc API đọc — Người 2**
  - Thêm index, tìm kiếm `FULLTEXT` và phân trang. Dùng Caffeine, ETag và xóa cache khi món thay đổi.
  - Sửa **N+1** ở danh sách đơn bằng cách lấy một trang đơn rồi tải chi tiết cả trang trong một lượt. So sánh **số câu SQL và P95** trước/sau.

- [ ] **3. Giữ đúng tồn kho khi nhiều khách đặt cùng lúc — Người 3**
  - Trừ tồn kho bằng `UPDATE` có điều kiện đủ hàng trong transaction tạo đơn.
  - Chạy kịch bản flash sale, đối chiếu số đơn thành công với lượng hàng đã trừ. Mục tiêu **0 đơn bán vượt tồn**. Hàng đợi tạo đơn là phần tùy chọn.

- [ ] **4. Giữ API hoạt động khi quá tải hoặc có sự cố — Người 4**
  - [x] Dùng **Bulkhead** để cô lập tải login, trả `503 LOGIN_BUSY` khi pool và hàng đợi đầy.
  - [x] Dùng **Circuit Breaker** để login trả nhanh `503 LOGIN_UNAVAILABLE` khi DB lỗi liên tiếp và tự phục hồi khi DB hoạt động lại.
  - [ ] Đặt **Nginx trước hai backend**, tắt thử một backend giữa lúc có tải và đo tỷ lệ request lỗi.

- [ ] **5. Bảo vệ đăng nhập và kiểm tra bảo mật — Người 4**
  - [x] Cho phép cấu hình **BCrypt cost** và xác nhận tài khoản cũ vẫn đăng nhập được.
  - [ ] Đo chi phí CPU ở các mức BCrypt.
  - [x] Bổ sung **rate limit tổng** cho login trên mỗi backend, giữ quota IP/email và trả `429` khi vượt hạn mức.
  - [ ] Chạy lại **ZAP** để đối chiếu cảnh báo bảo mật.

- [ ] **6. Đo và chứng minh thay đổi — Người 1 + Người 4**
  - **Người 1** thêm Actuator/Micrometer để đo CPU, kết nối DB và độ trễ từng API. Dùng Observer để ghi sự kiện đơn hàng. Chạy k6 trước/sau trên cùng cấu hình Kaggle CPU, lặp 3 lần và lưu CSV. Thêm **GitHub Actions** chạy test trên mỗi PR.
  - **Người 4** viết **ADR và README** giải thích vì sao chọn từng giải pháp, dựa trên kết quả đo.
