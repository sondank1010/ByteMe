# ByteMe — Hệ thống Đặt đồ ăn (Restaurant Ordering Backend)

- **Nhóm Phase 2: Nhóm 3, Ca 3 - INT3105_5**

| Sinh viên | MSV | Vai trò |
| --- | --- | --- |
| Cao Vũ Nhật Triều | 23021740 | Cải tiến cho Đặt mua món ăn (Order, Checkout) |
| Đặng Hoàng Sơn | 23021680 | Kiến trúc, giám sát chung và Kiểm thử tải Kaggle |
| Trần Trung Hậu | 23020061 | Cải tiến Hiệu năng đọc (menu, tìm kiếm, cache) |
| Phan Bá Thọ | 23020163 | Cải tiến Đăng nhập và xử lý sự cố hệ thống |

## 0. Tổng Quan

- Backend REST API đặt món cho nhà hàng phục vụ một cơ sở duy nhất, hỗ trợ ăn tại chỗ (`DINE_IN`) và giao hàng tận nơi (`DELIVERY`).

- **Ngôn ngữ & Nền tảng:** Java 21, Spring Boot 3.5.16, MySQL 8.4, Spring Data JPA, Spring Security (JWT RS256).
- **Tài liệu API:**
  - Swagger UI: http://localhost:8080/swagger-ui/index.html
  - Đặc tả OpenAPI 3.0: http://localhost:8080/openapi.yaml
- **Tài liệu thiết kế chi tiết:** Xem thư mục [docs/](docs/).

- **Vấn đề đặt ra sau Phase 1:** Phase 1 có được 1 ứng dụng đặt món cho một nhà hàng, chạy đúng chức năng với 18 use case khi số người dùng vừa phải, mà chưa tính đến tải lớn và sự cố (khi loading Test, các vấn đề về chính xác dữ liệu và chịu tải, deadlock xuất hiện). Phase 2 không thêm use case và giải quyết 3 bài toán chính gồm: chịu tải, giữ dữ liệu đúng, và vẫn chạy được khi có sự cố.

---

## 1. Tính năng chính

- **Xác thực & Phân quyền (RBAC):** Đăng ký tài khoản, đăng nhập cấp token JWT bất đối xứng (RS256), in-memory rate limiting tại Filter chống brute-force. Ba vai trò độc lập:
  - `CUSTOMER`: Duyệt thực đơn, quản lý giỏ hàng, đặt đơn, xem và hủy đơn của mình (khi ở `PENDING`).
  - `EMPLOYEE`: Tra cứu danh sách đơn cần xử lý, xác nhận đơn và cập nhật tiến độ (`CONFIRMED`, `PROCESSING`, `SHIPPING`, `COMPLETED`, `CANCELLED`).
  - `ADMIN`: Quản trị thực đơn (thêm, cập nhật giá/tồn kho, ngừng kinh doanh món ăn).
- **Thực đơn & Giỏ hàng:** Xem danh sách món ăn, lọc theo danh mục, tìm kiếm theo từ khóa; giỏ hàng lưu theo từng tài khoản khách hàng.
- **Tạo đơn hàng (Checkout):** Trừ tồn kho và làm rỗng giỏ hàng đồng bộ trong **một database transaction duy nhất**. Lưu snapshot cố định tên và đơn giá món ăn tại thời điểm mua.
- **Vòng đời đơn hàng:** Tự động hoàn lại tồn kho khi đơn chuyển sang `CANCELLED` (áp dụng cả khi khách hủy hoặc nhân viên hủy).

---

## 2. Kiến trúc & Cấu trúc mã nguồn

Mã nguồn được tổ chức theo **kiến trúc phân tầng kỹ thuật (Package-by-Layer)** với ranh giới trách nhiệm rõ ràng (API → Nghiệp vụ → Truy cập dữ liệu):

