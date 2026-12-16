# ByteMe

## Phân tầng theo nhiệm vụ (Package-by-Layer)

Mã nguồn được tổ chức theo nhiệm vụ của từng tầng kỹ thuật; các quy tắc phân tầng được `src/test/java/org/example/ArchitectureTest.java` (ArchUnit) kiểm tra tự động.
| Tầng | Package | Trách nhiệm | Được phép phụ thuộc |
| --- | --- | --- | --- |
| Bảo mật | `config.SecurityConfiguration`, `platform.security` | Xác thực JWT, phân quyền endpoint theo vai trò, giới hạn đăng nhập (`LoginIpFilter`/`LoginRateLimiter`), Bulkhead cho đăng nhập (`LoginBulkhead`), Circuit Breaker khi đọc tài khoản (`CircuitBreakingLoginLookup`) | Spring Security, Resilience4j |
| API / Web | `controller`, `dto` | Tiếp nhận và điều hướng HTTP/JSON request, `@Valid` kiểm tra dữ liệu đầu vào, bóc tách `CurrentUser` | Service, DTO, entity enum, `shared.api`, Spring Web |
| Nghiệp vụ | `service` | Quy tắc nghiệp vụ, ranh giới transaction (`@Transactional`), ném lỗi nghiệp vụ (`BusinessException` ở Food/Cart/Order; `AuthFailure`, `DuplicateAccountException`, `AccountPersistenceException` ở Auth) | Repository, Entity, DTO, các Service khác. **Không** import Spring Web/HTTP, Servlet, Spring Data, JDBC, JPA, Hibernate |
| Truy cập dữ liệu | `repository`, `entity` | Spring Data JPA (CRUD, custom query, `CartRepository.saveChanges`), ánh xạ thực thể CSDL | JPA/Hibernate, MySQL |
| Dùng chung | `common`, `shared.api` | `BusinessException`, `CurrentUser`, `ApiError`, `GlobalErrors`; `AuthenticatedUser`, `Role` | — |

Lỗi nghiệp vụ: service của Food/Cart/Order ném `BusinessException(type, code, message)`; `GlobalErrors` đổi `INVALID/FORBIDDEN/NOT_FOUND/CONFLICT/UNAVAILABLE` thành 400/403/404/409/503 với body `{status, code, message, path, fieldErrors}` (503 dùng cho `CHECKOUT_BUSY`). Auth giữ handler riêng `AuthErrors` cho `AuthFailure`, `DuplicateAccountException`, giới hạn đăng nhập (`429 LOGIN_RATE_LIMITED`), Bulkhead đầy (`503 LOGIN_BUSY`) và Circuit Breaker mở hoặc mất kết nối DB (`503 LOGIN_UNAVAILABLE`).

## Sơ đồ kiến trúc

```mermaid
flowchart TB
    Client["Ứng dụng khách / API Tester / k6"]
    Docs["/openapi.yaml + Swagger UI"]
    Client -->|"HTTP / JSON"| Security
    Docs -.-> Client

    Security["Spring Security filter chain<br/>JWT RS256 + phân quyền theo vai trò<br/>LoginIpFilter (giới hạn theo IP và theo instance) cho /api/auth/token"]

    subgraph App["Ứng dụng Spring Boot — Kiến trúc phân tầng (Package-by-Layer)"]
        direction TB
        subgraph Controllers["Tầng API / Web: org.example.controller"]
            AuthAPI["AuthController"]
            FoodAPI["FoodController"]
            CartAPI["CartController"]
            OrderAPI["OrderController"]
        end

        subgraph Services["Tầng Nghiệp vụ: org.example.service"]
            AuthCore["RegisterService / LoginService / AuthValidation"]
            FoodCache["CachedFoodService (FoodCatalog)<br/>Decorator + cache Caffeine"]
            FoodCore["FoodService"]
            CartCore["CartService"]
            Queue["CheckoutQueue<br/>Command + Producer–Consumer"]
            OrderCore["OrderService"]
            OrderRules["service.order: OrderState (State),<br/>OrderTypePolicy (Strategy), OrderFactory"]
        end

        subgraph Repositories["Tầng Dữ liệu: org.example.repository"]
            AuthRepo["AccountRepository / MySqlAccountRepository / UserRepository"]
            FoodRepo["FoodRepository / CategoryRepository"]
            CartRepo["CartRepository"]
            OrderRepo["OrderRepository"]
        end

        subgraph Entities["Tầng Thực thể & DTO: org.example.entity / org.example.dto"]
            EntityModel["User, Food, Category, Cart, CartItem, Order, OrderItem, OrderStatus..."]
            DtoModel["FoodDto, CartDto, OrderDto, LoginRequest, RegisterRequest..."]
        end

        Platform["platform: BCryptPasswordHasher, LocalRsaTokenIssuer, LoginRateLimiter,<br/>LoginBulkhead, CircuitBreakingLoginLookup"]
        Common["common: BusinessException, GlobalErrors, CurrentUser"]

        Controllers --> Services
        Services --> Repositories
        Services --> DtoModel
        Repositories --> EntityModel
        AuthAPI -->|"login qua Bulkhead"| Platform
        AuthCore -.->|"PasswordHasher / TokenIssuer / LoginAccountLookup"| Platform
        FoodAPI --> FoodCache
        FoodCache -->|"cache miss"| FoodCore
        FoodCore -.->|"FoodUpdatedEvent → xóa cache sau commit"| FoodCache
        CartCore -->|"getAvailableFood, findByIds"| FoodCore
        OrderAPI -->|"POST /api/orders"| Queue
        Queue -->|"worker gọi create"| OrderCore
        OrderCore --> OrderRules
        OrderCore -->|"lockItemsForCheckout, clearCart"| CartCore
        OrderCore -->|"reserveAll, releaseAll"| FoodCore
    end

    Security --> Controllers

    DB[("MySQL 8.4: users, categories, foods, carts, cart_items, orders, order_items")]
    Repositories --> DB
```

