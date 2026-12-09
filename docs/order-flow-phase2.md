# Phase 2: luồng đặt đơn nhất quán và chịu tải đỉnh

## 1. Đánh giá hệ thống trước cải tiến

Đối chiếu đặc tả (UC13 tạo đơn, UC15/UC17 hủy, vòng đời đơn) với code phase 1 và mục "hạn chế phase 1" trong
[architecture-single-restaurant.md](architecture-single-restaurant.md):

| # | Vấn đề | Nguyên nhân trong code phase 1 | Hậu quả |
|---|---|---|---|
| 1 | Bán quá tồn kho, lost update | `FoodService.reserveStock`: `findById` (đọc snapshot, không khóa) → so sánh trong Java → `setStockQuantity(stock - q)`; Hibernate ghi giá trị tuyệt đối | Hai checkout cùng đọc `stock = 10`, cùng ghi `9`: bán 2 suất nhưng kho chỉ giảm 1 |
| 2 | Deadlock hàng loạt khi nhiều người mua cùng món | `INSERT order_items` lấy khóa **S** trên hàng `foods` (FK), sau đó flush `UPDATE foods` cần khóa **X** → hai transaction cùng giữ S, cùng chờ X | InnoDB hủy một bên → `409 CONCURRENT_UPDATE`; ở tải đỉnh đa số request thất bại |
| 3 | Bấm "Đặt hàng" 2 lần tạo 2 đơn | `getItemsForCheckout` đọc giỏ không khóa | Một giỏ thành nhiều đơn, trừ kho nhiều lần |
| 4 | Hủy/xác nhận đồng thời | `findById` đơn không khóa; hủy hai lần cùng thấy `PENDING` | Hoàn kho hai lần, hoặc đơn `CANCELLED` bị ghi đè thành `CONFIRMED` mà kho đã hoàn |
| 5 | Admin sửa món ghi đè tồn kho | `Food` cập nhật mọi cột | Sửa giá trong lúc flash sale đưa `stock_quantity` về giá trị cũ |
| 6 | Không có giới hạn tải cho checkout | Mỗi thread Tomcat (tối đa 200) mở một transaction checkout | Hàng trăm transaction cùng xếp hàng chờ khóa một hàng `foods` |
| 7 | Khó mở rộng/kiểm thử | `switch` trong `canMove`, `if (orderType == ...)` trong `applyOrderTypeRules`, dựng đơn lẫn trong `create` | Thêm loại đơn (vd mang về) phải sửa nhiều chỗ trong `OrderService` |
| 8 | Nhiều round-trip | Mỗi món 1 `SELECT foods` + 1 `UPDATE` lúc flush; dọn giỏ = đọc lại giỏ + 1 `DELETE` mỗi dòng | Giữ khóa lâu hơn cần thiết |

## 2. Kiến trúc và mẫu thiết kế được chọn

**Nguyên tắc:** MySQL là nơi duy nhất quyết định còn hàng hay không (một câu lệnh nguyên tử), mọi transaction ghi
khóa theo **cùng một thứ tự** để không deadlock, và số transaction checkout song song được **giới hạn** ở tầng ứng dụng.

