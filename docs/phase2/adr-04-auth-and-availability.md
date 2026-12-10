# ADR-04 — Cô lập tải đăng nhập và duy trì API khi một backend dừng

Phase 1 ghi nhận P95 8,56 giây ở tải hỗn hợp. Số đó chưa xác định được BCrypt hay DB là nút thắt. Compose phase 1 cũng có một backend duy nhất, nên mất tiến trình đó là mất đường vào API. Các quyết định dưới đây nhắm vào từng tình huống và có kịch bản kiểm chứng riêng.

| Vấn đề | Quyết định và lý do | Phương án đã cân nhắc |
|---|---|---|
| Chi phí BCrypt | Giữ cost mặc định 10, cho cấu hình bằng `AUTH_BCRYPT_COST`. Hash mới dùng cost mới, login đọc cost trong hash đã lưu. | Hạ cost dưới 10 làm giảm chi phí đoán mật khẩu. Tự băm lại lúc login làm tăng tải và cần kế hoạch nâng cấp dữ liệu riêng. |
| Nhiều login đồng thời | Dùng pool Resilience4j riêng cho `/api/auth/token`, mặc định 2 worker và 4 chỗ chờ. Request hết chỗ nhận `503 LOGIN_BUSY`, servlet nhả luồng khi chờ kết quả. | Tăng pool HTTP không giới hạn phần CPU dành cho BCrypt. Hàng đợi lớn kéo dài thời gian chờ lúc quá tải. |
| MySQL lỗi liên tiếp | Bọc đúng thao tác tìm tài khoản bằng Circuit Breaker. Sau 3 lỗi hạ tầng liên tiếp, gọi mới nhận `503 LOGIN_UNAVAILABLE` ngay. Sau 10 giây thử một lượt. | Bọc toàn bộ login dễ tính cả sai thông tin đăng nhập vào lỗi hệ thống. Retry nhiều lần nhân tải dồn vào DB đang gặp sự cố. |
| Nhiều nguồn cùng gọi login | Giữ quota IP/email và thêm quota tổng Resilience4j mặc định 20 request mỗi giây trên mỗi backend. Chặn ngay bằng `429`. | Quota dùng chung qua Redis phù hợp nếu cần hạn mức nhất quán giữa replica, đổi lại phải vận hành thêm kho đếm và xử lý khi Redis gián đoạn. |
| Một backend dừng | Nginx phân phối yêu cầu sang hai replica. DNS Docker cập nhật danh sách replica và Nginx có thể thử replica khác cho request đọc khi gặp lỗi kết nối. Hai replica dùng chung khóa JWT và MySQL. | Một backend có restart policy vẫn có lúc không phục vụ được. Tách thành microservices tạo thêm vận hành trong khi mục tiêu hiện tại chỉ cần dự phòng tiến trình. |

Overlay Compose chỉ publish HTTP của Nginx trên loopback. Nginx đặt lại header IP theo kết nối nhận được và backend dùng header của proxy trong mạng Compose. Quota IP/email/tổng, Bulkhead và Circuit Breaker đều giữ trạng thái riêng mỗi replica. MySQL, Nginx và máy Docker vẫn là điểm gián đoạn chung. Kịch bản failover đo request GET, chưa đo mức bảo đảm cho giao dịch đang ghi khi tiến trình dừng.

[Kết quả trước/sau và cách chạy lại](role4-results.md).