Mũi tên giữa các service là lời gọi Java trực tiếp. Các method được gọi đều là `@Transactional` với propagation mặc định (`REQUIRED`), nên khi `OrderService` gọi `CartService`/`FoodService` thì tất cả tham gia **cùng một transaction**: commit cùng nhau hoặc rollback cùng nhau.

Quy tắc ranh giới phân tầng:

- `CartItem` chỉ lưu `foodId`; Cart lấy thông tin món để hiển thị qua `FoodService.findByIds` và kiểm tra món còn bán qua `FoodService.getAvailableFood`.
- `OrderItem` chỉ lưu `foodId` cùng snapshot `foodName`/`unitPrice`; Order không phụ thuộc entity `Food`.
- Controller chỉ gọi qua Service; không bao giờ gọi trực tiếp Repository. Service không phụ thuộc Controller. Riêng đăng nhập: `AuthController` gọi `LoginBulkhead` (platform), lớp này chạy `LoginService` trong pool giới hạn.

## Sequence UC13 — Tạo đơn hàng

```mermaid
sequenceDiagram
    autonumber
    actor Customer as Khách hàng
    participant Sec as Security filter (JWT)
    participant API as OrderController
    participant Queue as CheckoutQueue
    participant Order as OrderService
    participant Cart as CartService
    participant Food as FoodService
    participant Repo as OrderRepository
    participant DB as MySQL

    Customer->>Sec: POST /api/orders + Bearer JWT
    Sec->>Sec: Kiểm tra chữ ký, hạn, issuer/audience và role CUSTOMER
    alt Token thiếu/sai/hết hạn
        Sec-->>Customer: 401 UNAUTHENTICATED
    else Không phải CUSTOMER
        Sec-->>Customer: 403 FORBIDDEN
    else Hợp lệ
        Sec->>API: AuthenticatedUser(userId, role)
        API->>API: @Valid: orderType, paymentMethod bắt buộc, độ dài trường (sai: 400 VALIDATION_ERROR)
        API->>API: CurrentUser.id(user) — subject phải là ID số (nếu không: 403)
        API->>Queue: CheckoutQueue.submit(customerId, request) — Command vào hàng đợi có giới hạn
        alt Hàng đợi đầy / chờ quá wait-timeout trước khi được nhận
            Queue-->>Customer: 503 CHECKOUT_BUSY (lệnh bị hủy, chắc chắn không tạo đơn)
        end
        Queue->>Order: worker (consumer) gọi create(customerId, request) — @Transactional bắt đầu
        Order->>Order: OrderTypePolicy (Strategy DINE_IN/DELIVERY): số bàn/thông tin giao hàng, phương thức thanh toán
        alt Dữ liệu không hợp lệ
            Order-->>Customer: 400 VALIDATION_ERROR (chưa có truy vấn DB nào)
        else Hợp lệ
            Order->>Cart: lockItemsForCheckout(customerId)
            Cart->>DB: SELECT carts JOIN cart_items WHERE user_id = ? FOR UPDATE
            Cart-->>Order: foodId → quantity theo thứ tự dòng giỏ (rỗng nếu chưa có giỏ)
            alt Chưa có giỏ hoặc giỏ rỗng (kể cả request thứ hai của một double-submit)
                Order-->>Customer: 400 EMPTY_CART (rollback)
            else Có món
                Order->>Food: reserveAll(cart)
                Food->>DB: SELECT foods WHERE id IN (...) — snapshot tên/giá, kiểm tra tồn tại/đang bán
                alt Không có món / ngừng bán
                    Food-->>Customer: 404 FOOD_NOT_FOUND / 409 FOOD_UNAVAILABLE (chưa khóa hàng nào)
                end
                loop Mỗi món theo id tăng dần (thứ tự khóa cố định)
                    Food->>DB: UPDATE foods SET stock = stock - ? WHERE id = ? AND status = 'ACTIVE' AND stock >= ?
                    alt 0 dòng bị ảnh hưởng
                        Food-->>Customer: 409 INSUFFICIENT_STOCK (rollback toàn bộ)
                    end
                end
                Order->>Order: OrderFactory.fromCart(...) — Order PENDING + OrderItem snapshot
                Order->>Repo: save(order)
                Repo->>DB: INSERT orders, order_items
                Order->>Cart: clearCart(customerId)
                Cart->>DB: DELETE cart_items WHERE cart_id IN (giỏ của khách)
                Order->>DB: COMMIT
                Order-->>API: OrderDto (items, totalAmount)
                API-->>Customer: 201 Created + Location /api/orders/{id}
            end
        end
    end
```