| Mẫu / kỹ thuật | Ở đâu | Giải quyết |
|---|---|---|
| Cập nhật có điều kiện nguyên tử `UPDATE foods SET stock = stock - ? WHERE id = ? AND status='ACTIVE' AND stock >= ?` | `FoodRepository.decrementStockIfAvailable`, `FoodService.reserveAll` | #1: không đọc–sửa–ghi trong Java, 0 dòng bị ảnh hưởng = hết hàng |
| Thứ tự khóa cố định: giỏ → `foods` theo id tăng dần → insert đơn | `OrderService.create`, `FoodService.reserveAll/releaseAll` | #2: transaction lấy khóa X trên `foods` *trước* khi insert `order_items` nên không còn nâng S→X |
| Khóa bi quan theo hàng (`SELECT ... FOR UPDATE`) cho giỏ và đơn | `CartRepository.findByUserIdForUpdate`, `OrderRepository.findForUpdate` | #3, #4: thao tác trên cùng một giỏ/đơn chạy tuần tự; khóa theo khách/đơn nên không gây tranh chấp giữa các khách |
| `@DynamicUpdate` | `Food` | #5 |
| **Command + Producer–Consumer** (bulkhead + back-pressure) | `CheckoutQueue` | #6: thread HTTP là producer, 8 worker là consumer; hàng đợi có giới hạn, đầy → `503 CHECKOUT_BUSY` ngay |
| **State** | `service/order/OrderState` | #7: mỗi trạng thái một lớp, tự biết bước chuyển hợp lệ và metadata khi vào |
| **Strategy** | `service/order/OrderTypePolicy`, `DineInPolicy`, `DeliveryPolicy` | #7: quy tắc theo loại đơn (trường bắt buộc, thanh toán, bước sau PROCESSING) |
| **Factory** | `service/order/OrderFactory` | #7: dựng đơn + snapshot tên/giá từ giỏ, tách khỏi điều phối transaction |
| Gộp truy vấn | `findAllById` một lần, `join fetch` giỏ, `DELETE` giỏ một câu | #8 |

**Vì sao không dùng khóa lạc quan (`@Version`)?** Trong flash sale hầu hết request đụng cùng một hàng; với `@Version`
đa số sẽ thất bại và phải thử lại, càng tải càng tệ. `UPDATE ... WHERE stock >= ?` không bao giờ thất bại "giả", chỉ
thất bại khi thật sự hết hàng, và tốn đúng một round-trip.

**Vì sao không dùng Redis / message broker?** Bài toán là một nhà hàng, một instance; thêm hạ tầng làm tăng chi phí vận
hành mà MySQL đã đủ bảo đảm nhất quán. Hàng đợi trong JVM đủ để giới hạn tải; API vẫn đồng bộ (client nhận đúng
`201`/`409` như trước).

## 3. Các file đã sửa

| File | Thay đổi | Lý do |
|---|---|---|
| `service/OrderService.java` | `create` chỉ còn điều phối: Strategy → khóa giỏ → `reserveAll` → `OrderFactory` → lưu → dọn giỏ. Đổi trạng thái dùng `findForUpdate` + `OrderState.transition`; bỏ `canMove`, `applyOrderTypeRules` | #1–#4, #7 |
| `service/order/OrderState.java` (mới) | State: `Pending`, `Confirmed`, `Processing`, `Shipping`, `Completed`, `Cancelled` | Thay `switch`; logic "vào trạng thái" (confirmedBy, cancelledAt, completedAt, hoàn kho) nằm cạnh trạng thái |
| `service/order/OrderTypePolicy.java`, `DineInPolicy.java`, `DeliveryPolicy.java`, `RequestFields.java` (mới) | Strategy theo `OrderType` | Thay `if (orderType == ...)`; thêm loại đơn = thêm một lớp |
| `service/order/OrderFactory.java` (mới) | Dựng `Order` + `OrderItem` snapshot từ giỏ | Tách việc dựng đơn, test không cần DB |
| `service/CheckoutQueue.java` (mới) | Command + Producer–Consumer; bật/tắt bằng `orders.checkout-queue.*` | Giới hạn transaction checkout song song, từ chối sớm khi quá tải, lệnh hết hạn chờ không bao giờ chạy |
| `service/FoodService.java` | `reserveStock/releaseStock` → `reserveAll/releaseAll` (1 SELECT + UPDATE nguyên tử theo id tăng dần) | #1, #2, #8 |
| `service/CartService.java` | `lockItemsForCheckout` (FOR UPDATE + join fetch), `clearCart` một câu DELETE; sửa giỏ cũng khóa giỏ | #3, #8; món thêm lúc đang checkout không bị dọn mất |
| `repository/FoodRepository.java` | `decrementStockIfAvailable`, `incrementStock` | Câu lệnh nguyên tử |
| `repository/CartRepository.java` | `findByUserIdForUpdate`, `deleteItemsOfUser` | Khóa giỏ, dọn giỏ một câu |
| `repository/OrderRepository.java` | `findForUpdate` | Khóa đơn khi đổi trạng thái |
| `entity/Food.java` | `@DynamicUpdate` | #5 |
| `controller/OrderController.java` | `POST /api/orders` đi qua `CheckoutQueue` | #6 |
| `common/BusinessException.java`, `common/GlobalErrors.java` | Loại lỗi `UNAVAILABLE` → `503` | Back-pressure có mã lỗi rõ ràng |
| `application.yml` | `orders.checkout-queue.enabled/workers/capacity/wait-timeout` | Cấu hình theo môi trường |

