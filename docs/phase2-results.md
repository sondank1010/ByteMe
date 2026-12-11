# Kết quả cải tiến pha 2

Mỗi cải tiến ghi vào một mục riêng trước khi gộp, để cuối cùng có bảng tích lũy.

## Người 2: hiệu năng đọc (thực đơn, tìm kiếm, cache)

### Thay đổi

| Hạng mục | Trước | Sau |
|---|---|---|
| Lọc thực đơn | Chỉ có index tự tạo của khóa ngoại trên `category_id`; `status` phải kiểm tra từng dòng | Index `idx_foods_status_category (status, category_id)`; tác động nhỏ vì hầu hết món đều ACTIVE |
| Tìm kiếm | `LIKE '%kw%'` trên `name`, `description` (quét toàn bảng) | `FULLTEXT ... WITH PARSER ngram`, `MATCH ... AGAINST ("kw" IN BOOLEAN MODE)`; từ khóa 1 ký tự vẫn dùng LIKE |
| Kích thước phản hồi | Luôn trả toàn bộ | `page`/`size` tùy chọn (size tối đa 100); bỏ cả hai thì trả toàn bộ như cũ |
| Cache server | Không | Caffeine, TTL 30 giây, tối đa 1000 khóa |
| Cache HTTP | Không | `ETag` (SHA-256 nội dung) + `Cache-Control: public, max-age=30`, `If-None-Match` khớp trả 304 |
| Xóa cache | Không áp dụng | `FoodUpdatedEvent` sau commit |

### Design pattern

- **Decorator** (`CachedFoodService` bọc `FoodService`, cùng interface `FoodCatalog`): không sửa nghiệp vụ, tắt bằng `FOOD_CACHE_ENABLED=false`. Cache nằm ngoài `FoodService`, nên `ArchitectureTest` (service không import web/DB) vẫn xanh.
- **Observer** (`FoodUpdatedEvent`, Spring `ApplicationEvent`): `FoodService` phát sự kiện khi tạo, sửa, xóa món và khi đổi tồn kho; `CachedFoodService` nghe ở `AFTER_COMMIT` và xóa cache. `FoodService` không biết cache tồn tại.
- Chi phí: thêm interface và một lớp; luồng đọc đi qua một tầng gián tiếp.

### Độ cũ tối đa của dữ liệu cache

- Thông thường: 0 giây sau commit (cache bị xóa ngay).
- Trường hợp xấu nhất: tối đa `food.cache.ttl-seconds` (30 giây). Một request đọc bản cũ trước khi commit, rồi ghi vào cache sau khi cache đã bị xóa, sẽ giữ bản cũ đến hết TTL.
- Trình duyệt hoặc CDN giữ bản trả về tối đa 30 giây (`max-age=30`) trước khi hỏi lại bằng ETag, nên người dùng có thể thấy dữ liệu cũ thêm tối đa 30 giây.
- Tồn kho nằm trong `FoodDto`, nên mỗi lần đặt hoặc hủy đơn cũng xóa cache. Lúc flash sale, tỷ lệ cache hit của `/api/foods` sẽ thấp; đây là đánh đổi để không hiển thị tồn kho sai.

### Đã kiểm chứng trên MySQL 8.4 (Testcontainers)

`FoodSearchIntegrationTest`: FULLTEXT trả cùng kết quả với LIKE cũ trên 16 từ khóa; lọc theo danh mục và loại món INACTIVE đúng; `EXPLAIN` dùng `idx_foods_status_category` (`type=ref`) và `ft_foods_name_description` (`type=fulltext`); sửa món thì cache bị xóa và FULLTEXT thấy bản ghi mới.

### N+1 ở danh sách đơn (`GET /api/orders`)

Trước: một câu lấy trang đơn, rồi mỗi đơn thêm một câu lấy món. Sau: `@BatchSize(size = 100)` trên `Order.items` lấy món của cả trang bằng một câu `IN`.

| Trang đơn | Trước | Sau |
|---|---|---|
| 5 đơn (đo trên MySQL 8.4) | 7 câu SQL | 3 câu SQL |
| N đơn, N ≤ 100 (suy ra từ cách tải) | N + 2 | 3 |

`OrderIntegrationTest.orderListLoadsItemsOfTheWholePageInOneQuery` đếm bằng Hibernate statistics. P95 chưa đo.

### Số đo trước/sau

Kịch bản k6 dùng chung đã được chuẩn bị. Bảng này chờ kết quả 3 lượt mỗi bản trên Kaggle CPU. [Hướng dẫn chạy và xuất CSV](../kaggle/script/README.md#benchmark-pha-2-của-người-1).

| Endpoint | Chỉ số | Trước (`510f641`) | Sau |
|---|---|---|---|
| `GET /api/foods` | P95 | chưa đo | _chưa đo_ |
| `GET /api/foods/search` | P95 | chưa đo | _chưa đo_ |
| `GET /api/orders` (trang 5 đơn) | P95 | chưa đo | _chưa đo_ |
| `GET /api/foods` | tỷ lệ cache hit | không áp dụng | _chưa đo_ |

### Hạn chế đã biết

- Phân trang cắt trong bộ nhớ trên kết quả đã cache, chưa dùng `LIMIT/OFFSET` ở DB. Thực đơn một nhà hàng nhỏ nên chấp nhận được.
- FULLTEXT ngram khớp theo cụm nhưng không còn là "chuỗi con tuyệt đối": từ khóa ngắn hơn 2 ký tự phải dùng LIKE. Trên dữ liệu seed, 16 từ khóa thử (có hoa/thường, có dấu/không dấu, cụm nhiều từ) cho cùng tập món với LIKE cũ; chưa thử trên dữ liệu lớn.
- Cache nằm trong bộ nhớ từng instance. Khi chạy Nginx + 2 backend (việc của Người 4), instance còn lại chỉ cập nhật sau tối đa 30 giây (TTL).