Giá và tổng tiền do server tính từ dữ liệu món đọc trong transaction; client không gửi danh sách món, giá hay `userId`. Tổng tiền không lưu trên `orders` mà tính từ `order_items` (`OrderDto.totalAmount` = tổng `unitPrice × quantity`). Mọi lỗi trong transaction, kể cả lỗi hệ thống (500), đều rollback trước khi trả về.

Giỏ được tạo ở lần thêm món đầu tiên (`addToCart`). `GET /api/cart` khi chưa có giỏ trả `200` với `id: null`, `items: []` và không ghi gì vào database. Sửa/xóa dòng giỏ khi chưa có giỏ trả `404 CART_ITEM_NOT_FOUND`.

### Phase 2: luồng đặt đơn nhất quán khi tải đỉnh

Các hạn chế ghi nhận ở phase 1 và cách phase 2 xử lý (số đo trước/sau: [docs/order-flow-phase2.md](order-flow-phase2.md)):

| Hạn chế phase 1 | Phase 2 |
| --- | --- |
| Bán vượt kho / lost update: đọc tồn kho trong Java rồi ghi `stock - quantity` | Một câu `UPDATE foods SET stock_quantity = stock_quantity - ? WHERE id = ? AND status = 'ACTIVE' AND stock_quantity >= ?`; 0 dòng → `409 INSUFFICIENT_STOCK` |
| Deadlock khi nhiều checkout cùng món (khóa S do FK `order_items` rồi nâng lên X) | `UPDATE foods` chạy trước khi insert `order_items`, theo id tăng dần: transaction giữ X ngay từ đầu, không còn nâng khóa |
| Hai checkout cùng một giỏ tạo hai đơn | Giỏ bị khóa `SELECT ... FOR UPDATE`; request sau nhận `400 EMPTY_CART` |
| Hủy/xác nhận đồng thời: hoàn kho hai lần hoặc ghi đè trạng thái | Đơn bị khóa `SELECT ... FOR UPDATE` khi đổi trạng thái; hoàn kho bằng `UPDATE ... + ?` |
| Admin sửa món ghi đè tồn kho | `@DynamicUpdate` trên `Food`: chỉ ghi cột thật sự đổi |
| Thêm món trong lúc checkout bị dọn mất | Mọi thao tác sửa giỏ cũng khóa giỏ, nên chạy trước hoặc sau checkout |
| Tải đỉnh: mọi thread Tomcat cùng mở transaction checkout | `CheckoutQueue` (Command + Producer–Consumer): tối đa `orders.checkout-queue.workers` transaction song song, hàng đợi có giới hạn, đầy thì `503 CHECKOUT_BUSY` |

Thứ tự khóa của mọi transaction ghi: `carts` → `foods` (id tăng dần) → insert `orders`/`order_items`; đổi trạng thái: `orders` → `foods` (id tăng dần). Không có chu trình nên không deadlock giữa các luồng này.

Ràng buộc UNIQUE vẫn còn: hai lần thêm món đầu tiên đồng thời cùng tạo giỏ thì request vi phạm `carts.user_id` nhận `409 CONFLICT`.

### Phase 2: đọc thực đơn và đăng nhập