Tầng nghiệp vụ vẫn không import JPA/web (ArchUnit `ArchitectureTest` vẫn pass); khóa và câu lệnh SQL nằm trong repository.

## 4. Bằng chứng hành vi không đổi

- Toàn bộ test cũ vẫn pass sau refactor: `OrderServiceTest`, `OrderIntegrationTest` (MySQL thật), `OrderWebTest`,
  `FoodServiceTest`, `FoodCartSecurityTest`, `DatabaseDesignTests`, `ArchitectureTest`... Chỉ đổi tên hàm được mock
  (`reserveStock` → `reserveAll`, `findById` → `findForUpdate`), không đổi kỳ vọng nghiệp vụ.
- `OrderLifecycleTest.stateMachineMatchesLegacySwitchForEveryTypeAndPair`: so **mọi** cặp (loại đơn × trạng thái hiện
  tại × trạng thái đích) của State pattern với bảng `switch` cũ, phải trùng khớp 100%.
- `OrderServiceTest.everyStatusTransitionMatchesServingTypeAndConfirmationMetadata`: kiểm tra metadata
  (confirmedBy/At, cancelledAt, completedAt, hoàn kho) cho mọi bước chuyển.

## 5. Đo trước/sau

### 5.1 Phương pháp

`src/test/java/org/example/FlashSaleConcurrencyTest.java` chạy Spring Boot + **MySQL 8.4 thật** (Testcontainers) và
chỉ gọi API công khai của `OrderService`, nên **cùng một file test** chạy được trên cả code cũ (commit `510f641`) và code
mới. Mỗi kịch bản: 400 khách, mỗi giỏ {món hot × 1, món phụ × 1}, 64 thread bắn đồng thời, Hikari 20 kết nối;
1 vòng làm nóng + 3 vòng đo (bản cũ dừng sau vòng 1 vì đã vi phạm tính nhất quán). Sau mỗi vòng đếm trực tiếp
trong DB: đã bán (tổng `order_items` của đơn chưa hủy), tồn còn, **oversell** = đã bán − tồn đầu (nếu dương),
**lost update** = tồn đầu − tồn còn − đã bán (phải bằng 0).

Máy đo: laptop Intel Core i5-8265U (4 nhân/8 luồng), 8 GB RAM, Docker Desktop (MySQL giới hạn ~3,8 GB).
Số liệu thô: [kaggle/results/phase2-order-flow-local/](../kaggle/results/phase2-order-flow-local/).

Đo qua HTTP trên Kaggle CPU (cả hai jar trên cùng một máy, k6 2.000 khách / 200 VUs): notebook
[kaggle/script/byteme_flash_sale.ipynb](../kaggle/script/byteme_flash_sale.ipynb), hướng dẫn ở
[kaggle/script/README.md](../kaggle/script/README.md). Phần này cần chạy trên Kaggle để có số.

### 5.2 Tính nhất quán

| Kịch bản | Trước | Sau |
|---|---|---|
| Flash sale: 400 khách, món hot **100 suất** | 26 đơn thành công, **374/400 (93,5%) lỗi deadlock**; bán 26 nhưng kho chỉ giảm 11 → **lost update 15** | **100 đơn**, 300 nhận `409 INSUFFICIENT_STOCK`, 0 lỗi khác; oversell 0, lost update 0 (cả 3 vòng) |
| Flash sale: 200 khách, món hot **10 suất** | bán **13 suất** (oversell **3**) mà DB vẫn báo còn **4** | bán đúng **10**, tồn còn 0, 190 nhận hết hàng |
| Món phụ trong cùng giỏ | lost update 15 | 0 |
| Double-submit: 100 giỏ × 2 request đồng thời | chỉ 12 đơn được tạo, 185 request lỗi deadlock (đơn hợp lệ bị mất) | **đúng 100 đơn**, 100 request thứ hai nhận `400 EMPTY_CART` |
| 100 đơn, mỗi đơn: khách hủy ×2 + nhân viên xác nhận, đồng thời | 262 thao tác "thành công" trên 100 đơn (đơn bị ghi đè trạng thái); 34 đơn CANCELLED nhưng chỉ hoàn **15** suất | **đúng 100** thao tác thành công (1/đơn), 200 nhận `409 INVALID_ORDER_TRANSITION`; 89 đơn CANCELLED = **89** suất được hoàn |