- [**`controller`**](file:///src/main/java/org/example/controller): Tiếp nhận HTTP/JSON, kiểm tra ràng buộc đầu vào (`@Valid`), bóc tách `CurrentUser`.
- [**`service`**](file:///src/main/java/org/example/service): Xử lý quy tắc nghiệp vụ, quản lý giao dịch (`@Transactional`). Tầng nghiệp vụ **độc lập hoàn toàn với web framework và thư viện DB** (được kiểm tra tự động bởi ArchUnit).
- [**`repository`**](file:///src/main/java/org/example/repository): Truy cập dữ liệu thông qua Spring Data JPA.
- [**`entity`**](file:///src/main/java/org/example/entity): Các JPA entity (`User`, `Food`, `Cart`, `Order`...) và enums nghiệp vụ (`OrderStatus`, `OrderType`, `PaymentMethod`).
- [**`dto`**](file:///src/main/java/org/example/dto): Request / Response DTOs.
- [**`config`** & **`platform`**](file:///src/main/java/org/example/platform): Cấu hình Spring Security, JWT RS256, BCrypt, bộ lọc IP rate limiter.
- [**`common`** & **`shared`**](file:///src/main/java/org/example/common): Xử lý ngoại lệ tập trung (`GlobalErrors`, `BusinessException`), tiện ích xác thực người dùng.

```text
src/main/java/org/example/
├── controller/       # AuthController, FoodController, CartController, OrderController
├── service/          # RegisterService, LoginService, FoodService, CartService, OrderService
├── repository/       # AccountRepository, FoodRepository, CartRepository, OrderRepository
├── entity/           # User, Food, Category, Cart, CartItem, Order, OrderItem, enums
├── dto/              # Request / Response DTOs
├── config/           # SecurityConfiguration
├── platform/         # BCryptPasswordHasher, LocalRsaTokenIssuer, LoginIpFilter...
├── common/           # BusinessException, GlobalErrors, CurrentUser, ApiError
└── shared/api/       # AuthenticatedUser, Role
```

---

## 3. Cài đặt và khởi chạy

### Yêu cầu môi trường
- Java 21 trở lên
- Docker & Docker Compose
- Python 3 (thư viện `cryptography==50.0.2` để sinh cặp khóa RSA cho JWT)

### Bước 1: Chuẩn bị cặp khóa RSA cho JWT
```sh
python3 -m venv .venv

# Linux / macOS:
.venv/bin/pip install cryptography==50.0.2
.venv/bin/python scripts/generate-keys.py

# Windows (PowerShell):
.\.venv\Scripts\pip install cryptography==50.0.2
.\.venv\Scripts\python scripts/generate-keys.py
```

Khi chạy bằng Compose, chuẩn bị bản sao khóa để mount vào container.

```sh
python scripts/prepare-docker-keys.py
```

Trên Docker Engine chạy trực tiếp trên Linux, cấp quyền đọc bản sao cho UID `10001` của backend sau mỗi lần chuẩn bị khóa.

```sh
setfacl -m u:10001:--x .local/docker-keys
setfacl -m u:10001:r-- .local/docker-keys/private.pem .local/docker-keys/public.pem
```

### Bước 2: Khởi chạy hệ thống

#### Cách 1: Sử dụng Docker Compose (Khuyên dùng)
```sh
# Khởi chạy MySQL và Backend (Hoặc nhấn thủ công trên Docker Desktop)
docker compose up --build -d

# Nạp dữ liệu mẫu vào MySQL (chạy một lần)
docker compose exec mysql sh -c 'mysql -u"$MYSQL_USER" -p"$MYSQL_PASSWORD" "$MYSQL_DATABASE" < /opt/byteme/seed.sql'
```

- Mở http://localhost:8080/swagger-ui/index.html và có thể thực hiện mẫu:
  - Login an.customer@byteme.example / ByteMeDemo!2026 → Authorize.
  - Xem món → xem giỏ → POST /api/orders (DELIVERY).


#### Cách 2: Chạy trực tiếp trên máy host (Local JVM)
1. Chạy riêng container MySQL:
   ```sh
   docker compose up mysql -d
   ```
2. Khởi chạy backend qua Maven Wrapper:
   - **Linux / macOS**:
     ```sh
     DB_URL=jdbc:mysql://localhost:3306/starter DB_USERNAME=starter DB_PASSWORD=local-development-only ./mvnw spring-boot:run
     ```
   - **Windows (PowerShell)**:
     ```powershell
     $env:DB_URL="jdbc:mysql://localhost:3306/starter"; $env:DB_USERNAME="starter"; $env:DB_PASSWORD="local-development-only"; .\mvnw.cmd spring-boot:run
     ```

#### Cách 3: Chạy image từ GitHub Container Registry

Mỗi lần push lên `master`, kể cả sau khi merge pull request, [GitHub Actions](.github/workflows/ci.yml) chạy toàn bộ test Maven, đóng gói `target/application.jar`, rồi build và đẩy image `ghcr.io/sondank1010/byteme` với tag `latest` và SHA đầy đủ của commit.

Sau khi workflow publish image thành công và đã chuẩn bị khóa JWT ở bước 1, chạy lệnh sau để tải backend và khởi động cùng MySQL. Với package riêng tư, đăng nhập trước bằng `docker login ghcr.io -u <github-user>` và nhập personal access token (classic) có quyền `read:packages`. [Tài liệu GHCR](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry#authenticating-to-the-container-registry)

Đặt `BYTEME_IMAGE` trong `.env` với tag `latest` hoặc SHA của commit.

```dotenv
BYTEME_IMAGE=ghcr.io/sondank1010/byteme:latest
```

```sh
docker compose up --no-build --pull always -d
```

Khi quay lại build local theo cách 1, xóa dòng `BYTEME_IMAGE` để image local dùng tag `byteme:local`.

#### Cấu hình đăng nhập

`AUTH_BCRYPT_COST` mặc định là `10` và nhận giá trị từ `10` đến `16`. Để thử cost `11`, đặt `AUTH_BCRYPT_COST=11` trong `.env` rồi chạy `docker compose up -d`. Cost mới áp dụng cho mật khẩu tạo sau khi đổi. Tài khoản cũ vẫn đăng nhập được bằng hash đã lưu.

`POST /api/auth/token` dùng pool riêng với `AUTH_LOGIN_BULKHEAD_THREADS=2` và `AUTH_LOGIN_BULKHEAD_QUEUE_CAPACITY=4` mặc định trên mỗi backend. Đặt hàng đợi bằng `0` để từ chối ngay khi mọi worker bận. Khi hết chỗ, API trả `503 LOGIN_BUSY` kèm `Retry-After: 1`.

Circuit Breaker mở mạch sau 3 lỗi kết nối hoặc timeout DB liên tiếp khi tra tài khoản. Khi mạch mở, login trả `503 LOGIN_UNAVAILABLE` ngay. Sau `AUTH_LOGIN_BREAKER_OPEN_SECONDS` (mặc định `10`), một lượt tra thử quyết định có đóng mạch lại hay không.

Mỗi backend còn giới hạn tổng số yêu cầu login theo `AUTH_LOGIN_INSTANCE_LIMIT` (mặc định `20`) trong mỗi cửa sổ `AUTH_LOGIN_INSTANCE_WINDOW_SECONDS` (mặc định `1` giây). API kiểm tra quota IP rồi quota tổng trước khi đọc JSON, sau đó kiểm tra quota email khi dữ liệu hợp lệ. Vượt quota trả `429 LOGIN_RATE_LIMITED` ngay kèm `Retry-After`.

#### Cách 4: Chạy hai backend qua Nginx

Sau khi chuẩn bị khóa JWT, dùng Docker Compose v2 có hỗ trợ `!reset`:

```sh
export SERVER_PORT=18080 DB_PORT=13306
docker compose -p byteme-scale -f compose.yaml -f compose.scale.yaml up --build -d
```

Mở `http://127.0.0.1:18080/swagger-ui/index.html` hoặc đợi `/actuator/health` trả `UP`. Nginx là cổng HTTP duy nhất được publish. Hai backend dùng chung MySQL và cặp khóa JWT. Mỗi backend có bộ đếm login riêng.

```sh
python3 scripts/test-backend-failover.py --project byteme-scale --port 18080
docker compose -p byteme-scale -f compose.yaml -f compose.scale.yaml down
```

Xem [quyết định kiến trúc Người 4](docs/phase2/adr-04-auth-and-availability.md) và [kết quả kiểm tra trước/sau](docs/phase2/role4-results.md).

### Bước 3: Tài khoản thử nghiệm (Seed Accounts)
Sau khi nạp `seed.sql`, hệ thống có sẵn các tài khoản với mật khẩu chung là **`ByteMeDemo!2026`**:
- **ADMIN:** `admin@byteme.example` (thêm, sửa, ngừng kinh doanh món)
- **EMPLOYEE:** `huong.employee@byteme.example` hoặc `nam.employee@byteme.example` (tiếp nhận & xử lý đơn)
- **CUSTOMER:** `an.customer@byteme.example`, `binh.customer@byteme.example` (đặt món, quản lý giỏ hàng)

Sinh nhanh token JWT fixture để kiểm tra phân quyền:
```sh
bash scripts/issue-local-tokens.sh
```

---

## 4. Danh sách API (18 Use Cases)

| UC | Method | Endpoint | Quyền hạn | Mô tả tóm tắt |
| :--- | :--- | :--- | :--- | :--- |
| **UC01** | POST | `/api/auth/register` | Public | Đăng ký tài khoản khách hàng |
| **UC02** | POST | `/api/auth/token` | Public | Đăng nhập và nhận accessToken JWT |
| **UC03** | GET | `/api/foods?categoryId=` | Public | Xem danh sách món ăn đang bán |
| **UC04** | GET | `/api/foods/{id}` | Public | Xem chi tiết thông tin một món ăn |
| **UC05** | GET | `/api/foods/search?q=&categoryId=` | Public | Tìm kiếm món ăn theo từ khóa và danh mục |
| **UC06** | POST | `/api/foods` | ADMIN | Thêm món ăn mới vào thực đơn |
| **UC07** | PUT | `/api/foods/{id}` | ADMIN | Cập nhật thông tin món ăn, giá bán, tồn kho |
| **UC08** | DELETE | `/api/foods/{id}` | ADMIN | Ngừng kinh doanh món ăn (Soft delete) |
| **UC09** | GET | `/api/cart` | CUSTOMER | Xem giỏ hàng hiện tại của khách |
| **UC10** | POST | `/api/cart/items` | CUSTOMER | Thêm món ăn vào giỏ hàng |
| **UC11** | PUT | `/api/cart/items/{cartItemId}` | CUSTOMER | Cập nhật số lượng món trong giỏ |
| **UC12** | DELETE | `/api/cart/items/{cartItemId}` | CUSTOMER | Xóa món khỏi giỏ hàng |
| **UC13** | POST | `/api/orders` | CUSTOMER | Tạo đơn hàng mới từ giỏ hàng hiện tại |
| **UC14** | GET | `/api/orders/{orderId}` | CUSTOMER / EMPLOYEE | Xem chi tiết đơn hàng (khách chỉ xem đơn của mình) |
| **UC15** | DELETE | `/api/orders/{orderId}` | CUSTOMER | Khách hủy đơn hàng của mình (khi ở PENDING) |
| **UC16** | POST | `/api/orders/{orderId}/confirm` | EMPLOYEE | Tiếp nhận và xác nhận đơn hàng |
| **UC17** | PUT | `/api/orders/{orderId}/status` | EMPLOYEE | Cập nhật trạng thái đơn (chế biến, giao hàng, hoàn thành, hủy) |
| **UC18** | GET | `/api/orders?status=&orderType=&page=&size=` | EMPLOYEE | Tra cứu danh sách đơn hàng cần xử lý có phân trang |

---

## 5. Quy trình Đặt hàng & Vòng đời đơn

### Tạo đơn hàng (`POST /api/orders`)
Client không gửi danh sách món hay đơn giá; hệ thống tự đọc từ giỏ hàng hiện tại và tính toán tổng tiền.

- **Đơn ăn tại chỗ (`DINE_IN`):**
  ```json
  {
    "orderType": "DINE_IN",
    "tableNumber": "B05",
    "paymentMethod": "CASH",
    "note": "Ít cay"
  }
  ```
  *Phương thức thanh toán:* `CASH` hoặc `BANK_TRANSFER`.

- **Đơn giao hàng (`DELIVERY`):**
  ```json
  {
    "orderType": "DELIVERY",
    "recipientName": "Nguyễn Văn A",
    "shippingPhone": "0900000004",
    "shippingAddress": "123 Đường ABC, Phường 1, Quận 1",
    "paymentMethod": "COD"
  }
  ```
  *Phương thức thanh toán:* `COD` hoặc `BANK_TRANSFER`.

### Vòng đời trạng thái đơn hàng
```
[PENDING] ──► [CONFIRMED] ──► [PROCESSING] ──(DINE_IN)──────────► [COMPLETED]
    │              │                │
    │              │                └──(DELIVERY)──► [SHIPPING] ──► [COMPLETED]
    │              │                                     │
    └──────────────┴─────────────────────────────────────┴──────► [CANCELLED]
```
- Khách hàng chỉ được hủy đơn khi ở trạng thái `PENDING`.
- Nhân viên có quyền hủy đơn ở `PENDING`, `CONFIRMED` hoặc `PROCESSING`.
- Khi đơn chuyển sang `CANCELLED`, hệ thống tự động hoàn lại tồn kho trong cùng database transaction.

---

## 6. Kiểm thử

### 6.1. Unit Test và Nghiệp vụ

- **Unit & Architecture Test (không yêu cầu Docker):**
  ```sh
  ./mvnw test -Dtest="!*IntegrationTest,!DatabaseDesignTests"
  ```
  *Kiểm tra nghiệp vụ, bảo mật MockMvc và kiểm tra quy tắc phân tầng bằng ArchUnit ([`ArchitectureTest.java`](file:///src/test/java/org/example/ArchitectureTest.java)).*

- **Toàn bộ Test Suites (yêu cầu Docker daemon cho Testcontainers):**
  ```sh
  ./mvnw test
  ```

- **Kiểm thử kịch bản API tự động (Black-box Test):**
  ```sh
  python -X utf8 scripts/test-endpoints.py
  ```

### 6.2. Kiểm thử tải Kaggle về Nghiệp vụ Order - Checkout

#### Đầu vào Kiểm thử

- Link kiểm thử Kaggle: https://www.kaggle.com/code/phanbth/sondank14120901e0d676 
- Dataset Kaggle gồm 4 file:
  - application-before.jar: bản build của code cũ;
  - application-after.jar: bản build của code hiện tại;
  - schema.sql và seed.sql: tạo bảng và dữ liệu mẫu, dùng chung cho cả hai bản.
- Máy chạy: Kaggle CPU với 4 nhân, 31 GB RAM, không dùng GPU. Cấu hình server 200 thread Tomcat, pool kết nối DB 50.
- Dữ liệu chuẩn bị (được chạy lại trước mỗi lượt đo): Dữ liệu mẫu từ seed.sql, thêm 5.000 món (Cứ 10 món có 1 món tên "pho benchmark …" để phục vụ bài đo tìm kiếm).
  - 2.300 khách hàng: 2.000 khách tham gia đo (id từ 100000); 300 khách chỉ dùng để làm nóng server, không tính vào kết quả.
  - Giỏ hàng có sẵn: mỗi khách đo có món 1 (món nóng) và món 5 (món phụ, kho 1 triệu); khách làm nóng chỉ có món 2.
  - Token JWT được sinh sẵn cho từng khách và một nhân viên, để bài đo không phải gọi API đăng nhập.
- Kịch bản Checkout/Flash: 2.000 khách, mỗi khách gửi 1 request đặt hàng (đơn DELIVERY), k6 chạy 200 request cùng lúc, 2 trường hợp và 3 bản code.

#### Tạo đơn

![Số đơn tạo thành công trong hai kịch bản flash sale và hot-row](docs/readme-images/image.png)

- **Trước:** chỉ 52 đơn flash sale và 50 đơn / 1 triệu suất hot-row.
- **Sau:** flash sale bán đúng 200 suất, 1800 người còn lại hết hàng; Hot-row tạo đủ 2000 đơn. Nguyên nhân quan trọng nhất là cải tiến UPDATE chạy ngay trước INSERT, hết deadlock khi khóa S chuyển thành X.

```java
// FoodService cũ
Food food = findFood(id);                                   // SELECT thường không khóa
if (food.getStockQuantity() < quantity) throw INSUFFICIENT_STOCK;
food.setStockQuantity(food.getStockQuantity() - quantity);  // chỉ đổi bộ nhớ
```

- Code cũ: Hibernate INSERT orders -> order_items trước có khóa ngoại fk_order_items_food → foods(id) đặt khóa S lên dòng món, clearCart() gọi saveAndFlush() -> UPDATE foods SET stock_quantity = …, cần khóa độc quyền (X) trên chính những dòng đó. Các transaction chờ nhau nên bị deadlock.

```java
// FoodRepository
 @Query("""
            update Food f set f.stockQuantity = f.stockQuantity - :quantity
            where f.id = :id and f.status = 'ACTIVE' and f.stockQuantity >= :quantity""")
    int decrementStockIfAvailable(long id, int quantity);

// FoodService.reserveAll():
new TreeMap<>(quantities).forEach((id, quantity) -> {
            if (foodRepository.decrementStockIfAvailable(id, quantity) == 0) throw insufficientStock(foods.get(id));
        });
```

- Code mới:
  - FoodService.decrementStockIfAvailable() (Update và Set stock khi stock >= ?, hệ thống dừng đúng khi hết suất). 
  - OrderService.create() gọi theo thứ tự lockItemsForCheckout() -> reserveAll (chạy UPDATE) -> orders.save (INSERT) -> clearCart(). Transaction lấy khoá X trên món ngay từ đầu, khi INSERT thì kiểm tra khoá ngoại vào dòng nó đang giữ không phải chờ, Transaction khác chỉ xếp hàng ở UPDATE không giữ khoá nào, tránh vòng chờ (deadlock).

#### Thông lượng

![Thông lượng xử lý đơn theo từng cấu hình checkout](docs/readme-images/image-1.png)

- Hot-row (Bán đủ hàng) giảm mạnh: code cũ tổng thông lượng cao hơn nhưng làm được ít việc hơn, chủ yếu thông lượng cao là do phản hồi phần lớn deadlock (Code cũ chỉ tạo được ~ 50 đơn, code hiện tại tạo đủ.)

![Số đơn thành công, lượt hết hàng và lỗi khóa theo từng kịch bản](docs/readme-images/image-3.png)

- Nguyên nhân:
  - Code cũ: 
<Br> FoodService.reserveStock() (findFood(id) -> setStockQuantity(food.getStockQuantity() - quantity);) trừ kho trong Java mà chưa gửi UPDATE xuống DB. 
<br> OrderService.create(): save(order) chạy INSERT order_items -> khoá ngoại tới bảng foods -> MySQL đặt khoá chia sẻ lên dòng món 1 -> transaction chờ nhau, deadlock.

  - Code mới: 
  <br> FoodRepository.decrementStockIfAvailable() trừ kho bằng UPDATE gửi xuống DB ngay.
  <br> OrderService.create() trừ kho (reserveAll() trước) rồi mới INSERT đơn (orders.save).

- Giao dịch giữ khoá món 1 ngay từ đầu, các giao dịch khác chỉ xếp hàng chờ, không còn deadlock và tất cả đơn được tạo. Đổi lại mất thời gian xử lý tất cả đơn nên req/s code mới thấp hơn code cũ.

- Flash sale: Bản cũ chỉ 50 đơn thành công còn lại deadlock. Bản mới đúng 200 suất flash sale bán được thành công. 
  - Code cũ: Nhánh hết hàng trobg FoodService.reserveStock(): if (food.getStockQuantity() < quantity) throw INSUFFICIENT_STOCK; - nhưng nhánh không được chạy tới vì mới bán được 50 suất phần lớn các request đã chết do deadlock.

  - Code mới: FoodRepository có điều kiện stockQuantity >= :quantity trong UPDATE. FoodService.reservedAll() nếu UPDATE trả về 0 dòng thì ném lỗi INSUFFICIENT_STOCK và dừng ngay.


- **Tác dụng của Hàng đợi Producer-Consumer (checkoutQueue)**: Flash sale có hàng đợi nhanh hơn. 
  - Flash Sale: Không Queue, 50 giao dịch chen nhau chờ khoá cho món 1. Có Queue, 8 giao dịch chạy cùng lúc, ít chen lấn nên 1800 request hết hàng được phản hồi nhanh hơn.
  - Hot-row: Có hàng đợi chậm hơn phần nhỏ, vì mọi đơn phải đi lần lượt qua dòng món 1.
  - Code cũ: OrderController.create() gọi thẳng orderService.create(...).
  - Code mới: 
  <br> OrderController gọi checkOutQueue.submit(...), application.yml enable hàng đợi và workers: 8.
  <br> CheckoutQueue: Tạo 8 thread worker -> Đưa request vào hàng đợi (queue.offer(command)) -> command.result.get(...) thread nhận request đứng chờ kết quả -> 1 trong 8 worker lấy request ra theo thứ tự FIFO queue.take() -> OrderService.create() -> result.complete(...) báo kết quả đánh thức thread đang chờ.

#### Kết quả p95

![Độ trễ P95 của các yêu cầu đặt hàng](docs/readme-images/image-5.png)

- Flash Sale. 
  - Code cũ có p95 như nhau cả flash-sale và hot-row (deadlock quyết định). Nguyên nhân deadlock tương tự do INSERT trước UPDATE như trên.

  - Code mới p95 cao hơn do phục vụ thật thay vì phần lớn báo lỗi, tạo ra việc xếp hàng (UPDATE tại FoodRepository.decrementStockIfAvailable() như trên). Hàm OrderService.create() có @Transactional, khoá X được giữ và save(), clearCart() tới khi commit. Khi kho hết, ném Insufficient_Stock và 1800 người đến sau không phải chờ lâu.

- Hot-row: cả 2000 request đều là đơn thật và phải đi lần lượt qua cùng một dòng món nên thời gian p95 cao hơn so với flash-sale 1800 request phản hồi hết hàng.

#### Refactor: tổ chức code đơn hàng nhỏ gọn
- Trạng thái đơn chuyển (OrderState).
- Luật theo loại đơn tại chỗ, giao hàng (OrderTypePolicy).
- Thêm Factory để tạo đơn.


### 6.3. Hiệu năng đọc (menu, tìm kiếm, cache)

#### 6.3.0. Kết quả

- Kaggle 4 CPU, 5000 món, 50 VU, 3 vòng mỗi biến thể, lấy median.
- Ba biến thể: jar before; jar after với cache tắt; jar after với cache bật.
- Nguồn số liệu P95: `read_only_ab_results.csv` trong notebook Kaggle.
- Kịch bản đọc dữ liệu và đăng nhập: Tạo sẵn 2.000 đơn, Đọc: 50 người dùng cùng lúc, 1.000 lượt. Mỗi lượt gọi 4 route (thực đơn; thực đơn phân trang 50 món; tìm kiếm "pho"; danh sách đơn 100 dòng). Đo riêng request đầu tiên khi cache còn trống và 1 request có ETag. Đăng nhập 20 người cùng lúc, 100 lượt để quan sát bulkhead.

![P95 các API đọc trước cải tiến, khi tắt cache và khi bật cache](docs/readme-images/nguoi2-p95.png)
<br>

- **before → cache OFF:** phần giảm nhờ các thay đổi khác ngoài cache (pagination, FULLTEXT, N+1).
- **cache OFF → cache ON:** phần giảm nhờ cache, vì hai lần này chạy cùng một jar.
- Jar after gồm cả các đóng góp cải tiến khác ngoài Hiệu năng Đọc.

#### 6.3.1. Cache cho menu và tìm kiếm (Decorator)

**Vấn đề:** menu gần như không đổi, nhưng mỗi request đều query MySQL.

**Cách làm:** `CachedFoodService` bọc ngoài `FoodService`, cả hai cùng implement `FoodCatalog`. Cache hit thì trả luôn, cache miss thì gọi `FoodService` rồi lưu lại. `FoodService` không phải biết gì về cache.

```java
// service/CachedFoodService.java 47
return lists.get(new ListKey(null, categoryId, paging), k -> delegate.getActiveFoods(categoryId, paging));
```

- Cache Caffeine, tối đa 1000 mục, TTL 30 giây (dòng 40–41).
- Cấu hình trong `application.yml`, dòng 48–54. Tắt bằng `FOOD_CACHE_ENABLED=false`.

**Kết quả:** khi bật cache, P95 của menu giảm thêm 63% (3 707 → 1 355 ms).

#### 6.3.2. Xóa cache đúng lúc (Observer)

**Vấn đề:** cache nhanh nhưng không được trả giá hoặc tồn kho cũ.

**Cách làm:** khi món hoặc tồn kho thay đổi, `FoodService` publish `FoodUpdatedEvent`. `CachedFoodService` nghe event và invalidate cache.

```java
// service/CachedFoodService.java 77–80
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
public void onFoodUpdated(FoodUpdatedEvent event) {
    lists.invalidateAll();
    byId.invalidateAll();
}
```

`AFTER_COMMIT`: chỉ xóa sau khi dữ liệu đã lưu thật. Nếu xóa trước, một request chen vào có thể cache lại bản cũ.

#### 6.3.3. Phân trang (Pagination)

**Vấn đề:** script k6 gọi `?page=0&size=50`, nhưng bản cũ bỏ qua hai tham số này và trả đủ 5000 món.

**Cách làm:** thêm `Paging` (`service/Paging.java`). Không truyền `page` và `size` thì vẫn trả toàn bộ như cũ (backward compatible).

**Kết quả:** tắt cache đã giảm 20% (4 120 → 3 284 ms) vì response nhỏ hơn. Bật cache còn 992 ms.

**Giới hạn:** đang cắt trang in-memory sau khi query, nên giảm kích thước response chứ chưa giảm việc của MySQL.

#### 6.3.4. Tìm kiếm bằng FULLTEXT

**Vấn đề:** `LIKE '%pho%'` có dấu `%` ở đầu nên index thông thường không dùng được.

**Cách làm:** thêm FULLTEXT index với parser ngram (`db/schema.sql`, dòng 60) và query bằng `MATCH ... AGAINST` (`FoodRepository.java`, dòng 29). Từ khóa 1 ký tự vẫn dùng `LIKE`.

```java
// service/FoodService.java, dòng 59
List<Food> found = term.length() >= FULLTEXT_MIN_LENGTH
        ? foodRepository.searchActiveFullText(phrase(term), categoryId)
        : foodRepository.searchActive(escapeLike(term), categoryId);
```

**Kết quả:** tắt cache giảm 31% (3 632 → 2 508 ms), bật cache còn 857 ms. Script k6 tìm lặp lại từ khóa `pho` nên cache hit rất cao; với từ khóa mới, mức giảm sẽ gần cột cache OFF hơn.

#### 6.3.5. Sửa N+1 ở danh sách đơn và ETag.

**Vấn đề:** `items` được lazy load, nên mỗi đơn lại thêm một query lấy món.

**Cách làm:** thêm một dòng vào `entity/Order.java` (dòng 75) để Hibernate gom món của nhiều đơn vào một query `IN (...)`.

```java
@OneToMany(mappedBy = "order", cascade = CascadeType.ALL)
@OrderBy("id")
@BatchSize(size = 100)
```

![Số truy vấn lấy danh sách đơn và kết quả kiểm tra ETag](docs/readme-images/nguoi2-query-etag.png)


**Kết quả:** (test `OrderIntegrationTest.orderListLoadsItemsOfTheWholePageInOneQuery`). P95 giảm 42% ngay khi tắt cache (4 186 → 2 417 ms).

### 6.4. Kiểm thử tải đăng nhập và khả năng phục vụ khi có sự cố

[Notebook Kaggle](https://www.kaggle.com/code/phanbth/sondank14120901e0d676) chạy 3 vòng cho mỗi cấu hình. Hai kịch bản dừng MySQL và dừng backend dùng cơ sở dữ liệu riêng `byteme_resilience`.

#### 6.4.1. Trả lỗi sớm khi MySQL mất kết nối (Circuit Breaker)

![Thời gian trả lỗi của 6 lượt đăng nhập liên tiếp khi MySQL dừng](docs/readme-images/image-6.png)

**Kết quả** — Khi dừng MySQL, cả hai bản đều mất khoảng 800 ms để báo lỗi ở 3 lượt đăng nhập đầu. Đến lượt thứ 4, thời gian trả lỗi trung vị giảm từ **815,4 ms xuống 15,9 ms**. Sau khi bật lại MySQL, cả 6 lượt kiểm tra ở pha 2 đều đăng nhập thành công mà không cần khởi động lại backend.

**Vấn đề** — `LoginService` gọi thẳng repository ở mỗi lượt đăng nhập. Khi MySQL ngừng hoạt động, từng lượt vẫn phải chờ lấy kết nối. Cả hai bản cùng đặt thời gian chờ là 800 ms trong bài đo.

```java
// Code cũ trong LoginService
var found = repository.findCredentialByEmail(email);

// Code mới trong CircuitBreakingLoginLookup
return breaker.executeSupplier(() -> accounts.findCredentialByEmail(email));
```

**Cách làm** — [CircuitBreakingLoginLookup](src/main/java/org/example/platform/security/CircuitBreakingLoginLookup.java#L31) bọc riêng bước tra tài khoản. Sau 3 lỗi kết nối liên tiếp, mạch mở và các lượt tiếp theo nhận `503 LOGIN_UNAVAILABLE` ngay, bỏ qua truy vấn. Sau 10 giây, mạch cho phép một lượt thử lại. Nếu truy vấn thành công, mạch đóng và hệ thống xử lý đăng nhập như bình thường.

#### 6.4.2. Giới hạn số lượt đăng nhập xử lý đồng thời (Bulkhead)

![Kết quả 100 lượt đăng nhập với 20 người dùng ảo ở mỗi pha](docs/readme-images/image-7.png)

**Kết quả** — Với 20 người dùng ảo gửi tổng cộng 100 yêu cầu mỗi vòng, pha 1 đăng nhập thành công **100/100 lượt**. Ở pha 2, cả 3 vòng đều có **6 lượt thành công và 94 lượt nhận HTTP 503**.

**Vấn đề** — Trước đây, luồng HTTP của Tomcat phải chờ `LoginService` tra tài khoản và xác minh mật khẩu bằng BCrypt. Khi nhiều người cùng đăng nhập, các API khác có thể thiếu luồng xử lý.

```java
// Code cũ trong AuthController
var result = login.login(new LoginCommand(email, request.password()));

// Code mới trong LoginBulkhead
return bulkhead.executeSupplier(() -> loginService.login(command));
```

**Cách làm** — [AuthController](src/main/java/org/example/controller/AuthController.java#L31) trả về `CompletionStage` để Tomcat có thể phục vụ yêu cầu khác trong lúc chờ. [LoginBulkhead](src/main/java/org/example/platform/security/LoginBulkhead.java#L22) dùng nhóm luồng riêng cho mỗi backend, mặc định **2 lượt chạy và 4 lượt chờ**. Khi hết chỗ, API trả `503 LOGIN_BUSY` kèm `Retry-After: 1`.

**Giới hạn** — P95 chung giảm từ 927 xuống 278 ms vì tính cả các lượt bị từ chối sớm. Tỷ lệ từ chối 94% cho thấy cấu hình này quá chặt với tải thử. Bài đo chạy riêng tải đọc và đăng nhập nên chưa xác định được mức ảnh hưởng đến các API khác.

#### 6.4.3. Duy trì truy cập thực đơn khi một backend dừng (Nginx)

![Tỷ lệ lỗi khi đọc thực đơn trước, trong và sau khi dừng một backend](docs/readme-images/image-9.png)

**Kết quả** — Giữ nguyên Nginx và JAR pha 2, chỉ thay đổi số backend. Mỗi vòng gửi 20 lượt `GET /api/foods` ở từng giai đoạn. Tổng số lượt lỗi qua 3 vòng như sau.

| Cấu hình | Trước khi dừng | Trong lúc dừng | Sau khi dừng | Trong và sau khi dừng |
|---|---:|---:|---:|---:|
| Nginx + 1 backend | 0/60 | 45/60 | 60/60 | **105/120** |
| Nginx + 2 backend | 0/60 | 0/60 | 0/60 | **0/120** |

**Vấn đề** — Ở pha 1, client gọi trực tiếp một backend duy nhất. Khi tiến trình này dừng, khách không thể xem thực đơn.

**Cách làm** — [compose.scale.yaml](compose.scale.yaml#L5) chạy 2 backend sau Nginx. Khi kết nối lỗi, quá thời gian chờ hoặc nhận HTTP 502/504, [Nginx](deploy/nginx/byteme.conf#L23) có thể gửi lại yêu cầu đọc sang backend còn lại, tối đa 2 lần tính cả lần đầu.

```nginx
proxy_next_upstream error timeout http_502 http_504;
proxy_next_upstream_tries 2;
```

Trên Kaggle, hai backend chạy trên hai cổng của cùng một máy. Cột `Upstream` trong `nginx_failover_results.csv` ghi nhận **5 lượt** Nginx thử cổng `18101` rồi chuyển sang `18102` và trả HTTP 200.

## 7. Tài liệu kỹ thuật tham khảo

| Tài liệu | Đường dẫn | Nội dung chính |
| :--- | :--- | :--- |
| **Kiến trúc hệ thống** | [docs/architecture-single-restaurant.md](docs/architecture-single-restaurant.md) | Phân tầng theo nhiệm vụ, sequence diagrams tạo đơn & hủy đơn, quy tắc transaction |
| **Thiết kế CSDL** | [docs/database-design.md](docs/database-design.md) | Schema 7 bảng MySQL, khóa ngoại, chỉ mục, snapshot giá và múi giờ UTC |
| **Đặc tả Use Cases** | [docs/Project KTPM.md](<docs/Project KTPM.md>) | Đặc tả chi tiết 18 use cases (UC01–UC18), actors, điều kiện tiên quyết và mã lỗi |
---