| Vấn đề | Phase 2 |
| --- | --- |
| Mỗi lượt xem thực đơn đều truy vấn MySQL | `CachedFoodService` (Decorator của `FoodCatalog`) cache Caffeine cho danh sách, chi tiết và tìm kiếm món; TTL `food.cache.ttl-seconds` (30 giây), tối đa `food.cache.max-entries` (1000). Ghi món/tồn kho phát `FoodUpdatedEvent`, cache bị xóa sau commit |
| Client tải lại thực đơn không đổi | `GET /api/foods`, `/api/foods/{id}`, `/api/foods/search` trả `ETag` (SHA-256 của nội dung) và `Cache-Control: public, max-age=30`; `If-None-Match` khớp thì trả `304` không body |
| Danh sách món trả toàn bộ | `page`/`size` tùy chọn (mặc định size 20, tối đa 100); không gửi cả hai thì vẫn trả đủ danh sách |
| Tìm kiếm `LIKE '%kw%'` quét bảng | FULLTEXT ngram cho từ khóa từ 2 ký tự; 1 ký tự vẫn dùng `LIKE` |
| Nhiều lượt đăng nhập cùng băm BCrypt làm nghẽn CPU | `LoginBulkhead`: `auth.login.bulkhead.threads` (2) luồng + hàng chờ `queue-capacity` (4); đầy thì `503 LOGIN_BUSY` (Retry-After 1) |
| MySQL dừng làm đăng nhập treo tới timeout | `CircuitBreakingLoginLookup`: 3 lần lỗi kết nối DB liên tiếp thì mở mạch `auth.login.breaker.open-seconds` (10 giây), trả ngay `503 LOGIN_UNAVAILABLE`; hết thời gian thử lại 1 lượt |
| Đăng nhập dồn vào một instance | Thêm giới hạn theo instance (`auth.login.instance-limit` lượt / `instance-window-seconds`), vượt trả `429 LOGIN_RATE_LIMITED` |

## Sequence hủy đơn (UC15, UC17)

```mermaid
sequenceDiagram
    autonumber
    actor User as Khách / Nhân viên
    participant API as OrderController
    participant Order as OrderService
    participant Food as FoodService
    participant DB as MySQL

    User->>API: DELETE /api/orders/{id} (CUSTOMER) hoặc PUT status CANCELLED (EMPLOYEE)
    API->>Order: cancel(customerId, id) / updateStatus(employeeId, id, CANCELLED)
    Order->>DB: SELECT orders WHERE id = ? FOR UPDATE
    Order->>Order: Kiểm tra tồn tại (404), chủ đơn với khách (403); OrderState quyết định bước chuyển hợp lệ (409)
    Order->>Food: releaseAll(foodId → quantity)
    loop Mỗi món theo id tăng dần
        Food->>DB: UPDATE foods SET stock_quantity = stock_quantity + ? WHERE id = ?
    end
    Order->>DB: COMMIT (UPDATE orders status = CANCELLED, cancelled_at, updated_at)
    Order-->>User: 200 + đơn sau khi hủy (giữ đơn và chi tiết làm lịch sử)
```

`CANCELLED` là trạng thái cuối nên hủy lần hai nhận `409 INVALID_ORDER_TRANSITION` và không hoàn kho lại. Vì đơn bị khóa khi đổi trạng thái, điều này đúng cả khi hai yêu cầu hủy chạy **đồng thời**. Hoàn kho áp dụng cả cho món đã ngừng bán.

## Trạng thái theo hình thức phục vụ

```mermaid
flowchart LR
    P["PENDING"] -->|"POST /confirm"| C["CONFIRMED"] --> R["PROCESSING"]
    R -->|"DINE_IN"| Done["COMPLETED"]
    R -->|"DELIVERY"| S["SHIPPING"] --> Done
    P -->|"Khách hoặc nhân viên hủy"| X["CANCELLED"]
    C -->|"Nhân viên hủy"| X
    R -->|"Nhân viên hủy"| X
```

| Trạng thái hiện tại | Nhân viên được chuyển sang | Khách được chuyển sang |
| --- | --- | --- |
| PENDING | CONFIRMED, CANCELLED | CANCELLED |
| CONFIRMED | PROCESSING, CANCELLED | — |
| PROCESSING | CANCELLED; DINE_IN → COMPLETED; DELIVERY → SHIPPING | — |
| SHIPPING | COMPLETED | — |
| COMPLETED, CANCELLED | — | — |

Bảng này được cài bằng **State pattern** (`service/order/OrderState`: mỗi trạng thái một lớp, tự biết chuyển sang đâu và ghi metadata gì khi được vào). Bước sau `PROCESSING` khác nhau theo loại đơn nên State hỏi **Strategy** `OrderTypePolicy` (`DineInPolicy` → COMPLETED, `DeliveryPolicy` → SHIPPING); cùng Strategy đó kiểm tra trường bắt buộc và phương thức thanh toán khi tạo đơn.

Xác nhận lưu `confirmed_by`/`confirmed_at`; hủy lưu `cancelled_at`, giữ thông tin xác nhận nếu có; hoàn thành lưu `completed_at`. Thời gian do `OrderService` gán theo UTC (độ chính xác micro giây); thứ tự các mốc do service bảo đảm, schema không có CHECK. CASH chỉ cho DINE_IN, COD chỉ cho DELIVERY, BANK_TRANSFER cho cả hai. `tableNumber` là nhãn bàn lưu trong đơn; giai đoạn này chưa có đặt bàn hay quản lý bàn.
