# ByteMe: phác đồ đo hiệu năng từ `510f641` đến `HEAD`

## Phạm vi đối chiếu

- Baseline: `510f641` (`docs: viết lại README súc tích, loại bỏ văn phong AI slop`).
- Bản mới: commit tại thời điểm lập phác đồ `340dd7649ef3c07fb655951a420d5cd274fbd4f3`.
- Tài liệu nguồn được chắt lọc: `byteme doc/Bảy vấn đề Người 2 đã xử lý.html`, `byteme doc/Bảy vấn đề Người 3 đã xử lý.html`, `byteme doc/bao-cao-nguoi-4.md`; đối chiếu thêm `docs/phase2-results.md`, `docs/order-flow-phase2.md`, các benchmark và test trong repo.

Trong thư mục `byteme doc` hiện có 2 HTML báo cáo, 1 MD báo cáo và các HTML/JS/CSS tài nguyên lưu kèm. Phần tài nguyên khung artifact không phải nội dung báo cáo nên không tính thành hạng mục đo.

## Hạng mục đưa vào notebook

| # | Thay đổi từ baseline | Phép đo trong notebook | Chỉ số cần đọc |
|---|---|---|---|
| 1 | Checkout: cập nhật tồn kho có điều kiện trong SQL, thứ tự khóa ổn định, truy vấn/dọn giỏ gộp, khóa giỏ và đơn | Flash sale 2.000 khách/200 VU, tồn 200; hot-row đủ hàng, 2.000 khách/200 VU | p50/p95/p99, req/s, số `201`/`409`/`503`, oversell, lost update; hiệu năng chỉ có ý nghĩa khi kiểm tra cùng tính đúng đắn |
| 2 | Checkout queue giới hạn transaction đồng thời và trả back-pressure | Cùng workload checkout, so cùng bản `after` khi queue bật mặc định; ghi nhận riêng số 503 và latency | p50/p95/p99, req/s, thành công, quá tải; tránh xem req/s tổng là đơn thành công |
| 3 | Cache thực đơn, ETag/304, index lọc và FULLTEXT ngram, phân trang | Sau khi tạo dữ liệu đơn, tải lặp `GET /api/foods`, `GET /api/foods?page=0&size=50`, tìm kiếm từ khóa, đọc thực đơn có phân trang; thu riêng latency từng route, status và kích thước body nếu có | p50/p95/p99 theo route, req/s, lỗi, ETag/304; cache cold, conditional và warm được tách nhãn. So sánh baseline/current với cùng seed, JVM và máy |
| 4 | N+1 ở danh sách đơn được thay bằng batch fetch | Đọc danh sách đơn có nhiều dòng, cùng page size; đo API list khi DB đã có đơn | p50/p95/p99, req/s, trạng thái. Đếm SQL Hibernate được giữ làm chỉ số giải thích (mục tiêu tài liệu: 7→3 câu cho trang 5 đơn), không suy diễn P95 từ số câu SQL |
| 5 | Login bulkhead và quota | 100 lần login seed account đồng thời; quota được nới như nhau để đo bulkhead | p95, số 200/429/503 và lỗi khác. Cost BCrypt/hash được giữ nguyên; 503 là back-pressure, không tính là request thành công |

## Số liệu tham khảo đã có trong repo

Các số dưới đây lấy từ phép đo local đã ghi nhận trong `docs/order-flow-phase2.md` và `kaggle/results/phase2-order-flow-local/`. Đây là số liệu tham khảo để biết notebook cần tái đo; môi trường/đường gọi khác nên không ghép trực tiếp vào kết quả mới.