### 5.3 Hiệu năng (trung vị 3 vòng của bản sau)

| Kịch bản | Chỉ số | Trước | Sau (gọi thẳng) | Sau (qua `CheckoutQueue`, 8 worker) |
|---|---|---|---|---|
| Flash sale, 100 suất / 400 khách | Đơn bán được | 26 / 100 | 100 / 100 | 100 / 100 |
| | Thông lượng (request/s) | 68,1 | 120,5 | **178,2** |
| | p50 / p95 / p99 (ms) | 534 / 3.168 / 4.256 | 298 / 1.352 / 1.398 | **169 / 975 / 1.022** |
| Hot-row, kho dư, 400 khách | Đơn thành công | 25 / 400 | 400 / 400 | 400 / 400 |
| | **Đơn thành công / giây** | **10,3** | **59,1** (×5,7) | 60,5 |
| | p50 / p95 (ms) | 179 / 1.215 * | 1.031 / 1.206 | 962 / 1.402 |

\* Bản trước có độ trễ thấp ở hot-row vì 94% request **thất bại nhanh** do deadlock (request/s tổng 164 nhưng chỉ 10,3 đơn
thành công/giây). So sánh có ý nghĩa là số đơn thành công/giây.

### 5.4 Giải thích kết quả

- **Oversell và lost update về 0** vì phép kiểm tra "còn đủ hàng" và phép trừ là **một** câu lệnh trong MySQL: InnoDB khóa
  hàng khi UPDATE, transaction sau đọc giá trị đã trừ của transaction trước.
- **Deadlock về 0** vì transaction lấy khóa X trên `foods` ngay từ đầu (UPDATE trước INSERT `order_items`) và luôn theo
  id tăng dần. Bản cũ lấy S (do FK) rồi mới xin X nên hai transaction chặn nhau và InnoDB phải hủy một bên.
- **Đơn thành công/giây tăng ×5,7** chủ yếu vì không còn transaction bị hủy giữa chừng; mỗi transaction cũng ngắn hơn
  (1 SELECT cho cả giỏ thay vì mỗi món 1 SELECT, dọn giỏ 1 câu DELETE).
- **Hàng đợi checkout** giảm p95 flash sale ~28% và tăng thông lượng ~48% so với gọi thẳng: chỉ 8 transaction cùng tranh
  hàng hot thay vì 64, nên InnoDB không phải quản lý hàng chục transaction chờ khóa, và request "hết hàng" được trả lời
  nhanh. Với hot-row (mọi đơn đều thành công) thông lượng gần như không đổi: giới hạn là thời gian giữ khóa hàng hot
  của mỗi transaction (cập nhật kho → insert đơn → commit), chỉ một transaction giữ được tại một thời điểm.

### 5.5 Giới hạn còn lại

- Một món cực hot vẫn bị tuần tự hóa trên một hàng `foods` (~60 đơn/giây trên máy đo). Nếu cần cao hơn: worker gom nhiều
  lệnh vào một transaction (một lần commit cho nhiều đơn), hoặc chia tồn kho món hot thành nhiều hàng.
- `CheckoutQueue` nằm trong JVM: chỉ giới hạn tải trong một instance và mất lệnh đang chờ nếu server tắt (client nhận
  lỗi, không có đơn "nửa vời" vì lệnh chưa chạy thì không tạo gì). Chạy nhiều instance thì cần hàng đợi ngoài (vd
  RabbitMQ) hoặc giới hạn ở gateway.
- Số liệu trên đo ở tầng service (không qua HTTP/JWT). Số HTTP cần chạy notebook Kaggle.