| Workload cũ | `510f641` | Bản sau trong báo cáo | Ý nghĩa |
|---|---:|---:|---|
| Flash sale, 400 khách, 100 suất | 26 đơn; 374 lỗi khóa; P95 3.168 ms | Gọi thẳng: 100 đơn, 120,5 req/s, P95 1.352 ms; queue: 100 đơn, 178,2 req/s, P95 975 ms | Sau sửa không mất đơn; queue tăng throughput ~48% so với gọi thẳng trong workload này |
| Hot-row đủ hàng, 400 khách | 25/400 đơn thành công, 10,3 đơn thành công/s | Gọi thẳng: 400/400, 59,1 đơn/s; queue: 400/400, 60,5 đơn/s | Baseline có nhiều lỗi deadlock nhanh; so request/s tổng sẽ gây hiểu nhầm |
| Flash sale, 200 khách, 10 suất | Bán 13 suất, oversell 3 | Bán 10, oversell 0 | Tính đúng đắn tồn kho là điều kiện bắt buộc khi đọc hiệu năng |
| Danh sách đơn, trang 5 đơn | 7 câu SQL | 3 câu SQL theo `@BatchSize`; P95 chưa đo | Có cơ sở kỳ vọng giảm truy vấn, nhưng cần đo latency API |
| Thực đơn và tìm kiếm | Chưa có số P95 tách route | Chưa đo cùng máy/dataset | Được đo trong notebook mới với 5.000 món dữ liệu bổ sung |

Báo cáo Người 4 ghi thêm: BCrypt cost 12 cần khoảng 4 lần CPU cost 10; breaker mở trả lỗi nhanh sau các lần timeout; Nginx + 2 backend giảm lỗi request đọc trong/sau khi dừng một backend từ 35/40 xuống 0/40. Đó là benchmark chi phí cấu hình/khả dụng riêng, không đại diện cho throughput API khỏe.

## Kiểm tra riêng, không gộp vào benchmark hiệu năng

- Circuit breaker khi MySQL lỗi và failover Nginx/2 backend là kiểm tra khả dụng. Dùng `CircuitBreakingLoginLookupTest` và `scripts/test-backend-failover.py`; kết quả failover đã được ghi trong báo cáo Người 4. Chúng không chạy trong notebook benchmark một backend.

## Không đưa vào bảng hiệu năng

- State, Strategy, Factory và thay đổi cấu trúc `OrderService`: là refactor nghiệp vụ; cần regression/đối chiếu chuyển trạng thái, không có cơ sở kỳ vọng nhanh hơn. Dùng `OrderLifecycleTest` làm cổng tương đương hành vi.
- BCrypt cost cấu hình được: benchmark thời gian CPU theo cost là phép đo cấu hình/bảo mật, không phải cải thiện throughput. So sánh login phải giữ cùng cost/hash.
- CI, Dockerfile, OpenAPI, tài liệu, ZAP và bảo mật BOLA không phải workload hiệu năng của thay đổi code; báo cáo kết quả ở đúng nhóm kiểm tra riêng.
- Index flash-sale mới ở `340dd76`: cần đo riêng `EXPLAIN`/truy vấn DB với cardinality và điều kiện lọc đại diện; notebook hiện tập trung API checkout và không gán kết quả cho index này.

## Quy tắc chạy và diễn giải

Notebook `kaggle/script/byteme_phase2_comparison.ipynb` chạy baseline và bản mới trên cùng máy Kaggle CPU, cùng MySQL, schema/seed tương thích, JVM, heap, pool, số VU và vòng warm-up. Tạo hai JAR từ đúng commit trước khi upload dataset. Chạy toàn bộ notebook theo thứ tự; CSV và biểu đồ được ghi vào `/kaggle/working`.

Các kết quả đã có trong repo (`docs/order-flow-phase2.md`, `kaggle/results/phase2-order-flow-local/`) là phép đo local cũ: flash sale service-level, không thay thế số HTTP trên cùng máy. Baseline README P95 8,56 giây là workload hỗn hợp pha 1, không đem so trực tiếp với P95 route riêng. Báo cáo cuối phải nêu commit, cấu hình, lượng dữ liệu, số vòng và phân vị; không gọi chênh lệch nhỏ là cải thiện nếu không ổn định qua nhiều vòng.

## Trạng thái lần chạy hiện tại

Notebook đã được chuẩn bị để chạy toàn bộ so sánh trong Kaggle. Trong workspace hiện chưa có hai JAR baseline/current để nạp, và Docker daemon không chạy; do đó chưa thể tạo số đo mới tại máy này. Kết quả local hiện có được trích dẫn như dữ liệu tham khảo, không gắn nhãn là kết quả của lần chạy notebook mới.
